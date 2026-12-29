// Ported from Headroom 0.46.0: headroom/transforms/pipeline.py
// Copyright 2025 Headroom Contributors. Licensed under the Apache License, Version 2.0.
package io.github.ghiloufibg.svigrum.transforms;

import io.github.ghiloufibg.svigrum.core.ApiFormat;
import io.github.ghiloufibg.svigrum.core.SvigrumCompressionException;
import io.github.ghiloufibg.svigrum.core.json.Json;
import io.github.ghiloufibg.svigrum.core.json.JsonWriter;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import java.util.function.LongSupplier;

/** Compresses the new part of each request, and sends the old part as it was sent before. */
public final class RequestCompressor implements AutoCloseable {
  private static final System.Logger LOG = System.getLogger(RequestCompressor.class.getName());
  private static final int MAX_MESSAGES = 10_000;
  private static final Duration FOREVER = Duration.ofDays(10_000);

  /** The longest time for which a provider usually keeps a prompt in its cache. */
  private static final Duration CACHE_LIFETIME = Duration.ofHours(1);

  private static final ToolSizes NO_TOOLS =
      new ToolSizes(Json.array(), Optional.empty(), Json.array(), 0, 0);

  /** The compression of whole conversations, which tests replace to make it fail. */
  @FunctionalInterface
  interface Step {
    Rewritten rewrite(
        ApiFormat format, List<Json> messages, int start, boolean canRetrieve, TokenCounter tokens);
  }

  public record Limits(int threads, Duration timeout, int failures, Duration coolDown) {
    public static final Limits DEFAULT =
        new Limits(4, Duration.ofSeconds(30), 3, Duration.ofMinutes(1));
  }

  /** Where the originals of shortened texts are kept. */
  public interface Originals {
    void store(Map<String, String> originals);

    /** Keeps originals for longer, because the model still sees their markers. */
    void renew(Set<String> keys);

    Optional<String> original(String key);
  }

  /**
   * A request that is ready to be sent.
   *
   * @param tokens how many tokens the conversation and the tools had
   * @param saved how many of them are not sent
   * @param newTokens the tokens of the messages that no earlier request had
   * @param newSaved how many of those are not sent
   * @param steps how often each step was used for the new messages
   * @param hasRetrieval whether the retrieval tool was added
   */
  public record Result(
      Json.Obj request,
      int tokens,
      int saved,
      int newTokens,
      int newSaved,
      Map<String, Integer> steps,
      boolean hasRetrieval) {}

  private record ToolSizes(
      Json.Arr tools, Optional<Json.Obj> retrieval, Json.Arr compacted, int tokens, int saved) {}

  /** The size of a system prompt that is not part of the conversation. */
  private record PromptSize(Json prompt, int tokens) {}

  private final CompressionMode mode;
  private final Features features;
  private final Step step;
  private final Originals originals;
  private final Limits limits;
  private final CircuitBreaker breaker;
  private final ExecutorService threads;
  private final SentMessages sent;
  private final AtomicReference<String> lastPrompt = new AtomicReference<>("");
  private final AtomicReference<PromptSize> lastPromptSize =
      new AtomicReference<>(new PromptSize(Json.NULL, 0));
  private final AtomicReference<ToolSizes> lastTools = new AtomicReference<>(NO_TOOLS);

  public RequestCompressor(
      final CompressionMode mode,
      final Features features,
      final Limits limits,
      final Models models,
      final Originals originals) {
    this(mode, features, limits, routers(mode, features, models), originals, System::nanoTime);
    // So that the first request need not wait for the vocabulary.
    threads.execute(() -> ModelTokens.of(""));
  }

  RequestCompressor(
      final CompressionMode mode,
      final Features features,
      final Limits limits,
      final Step step,
      final Originals originals,
      final LongSupplier clock) {
    this.mode = mode;
    this.features = features;
    this.limits = limits;
    this.step = step;
    this.originals = originals;
    breaker = new CircuitBreaker(limits.failures(), limits.coolDown(), clock);
    sent = new SentMessages(clock);
    threads =
        Executors.newFixedThreadPool(
            limits.threads(), Thread.ofPlatform().name("compressor-", 0).daemon().factory());
  }

