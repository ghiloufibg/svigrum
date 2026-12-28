package io.github.ghiloufibg.svigrum.proxy;

import io.github.ghiloufibg.svigrum.ccr.OriginalStore;
import io.github.ghiloufibg.svigrum.ccr.RetrievalLoop;
import io.github.ghiloufibg.svigrum.ccr.RetrievalTool;
import io.github.ghiloufibg.svigrum.ccr.StoreFile;
import io.github.ghiloufibg.svigrum.core.ApiFormat;
import io.github.ghiloufibg.svigrum.core.json.Json;
import io.github.ghiloufibg.svigrum.core.json.JsonDocument;
import io.github.ghiloufibg.svigrum.core.json.JsonReader;
import io.github.ghiloufibg.svigrum.policy.AuthMode;
import io.github.ghiloufibg.svigrum.policy.CompressionPolicy;
import io.github.ghiloufibg.svigrum.transforms.ProseCompressor;
import io.github.ghiloufibg.svigrum.transforms.RequestCompressor;
import java.time.Clock;
import java.util.List;
import java.util.Optional;

/** Compresses requests for the proxy, and gives originals back. */
final class Compression implements AutoCloseable {
  private static final System.Logger LOG = System.getLogger(Compression.class.getName());
  private static final int MAX_BODY = 16 * 1024 * 1024;

  /**
   * A request as it will be sent.
   *
   * @param canRetrieve whether the answer may hold calls of the retrieval tool
   */
  record Prepared(ApiFormat format, Json.Obj request, byte[] body, boolean canRetrieve) {}

  private final CompressionConfig config;
  private final OriginalStore store;
  private final RetrievalLoop retrievals;
  private final RequestCompressor compressor;
  private final ProxyStats stats;

  Compression(final CompressionConfig config, final ProxyStats stats) {
    this.config = config;
    this.stats = stats;
    store =
        new OriginalStore(
            config.lifetime(),
            OriginalStore.DEFAULT_ENTRIES,
            Clock.systemUTC(),
            config.file().map(StoreFile::new));
    retrievals = new RetrievalLoop(store);
    compressor =
        new RequestCompressor(
            config.mode(), RequestCompressor.Limits.DEFAULT, ProseCompressor.NONE, store);
  }

  OriginalStore store() {
    return store;
  }

  RetrievalLoop retrievals() {
    return retrievals;
  }

  @Override
  public void close() {
    compressor.close();
  }

  /** Returns nothing if the request has to be sent as it is. */
  Optional<Prepared> prepare(final ApiFormat format, final byte[] body, final AuthMode mode) {
    if (!config.isEnabled() || body.length > MAX_BODY) {
      return Optional.empty();
    }
    try {
      final JsonDocument document = JsonReader.readWithSource(body);
      final Json.Obj request = document.root();
      if (CompressionPolicy.forMode(mode).cacheAlignerEnabled()) {
        warnAboutPrompt(format, request);
      }
      final Optional<Json.Obj> tool =
          config.withRetrieval() && RetrievalTool.fits(request)
              ? Optional.of(RetrievalTool.definition(format))
              : Optional.empty();
      final RequestCompressor.Result result =
          compressor.compress(format, request, tool, retrievals::additions);
      stats.compression(result.tokens(), result.saved(), result.steps());
      final boolean hasTool = tool.isPresent() && result.hasRetrieval();
      return Optional.of(
          new Prepared(
              format,
              result.request(),
              result.request().equals(request) ? body : document.write(result.request()),
              hasTool));
    } catch (final RuntimeException e) {
      // The message may quote the request.
      LOG.log(
          System.Logger.Level.WARNING,
          "A request is forwarded as it is after a " + e.getClass().getSimpleName());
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
