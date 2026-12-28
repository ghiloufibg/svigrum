package io.github.ghiloufibg.svigrum.parity;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.ghiloufibg.svigrum.compressors.Compressed;
import io.github.ghiloufibg.svigrum.compressors.DiffCompressor;
import io.github.ghiloufibg.svigrum.compressors.LogCompressor;
import io.github.ghiloufibg.svigrum.compressors.SearchCompressor;
import io.github.ghiloufibg.svigrum.compressors.TextCrusher;
import io.github.ghiloufibg.svigrum.core.json.Json;
import java.io.IOException;
import org.junit.jupiter.api.Test;

class CompressorParityTest {
  @Test
  void log_compressor_matches_the_reference() throws IOException {
    assertThat(
            Corpus.differences(
                "log",
                in ->
                    result(
                        new LogCompressor(in.isTrue("marker"))
                            .compress(in.text("input"), number(in, "bias")))))
        .isEmpty();
  }

  @Test
  void search_compressor_matches_the_reference() throws IOException {
    assertThat(
            Corpus.differences(
                "search",
                in ->
                    result(
                        new SearchCompressor(in.isTrue("grouped"), in.isTrue("marker"))
                            .compress(in.text("input"), in.text("context"), number(in, "bias")))))
        .isEmpty();
  }

  @Test
  void diff_compressor_matches_the_reference() throws IOException {
    assertThat(
            Corpus.differences(
                "diff",
                in ->
                    result(
                        new DiffCompressor(in.isTrue("marker"))
                            .compress(in.text("input"), in.text("context")))))
        .isEmpty();
  }

  @Test
  void text_crusher_matches_the_reference() throws IOException {
    assertThat(
            Corpus.differences(
                "text",
                in ->
                    Json.object(
                        "text",
                        Json.of(
                            TextCrusher.compress(
                                in.text("input"), in.text("context"), number(in, "ratio"))))))
        .isEmpty();
  }

  @Test
  void a_wrong_output_is_detected() throws IOException {
    assertThat(Corpus.differences("log", in -> Json.object("text", Json.of("wrong")))).isNotEmpty();
  }

  private static double number(final Json.Obj object, final String name) {
    return ((Json.Num) object.get(name)).asDouble();
  }

  private static Json.Obj result(final Compressed compressed) {
    return Json.object(
        "text",
        Json.of(compressed.text()),
        "key",
        compressed.retrievalKey().<Json>map(Json::of).orElse(Json.NULL));
  }
}
