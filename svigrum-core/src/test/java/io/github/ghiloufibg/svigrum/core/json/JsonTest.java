package io.github.ghiloufibg.svigrum.core.json;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.ghiloufibg.svigrum.core.SvigrumWireFormatException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class JsonTest {
  @ParameterizedTest
  @ValueSource(
      strings = {
        "{\"b\":1,\"a\":[true,false,null],\"c\":{}}",
        "[1.0,1e5,-0,12345678901234567890123,0.1000]",
        "\"é ünï 😀 \\\" \\\\ \\n \\u0001\"",
        "[]"
      })
  void rewriting_compact_json_changes_nothing(final String source) {
    assertThat(JsonWriter.COMPACT.write(JsonReader.read(source))).isEqualTo(source);
  }

  @Test
  void ascii_output_matches_python_escapes() {
    final Json value = Json.object("k", Json.of("é😀\u007f/"));
    assertThat(JsonWriter.ASCII.write(value))
        .isEqualTo("{\"k\": \"\\u00e9\\ud83d\\ude00\\u007f/\"}");
    assertThat(JsonWriter.SPACED.write(value)).isEqualTo("{\"k\": \"é😀\u007f/\"}");
  }

  @ParameterizedTest
  @ValueSource(strings = {"", "{", "{\"a\":}", "[1] 2", "nope"})
  void malformed_json_is_refused(final String source) {
    assertThatThrownBy(() -> JsonReader.read(source))
        .isInstanceOf(SvigrumWireFormatException.class);
  }

  @Test
  void errors_never_quote_the_source() {
    assertThatThrownBy(() -> JsonReader.read("{\"key\": sk-secret}"))
        .hasMessageNotContaining("secret");
  }

  @Test
  void very_deep_nesting_is_refused_instead_of_overflowing() {
    final String deep = "[".repeat(100_000);
    assertThatThrownBy(() -> JsonReader.read(deep)).isInstanceOf(SvigrumWireFormatException.class);
  }
}
