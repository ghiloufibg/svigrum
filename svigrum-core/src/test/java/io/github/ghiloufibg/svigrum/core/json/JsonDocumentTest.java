package io.github.ghiloufibg.svigrum.core.json;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.ghiloufibg.svigrum.core.SvigrumWireFormatException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class JsonDocumentTest {
  private static final String SOURCE =
      """
      { "model" : "m\\u00e9" ,"temperature":1.0e0, "stream": true,"x":null,
        "messages": [ {"role": "user", "content": "caf\\u00e9 \\/ é漢🎉"}, 12 , "a\\u0041" , [1, 2]
        ], "last": -0.50}
      """;

  private static String write(final String source, final Json.Obj changed) {
    return new String(document(source).write(changed), StandardCharsets.UTF_8);
  }

  private static JsonDocument document(final String source) {
    return JsonReader.readWithSource(source.getBytes(StandardCharsets.UTF_8));
  }

  @Test
  void what_did_not_change_keeps_its_bytes() {
    final Json.Obj root = document(SOURCE).root();
    final List<Json> messages = new ArrayList<>(root.list("messages"));
    messages.set(1, Json.of("new\n"));
    messages.add(Json.of("more"));

    assertThat(write(SOURCE, root.with("messages", new Json.Arr(messages))))
        .isEqualTo(
            "{\"model\":\"m\\u00e9\",\"temperature\":1.0e0,\"stream\":true,\"x\":null,"
                + "\"messages\":[{\"role\": \"user\", \"content\": \"caf\\u00e9 \\/ é漢🎉\"},"
                + "\"new\\n\",\"a\\u0041\",[1, 2],\"more\"],\"last\":-0.50}");
  }

  @Test
  void members_can_be_added_and_replaced() {
    final Json.Obj root = document("{\"a\": 1}").root();

    assertThat(write("{\"a\": 1}", root.with("a", Json.array()).with("b", Json.of("c"))))
        .isEqualTo("{\"a\":[],\"b\":\"c\"}");
    assertThat(write("{}", document("{}").root())).isEqualTo("{}");
  }

  @Test
  void a_byte_order_mark_and_other_encodings_do_not_shift_anything() {
    assertThat(
            write(
                "\uFEFF{\"a\": \"b\", \"c\": [1 ,2]}",
                document("{\"a\":\"b\",\"c\":[1,2]}").root()))
        .isEqualTo("{\"a\":\"b\",\"c\":[1,2]}");

    final JsonDocument wide =
        JsonReader.readWithSource(
            "{\"a\": \"b\", \"c\": [1 ,2]}".getBytes(StandardCharsets.UTF_16BE));
    assertThat(new String(wide.write(wide.root()), StandardCharsets.UTF_8))
        .isEqualTo("{\"a\":\"b\",\"c\":[1,2]}");
  }

  @Test
  void anything_but_one_object_is_refused() {
    for (final String source : List.of("", "[]", "{} {}", "{\"a\":", "{\"a\":[1}")) {
      assertThatThrownBy(() -> document(source)).isInstanceOf(SvigrumWireFormatException.class);
    }
  }
}