  static Step routers(final CompressionMode mode, final Features features, final Models models) {
    final boolean isGrouped = mode == CompressionMode.TOKEN;
    final TokenEstimator estimator = new TokenEstimator();
    return (format, messages, start, canRetrieve, tokens) -> {
      // Prose cannot be shortened without losing something.
      final Models usable = canRetrieve ? models.forRequest() : models.withoutProse();
      final ContentRouter router = new ContentRouter(canRetrieve, isGrouped, usable, estimator);
      final Rewritten fresh =
          features.staleReads()
              ? StaleReads.replace(messages, start, canRetrieve, features.unusedReads())
              : new Rewritten(messages, Map.of(), Map.of());
      final Rewritten shorter =
          format == ApiFormat.RESPONSES
              ? new ItemRouter(router, tokens).rewrite(fresh.messages(), start)
              : new MessageRouter(router, tokens)
                  // With Chat Completions, models take the reference for missing output and run
                  // the command again.
                  .rewrite(fresh.messages(), start, format == ApiFormat.ANTHROPIC);
      return shorter.after(fresh);
    };
  }

  /**
   * What kinds of text in a system prompt may differ each time and so defeat the provider's cache.
   * Returns nothing for the prompt that was checked last.
   */
  public List<String> changingParts(final ApiFormat format, final Json.Obj request) {
    final String prompt = Conversation.systemPrompt(format, request);
    return prompt.equals(lastPrompt.getAndSet(prompt)) ? List.of() : VolatileText.kinds(prompt);
  }

  @Override
  public void close() {
    threads.shutdownNow();
  }

  /**
   * Never fails: what cannot be compressed is sent as it is.
   *
   * @param retrieval the tool that the model can get originals back with, if there may be one
   * @param additions text to add to the output of a tool call, by the call's id
   */
  public Result compress(
      final ApiFormat format,
      final Json.Obj request,
      final Optional<Json.Obj> retrieval,
      final Function<String, Optional<String>> additions) {
    final List<Json> messages = request.list(format.history());
    // With an earlier response's id, only the provider knows which calls the outputs belong to.
    if (messages.isEmpty() || request.text("previous_response_id") != null) {
      return new Result(request, 0, 0, 0, 0, Map.of(), false);
    }
    final String model = request.text("model");
    final TokenCounter tokens = new RememberedCounts(ModelTokens.of(model == null ? "" : model));
    final boolean canRetrieve = retrieval.isPresent();
    final List<String> hashes = SentMessages.hashes(format + " " + canRetrieve, messages);
    final List<SentMessages.Sent> known =
        sent.find(hashes, mode == CompressionMode.TOKEN ? CACHE_LIFETIME : FOREVER);
    final List<Json> replayed = new ArrayList<>(messages);
    final Set<String> keys = new HashSet<>();
    for (int i = 0; i < known.size(); i++) {
      replayed.set(i, Edit.apply(known.get(i).edits(), messages.get(i)));
      keys.addAll(known.get(i).keys());
    }
    originals.renew(keys);

    final int start = start(messages, known.size());
    final Optional<Rewritten> rewritten =
        start == messages.size() || messages.size() > MAX_MESSAGES
            ? Optional.empty()
            : tryToRewrite(format, replayed, start, canRetrieve, tokens);
    rewritten.ifPresent(result -> originals.store(result.originals()));
    final List<Json> outgoing =
        new ArrayList<>(rewritten.map(Rewritten::messages).orElse(replayed));
    final ToolSizes tools = compactTools(request, retrieval, tokens);
    int before = tools.tokens() + promptTokens(format, request, tokens);
    int saved = tools.saved();
    int newTokens = 0;
    int newSaved = 0;
    for (int i = 0; i < messages.size(); i++) {
      if (i >= known.size()) {
        if (i >= start) {
          outgoing.set(i, Conversation.withAdditions(outgoing.get(i), additions));
        }
        final SentMessages.Sent message = compare(messages.get(i), outgoing.get(i), tokens);
        newTokens += message.tokens();
        newSaved += message.saved();
        sent.remember(hashes.get(i), message);
      }
    }
    for (final SentMessages.Sent message : sent.find(hashes, FOREVER)) {
      before += message.tokens();
      saved += message.saved();
    }
    Json.Obj compressed = request;
    if (!tools.compacted().items().isEmpty()) {
      compressed = compressed.with("tools", tools.compacted());
    }
    // In cache mode, the next request would lack them and so miss the provider's cache.
    final List<Json> expanded =
        features.expansions()
                && canRetrieve
                && format == ApiFormat.ANTHROPIC
                && mode == CompressionMode.TOKEN
            ? Expansions.add(outgoing, originals::original)
            : outgoing;
    if (!expanded.equals(messages)) {
      compressed = compressed.with(format.history(), new Json.Arr(expanded));
    }
    return new Result(
        compressed,
        before,
        saved,
        newTokens,
        newSaved,
        rewritten.map(Rewritten::steps).orElse(Map.of()),
        canRetrieve);
  }

