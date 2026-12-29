package io.github.ghiloufibg.svigrum.proxy;

import io.github.ghiloufibg.svigrum.ccr.OriginalStore;
import io.github.ghiloufibg.svigrum.ccr.OwnTools;
import io.github.ghiloufibg.svigrum.ccr.RetrievalTool;
import io.github.ghiloufibg.svigrum.ccr.StoreFile;
import io.github.ghiloufibg.svigrum.ccr.ToolLoop;
import io.github.ghiloufibg.svigrum.core.ApiFormat;
import io.github.ghiloufibg.svigrum.core.json.Json;
import io.github.ghiloufibg.svigrum.core.json.JsonDocument;
import io.github.ghiloufibg.svigrum.core.json.JsonReader;
import io.github.ghiloufibg.svigrum.memory.Memories;
import io.github.ghiloufibg.svigrum.metrics.Conversation;
import io.github.ghiloufibg.svigrum.metrics.RequestRecord;
import io.github.ghiloufibg.svigrum.policy.AuthMode;
import io.github.ghiloufibg.svigrum.policy.CompressionPolicy;
import io.github.ghiloufibg.svigrum.transforms.Models;
import io.github.ghiloufibg.svigrum.transforms.RequestCompressor;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.TimeUnit;

/** Compresses requests for the proxy, and gives originals back. */
final class Compression implements AutoCloseable {
  private static final System.Logger LOG = System.getLogger(Compression.class.getName());
  private static final int SHORT_KEY = 12;
  private static final int MAX_BODY = 16 * 1024 * 1024;

  /**
   * A request as it will be sent.
   *
   * @param tools the tools that were added, whose calls the answer may hold
   * @param figures what to record about the request
   */
  record Prepared(
      ApiFormat format, Json.Obj request, byte[] body, OwnTools tools, RequestRecord figures) {}

  private final CompressionConfig config;
  private final OriginalStore store;
  private final ToolLoop toolLoop;
  private final Optional<Memories> memories;
  private final RequestCompressor compressor;
  private final Steerer steerer;
  private final Models models;
  private final ProxyStats stats;

  Compression(
      final CompressionConfig config,
      final Models models,
      final Steerer steerer,
      final Optional<Memories> memories,
      final ProxyStats stats) {
    this.memories = memories;
    this.models = models;
    this.steerer = steerer;
    this.config = config;
    this.stats = stats;
    store =
        new OriginalStore(
            config.lifetime(),
            OriginalStore.DEFAULT_ENTRIES,
            Clock.systemUTC(),
            config.file().map(StoreFile::new));
    toolLoop = new ToolLoop(store);
    compressor =
        new RequestCompressor(
            config.mode(), config.features(), RequestCompressor.Limits.DEFAULT, models, store);
  }

  OriginalStore store() {
    return store;
  }

  ToolLoop toolLoop() {
    return toolLoop;
  }

  @Override
  public void close() {
    compressor.close();
    models.close();
    memories.ifPresent(Memories::close);
  }

  /** Returns nothing if the request has to be sent as it is. */
  Optional<Prepared> prepare(
      final ApiFormat format, final byte[] body, final AuthMode mode, final String project) {
    if (!config.isEnabled() || body.length > MAX_BODY) {
      return Optional.empty();
    }
    final long start = System.nanoTime();
    try {
      final JsonDocument document = JsonReader.readWithSource(body);
      final Json.Obj received = document.root();
      final Optional<Memories.Prepared> remembered =
          memories.flatMap(all -> all.prepare(format, received));
      final Json.Obj request = remembered.map(Memories.Prepared::request).orElse(received);
      if (CompressionPolicy.forMode(mode).cacheAlignerEnabled()) {
        warnAboutPrompt(format, request);
      }
      final Optional<Json.Obj> tool =
          config.withRetrieval() && RetrievalTool.fits(request)
              ? Optional.of(RetrievalTool.definition(format))
              : Optional.empty();
      final RequestCompressor.Result result =
          compressor.compress(format, request, tool, toolLoop::additions);
      stats.compression(result.tokens(), result.saved(), result.steps());
      final String conversation = Conversation.key(received);
      final Optional<Steerer.Steered> steered =
          steerer.steer(format, result.request(), conversation, result.tokens());
      final Json.Obj outgoing = steered.map(Steerer.Steered::request).orElse(result.request());
      final byte[] sent = outgoing.equals(received) ? body : document.write(outgoing);
      final RequestRecord figures =
          new RequestRecord(
              Instant.now(),
              request.text("model") == null ? "" : request.text("model"),
              conversation.substring(0, SHORT_KEY),
              result.tokens(),
              result.saved(),
              result.newTokens(),
              result.newSaved(),
              TimeUnit.NANOSECONDS.toMicros(System.nanoTime() - start),
              result.steps(),
              project,
              Optional.empty(),
              steered.map(
                  answer -> new RequestRecord.Answer(answer.isHeldOut(), answer.group(), 0)));
      final OwnTools tools =
          remembered.map(added -> new OwnTools(added.tools())).orElse(OwnTools.NONE);
      return Optional.of(
          new Prepared(
              format,
              outgoing,
              sent,
              tool.isPresent() && result.hasRetrieval() ? tools.and(toolLoop.retrieval()) : tools,
              figures));
    } catch (final RuntimeException e) {
      // The message may quote the request.
      LOG.log(
          System.Logger.Level.WARNING,
          "A request is forwarded as it is after a " + e.getClass().getSimpleName());
      return Optional.empty();
    }
  }

  /** What to record about a request that is sent as it is. */
  static Optional<RequestRecord> unchanged(final byte[] body, final String project) {
    try {
      final Json.Obj request = JsonReader.readObject(body);
      return Optional.of(
          new RequestRecord(
              Instant.now(),
              request.text("model") == null ? "" : request.text("model"),
              Conversation.key(request).substring(0, SHORT_KEY),
              0,
              0,
              0,
              0,
              0,
              Map.of(),
              project,
              Optional.empty(),
              Optional.empty()));
    } catch (final RuntimeException e) {
      return Optional.empty();
    }
  }

  private void warnAboutPrompt(final ApiFormat format, final Json.Obj request) {
    final List<String> parts = compressor.changingParts(format, request);
    if (!parts.isEmpty()) {
      LOG.log(
          System.Logger.Level.INFO,
          "The system prompt holds {0} parts that may change and defeat the provider''s cache: {1}",
          parts.size(),
          String.join(", ", parts.stream().distinct().toList()));
    }
  }
}
