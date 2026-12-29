package io.github.ghiloufibg.svigrum.transforms;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.ghiloufibg.svigrum.ccr.OriginalStore;
import io.github.ghiloufibg.svigrum.ccr.RetrievalTool;
import io.github.ghiloufibg.svigrum.core.ApiFormat;
import io.github.ghiloufibg.svigrum.core.json.Json;
import io.github.ghiloufibg.svigrum.parity.Corpus;
import java.io.IOException;
import java.time.Clock;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** Compares with whole requests that went through the reference's proxy. */
class RequestParityTest {
  @Test
  void the_newest_message_is_sent_like_the_reference_does_for_every_login() throws IOException {
    assertThat(
            Corpus.differences(
                "requests",
                in -> {
                  final Json.Obj ours = compressed(in);
                  return Json.object("payg", ours, "oauth", ours, "subscription", ours);
                }))
        .isEmpty();
  }

  private static Json.Obj compressed(final Json.Obj in) {
    final Json.Obj body = (Json.Obj) in.get("body");
    final ApiFormat format =
        switch (in.text("path")) {
          case "/v1/chat/completions" -> ApiFormat.CHAT;
          case "/v1/responses" -> ApiFormat.RESPONSES;
          default -> ApiFormat.ANTHROPIC;
        };
    final OriginalStore store =
        new OriginalStore(
            OriginalStore.DEFAULT_LIFETIME,
            OriginalStore.DEFAULT_ENTRIES,
            Clock.systemUTC(),
            Optional.empty());
    try (RequestCompressor compressor =
        new RequestCompressor(
            CompressionMode.CACHE,
            Features.DEFAULT,
            RequestCompressor.Limits.DEFAULT,
            Models.NONE,
            store)) {
      Json.Obj request = body;
      for (final Json turn : in.list("turns")) {
        final int end = (int) ((Json.Num) turn).asDouble();
        final Json.Arr messages = new Json.Arr(body.list(format.history()).subList(0, end));
        request = send(compressor, format, body.with(format.history(), messages));
      }
      final Json last = request.list(format.history()).getLast();
      return Json.object(
          "last",
          last,
          "tools",
          // The reference only offers the retrieval tool in the Anthropic format.
          format == ApiFormat.ANTHROPIC ? request.get("tools") : body.get("tools"));
    }
  }

  private static Json.Obj send(
      final RequestCompressor compressor, final ApiFormat format, final Json.Obj body) {
    return compressor
        .compress(
            format, body, Optional.of(RetrievalTool.definition(format)), id -> Optional.empty())
        .request();
  }
}
