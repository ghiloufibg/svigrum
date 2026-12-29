package io.github.ghiloufibg.svigrum.mcp;

import io.github.ghiloufibg.svigrum.ccr.OriginalStore;
import io.github.ghiloufibg.svigrum.ccr.RetrievalTool;
import io.github.ghiloufibg.svigrum.core.ApiFormat;
import io.github.ghiloufibg.svigrum.core.json.Json;
import io.github.ghiloufibg.svigrum.core.json.JsonWriter;
import io.github.ghiloufibg.svigrum.metrics.RequestLog;
import io.github.ghiloufibg.svigrum.metrics.RequestRecord;
import io.github.ghiloufibg.svigrum.transforms.CompressionMode;
import io.github.ghiloufibg.svigrum.transforms.Features;
import io.github.ghiloufibg.svigrum.transforms.Models;
import io.github.ghiloufibg.svigrum.transforms.RequestCompressor;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.TimeUnit;

/** What the agent can ask for: to compress a text, to get one back, and what that saved. */
public final class Tools implements AutoCloseable {
  private static final Duration LIFETIME = Duration.ofHours(1);
  private static final int KEY_LENGTH = 24;
  private static final int CONVERSATION_LENGTH = 12;
  private static final String MODEL = "mcp";

  static final Json.Arr DEFINITIONS =
      Json.array(
          tool(
              "compress",
              "Makes a long text shorter: logs, search results, diffs, JSON, tables. Returns the"
                  + " shorter text, and a hash with which the retrieve tool gives the original"
                  + " back within an hour.",
              "content",
              "The text to compress"),
          tool(
              "retrieve",
              "Gives the original of a compressed text back. Use it when a detail is missing."
                  + " The hash is in the compressed text or in the answer of the compress tool.",
              "hash",
              "The hash, 12 or 24 characters long"),
          tool("stats", "Shows how many tokens compression has saved.", null, null));

  record Output(List<String> texts, boolean isError) {
    static Output of(final String... texts) {
      return new Output(List.of(texts), false);
    }

    static Output failure(final String reason) {
      return new Output(List.of(reason), true);
    }
  }

  private final OriginalStore store =
      new OriginalStore(
          LIFETIME, OriginalStore.DEFAULT_ENTRIES, Clock.systemUTC(), Optional.empty());
  private final Models models;
  private final RequestCompressor compressor;
  private final ProxyLink proxy;
  private final Optional<RequestLog> log;
  private int calls;
  private long tokens;
  private long saved;

  /**
   * @param log where savings are recorded, if anywhere
   */
  public Tools(final ProxyLink proxy, final Optional<RequestLog> log, final Models models) {
    this.models = models;
    compressor =
        new RequestCompressor(
            CompressionMode.TOKEN,
            Features.DEFAULT,
            RequestCompressor.Limits.DEFAULT,
            models,
            store);
    this.proxy = proxy;
    this.log = log;
  }

  private static Json.Obj tool(
      final String name,
      final String description,
      final String argument,
      final String argumentDescription) {
    final Json.Obj schema =
        argument == null
            ? Json.object("type", Json.of("object"), "properties", Json.object())
            : Json.object(
                "type",
                Json.of("object"),
                "properties",
                Json.object(
                    argument,
                    Json.object(
                        "type", Json.of("string"), "description", Json.of(argumentDescription))),
                "required",
                Json.array(Json.of(argument)));
    return Json.object(
        "name", Json.of(name), "description", Json.of(description), "inputSchema", schema);
  }

  @Override
  public void close() {
    compressor.close();
    models.close();
  }

  /** Returns nothing if there is no such tool. */
  Optional<Output> call(final String name, final Json.Obj arguments) {
    return switch (name) {
      case "compress" -> Optional.of(compress(arguments.text("content")));
      case "retrieve" -> Optional.of(retrieve(arguments.text("hash")));
      case "stats" -> Optional.of(stats());
      default -> Optional.empty();
    };
  }

  private Output compress(final String content) {
    if (content == null || content.isBlank()) {
      return Output.failure("The argument 'content' must be a text");
    }
    final long start = System.nanoTime();
    final Json.Obj request =
        Json.object(
            "messages",
            Json.array(Json.object("role", Json.of("tool"), "content", Json.of(content))));
    final RequestCompressor.Result result =
        compressor.compress(
            ApiFormat.CHAT,
            request,
            Optional.of(RetrievalTool.definition(ApiFormat.CHAT)),
            id -> Optional.empty());
    final String text =
        result.request().list("messages").getFirst() instanceof final Json.Obj message
            ? message.text("content")
            : content;
    calls++;
    tokens += result.newTokens();
    saved += result.newSaved();
    if (text == null || text.equals(content)) {
      return Output.of(content, "Not compressed: nothing in this text can be left out safely.");
    }
    final String key = key(content);
    store.store(Map.of(key, content));
    log.ifPresent(target -> target.append(entry(result, key, System.nanoTime() - start)));
    return Output.of(
        text,
        "Compressed from "
            + result.newTokens()
            + " to "
            + (result.newTokens() - result.newSaved())
            + " tokens. The retrieve tool gives the original back for the hash "
            + key);
  }

  private static RequestRecord entry(
      final RequestCompressor.Result result, final String key, final long nanos) {
    return new RequestRecord(
        Instant.now(),
        MODEL,
        key.substring(0, CONVERSATION_LENGTH),
        result.newTokens(),
        result.newSaved(),
        result.newTokens(),
        result.newSaved(),
        TimeUnit.NANOSECONDS.toMicros(nanos),
        result.steps(),
        "",
        Optional.empty(),
        Optional.empty());
  }

  private static String key(final String content) {
    try {
      final byte[] hash =
          MessageDigest.getInstance("SHA-256").digest(content.getBytes(StandardCharsets.UTF_8));
      return HexFormat.of().formatHex(hash).substring(0, KEY_LENGTH);
    } catch (final NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  private Output retrieve(final String hash) {
    if (hash == null || !hash.matches("[0-9a-fA-F]{12}|[0-9a-fA-F]{24}")) {
      return Output.failure("The argument 'hash' must have 12 or 24 hexadecimal digits");
    }
    return switch (store.find(hash)) {
      case OriginalStore.Lookup.Found(final String text) -> Output.of(text);
      case OriginalStore.Lookup.Missing(final String reason) ->
          proxy.original(hash).map(Output::of).orElseGet(() -> Output.failure(reason));
    };
  }

  private Output stats() {
    final Json.Obj session =
        Json.object(
            "compressions", Json.of(calls),
            "input_tokens", Json.of(tokens),
            "input_tokens_saved", Json.of(saved));
    return Output.of(
        JsonWriter.COMPACT.write(
            Json.object(
                "this_server",
                session,
                "proxy",
                proxy.stats().<Json>map(s -> s).orElse(Json.NULL))));
  }
}