  /**
   * The first message that may change. A conversation is known if its first user message is, since
   * unrelated ones often share their system prompt; all that is new in it was never sent.
   */
  private int start(final List<Json> messages, final int known) {
    final boolean isKnown =
        messages.subList(0, known).stream().anyMatch(Conversation::isUserMessage);
    if (isKnown || mode == CompressionMode.TOKEN) {
      return known;
    }
    int start = messages.size();
    while (start > known && !Conversation.isFromModel(messages.get(start - 1))) {
      start--;
    }
    return start;
  }

  private Optional<Rewritten> tryToRewrite(
      final ApiFormat format,
      final List<Json> messages,
      final int start,
      final boolean canRetrieve,
      final TokenCounter tokens) {
    if (breaker.isOpen()) {
      return Optional.empty();
    }
    final Future<Rewritten> task =
        threads.submit(() -> step.rewrite(format, messages, start, canRetrieve, tokens));
    try {
      final Rewritten result = task.get(limits.timeout().toMillis(), TimeUnit.MILLISECONDS);
      if (result.messages().size() != messages.size()) {
        throw new SvigrumCompressionException("Compression lost a message");
      }
      breaker.succeeded();
      return Optional.of(result);
    } catch (final TimeoutException e) {
      task.cancel(true);
      failed("Compression took longer than " + limits.timeout().toSeconds() + " s");
    } catch (final ExecutionException e) {
      // The message of the cause may quote the conversation, so only its place is logged.
      final StackTraceElement[] trace = e.getCause().getStackTrace();
      failed(
          "Compression failed with a "
              + e.getCause().getClass().getSimpleName()
              + (trace.length == 0 ? "" : " at " + trace[0]));
    } catch (final SvigrumCompressionException e) {
      failed(e.getMessage());
    } catch (final InterruptedException e) {
      task.cancel(true);
      Thread.currentThread().interrupt();
    }
    return Optional.empty();
  }

  private void failed(final String reason) {
    breaker.failed();
    LOG.log(
        System.Logger.Level.WARNING,
        "{0}. The new messages are sent as they are{1}",
        reason,
        breaker.isOpen()
            ? ", and so are those of the next " + limits.coolDown().toSeconds() + " s"
            : "");
  }

  private static SentMessages.Sent compare(
      final Json original, final Json outgoing, final TokenCounter tokens) {
    final int before = Conversation.tokens(original, tokens);
    if (original.equals(outgoing)) {
      return new SentMessages.Sent(List.of(), before, 0, Set.of());
    }
    final Set<String> keys = Markers.keys(JsonWriter.COMPACT.write(outgoing));
    return new SentMessages.Sent(
        Edit.between(original, outgoing),
        before,
        before - Conversation.tokens(outgoing, tokens),
        keys);
  }

  private int promptTokens(
      final ApiFormat format, final Json.Obj request, final TokenCounter tokens) {
    final Json prompt =
        switch (format) {
          case CHAT -> null;
          case RESPONSES -> request.get("instructions");
          case ANTHROPIC -> request.get("system");
        };
    if (prompt == null) {
      return 0;
    }
    final PromptSize last = lastPromptSize.get();
    if (last.prompt().equals(prompt)) {
      return last.tokens();
    }
    final PromptSize size = new PromptSize(prompt, Conversation.tokens(prompt, tokens));
    lastPromptSize.set(size);
    return size.tokens();
  }

  private ToolSizes compactTools(
      final Json.Obj request, final Optional<Json.Obj> retrieval, final TokenCounter tokens) {
    final Json.Arr tools = new Json.Arr(request.list("tools"));
    if (tools.items().isEmpty()) {
      return NO_TOOLS;
    }
    final ToolSizes last = lastTools.get();
    if (last.tools().equals(tools) && last.retrieval().equals(retrieval)) {
      return last;
    }
    final Json.Arr shorter = ToolSchemas.compact(tools);
    final Json.Arr compacted = retrieval.map(shorter::plus).orElse(shorter);
    final int before = tokens.count(JsonWriter.COMPACT.write(tools));
    final int after = tokens.count(JsonWriter.COMPACT.write(compacted));
    final ToolSizes sizes = new ToolSizes(tools, retrieval, compacted, before, before - after);
    lastTools.set(sizes);
    return sizes;
  }
}
