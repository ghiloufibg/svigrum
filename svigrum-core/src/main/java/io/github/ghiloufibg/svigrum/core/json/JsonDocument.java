package io.github.ghiloufibg.svigrum.core.json;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

/**
 * A JSON object with the bytes that it was read from, so that a changed copy can keep the bytes of
 * all that did not change.
 */
public final class JsonDocument {
  /** The places of a member's value, and of its items if it is an array. */
  record Span(int start, int end, List<Span> items) {}

  private final byte[] source;
  private final Json.Obj root;
  private final Map<String, Span> spans;

  JsonDocument(final byte[] source, final Json.Obj root, final Map<String, Span> spans) {
    this.source = source;
    this.root = root;
    this.spans = spans;
  }

  public Json.Obj root() {
    return root;
  }

  /** Writes a changed copy of the object. */
  public byte[] write(final Json.Obj changed) {
    final ByteArrayOutputStream out = new ByteArrayOutputStream(source.length + 1024);
    char separator = '{';
    for (final Map.Entry<String, Json> member : changed.members().entrySet()) {
      out.write(separator);
      out.writeBytes(JsonWriter.COMPACT.writeBytes(Json.of(member.getKey())));
      out.write(':');
      writeMember(out, member.getValue(), root.get(member.getKey()), spans.get(member.getKey()));
      separator = ',';
    }
    if (separator == '{') {
      out.write(separator);
    }
    out.write('}');
    return out.toByteArray();
  }

  private void writeMember(
      final ByteArrayOutputStream out, final Json value, final Json original, final Span span) {
    if (span != null
        && value instanceof final Json.Arr array
        && original instanceof final Json.Arr before) {
      out.write('[');
      for (int i = 0; i < array.items().size(); i++) {
        if (i > 0) {
          out.write(',');
        }
        final boolean isOld = i < before.items().size();
        writeValue(
            out,
            array.items().get(i),
            isOld ? before.items().get(i) : null,
            isOld ? span.items().get(i) : null);
      }
      out.write(']');
    } else {
      writeValue(out, value, original, span);
    }
  }

  private void writeValue(
      final ByteArrayOutputStream out, final Json value, final Json original, final Span span) {
    if (span != null && value.equals(original)) {
      out.write(source, span.start(), span.end() - span.start());
    } else {
      out.writeBytes(JsonWriter.COMPACT.write(value).getBytes(StandardCharsets.UTF_8));
    }
  }
}
