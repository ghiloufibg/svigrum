package io.github.ghiloufibg.svigrum.ccr;

import io.github.ghiloufibg.svigrum.core.json.Json;
import io.github.ghiloufibg.svigrum.core.json.JsonWriter;
import java.nio.charset.StandardCharsets;

/**
 * One event of a streamed answer.
 *
 * @param raw its bytes, including the empty line at its end
 * @param name the name of the event, or {@code null}
 * @param data its data, or {@code null} if that is not a JSON object
 */
record SseEvent(byte[] raw, String name, Json.Obj data) {

  byte[] with(final Json.Obj other) {
    final String text =
        (name == null ? "" : "event: " + name + "\n")
            + "data: "
            + JsonWriter.COMPACT.write(other)
            + "\n\n";
    return text.getBytes(StandardCharsets.UTF_8);
  }

  /** The kind of an event, in the formats that have kinds. */
  String type() {
    final String type = data == null ? null : data.text("type");
    return type == null ? "" : type;
  }
}
