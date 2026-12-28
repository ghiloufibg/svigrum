package io.github.ghiloufibg.svigrum.core.json;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

/**
 * Writes JSON exactly as Python's {@code json.dumps} does, because compressed output must match the
 * reference byte for byte.
 */
public enum JsonWriter {
  /** {@code separators=(",", ":"), ensure_ascii=False}. */
  COMPACT(",", ":", false),
  /** The defaults of {@code json.dumps}, but with {@code ensure_ascii=False}. */
  SPACED(", ", ": ", false),
  /** The defaults of {@code json.dumps}. */
  ASCII(", ", ": ", true);

  private static final char FIRST_PRINTABLE = ' ';
  private static final char LAST_ASCII = '~';

  private final String itemSeparator;
  private final String nameSeparator;
  private final boolean asciiOnly;

  JsonWriter(final String itemSeparator, final String nameSeparator, final boolean asciiOnly) {
    this.itemSeparator = itemSeparator;
    this.nameSeparator = nameSeparator;
    this.asciiOnly = asciiOnly;
  }

  public String write(final Json value) {
    final StringBuilder out = new StringBuilder();
    append(out, value);
    return out.toString();
  }

  public byte[] writeBytes(final Json value) {
    return write(value).getBytes(StandardCharsets.UTF_8);
  }

  /** Writes a value for people to read, indented by two spaces. */
  public static String pretty(final Json value) {
    final StringBuilder out = new StringBuilder();
    appendPretty(out, value, "\n");
    return out.toString();
  }

  private static void appendPretty(
      final StringBuilder out, final Json value, final String lineStart) {
    final String inner = lineStart + "  ";
    switch (value) {
      case Json.Obj(final Map<String, Json> members) when !members.isEmpty() -> {
        String separator = "{";
        for (final Map.Entry<String, Json> member : members.entrySet()) {
          out.append(separator).append(inner);
          COMPACT.appendString(out, member.getKey());
          out.append(": ");
          appendPretty(out, member.getValue(), inner);
          separator = ",";
        }
        out.append(lineStart).append('}');
      }
      case Json.Arr(final List<Json> items) when !items.isEmpty() -> {
        String separator = "[";
        for (final Json item : items) {
          out.append(separator).append(inner);
          appendPretty(out, item, inner);
          separator = ",";
        }
        out.append(lineStart).append(']');
      }
      default -> COMPACT.append(out, value);
    }
  }

  private void append(final StringBuilder out, final Json value) {
    switch (value) {
      case final Json.Obj object -> appendMembers(out, object.members());
      case final Json.Arr array -> {
        out.append('[');
        String separator = "";
        for (final Json item : array.items()) {
          out.append(separator);
          append(out, item);
          separator = itemSeparator;
        }
        out.append(']');
      }
      case Json.Str(final String text) -> appendString(out, text);
      case Json.Num(final String source) -> out.append(source);
      case Json.Bool(final boolean flag) -> out.append(flag);
      case Json.Null() -> out.append("null");
    }
  }

  private void appendMembers(final StringBuilder out, final Map<String, Json> members) {
    out.append('{');
    String separator = "";
    for (final Map.Entry<String, Json> member : members.entrySet()) {
      out.append(separator);
      appendString(out, member.getKey());
      out.append(nameSeparator);
      append(out, member.getValue());
      separator = itemSeparator;
    }
    out.append('}');
  }

  private void appendString(final StringBuilder out, final String text) {
    out.append('"');
    int copied = 0;
    for (int i = 0; i < text.length(); i++) {
      final char c = text.charAt(i);
      if (isPlain(c) || (c > LAST_ASCII && !needsAsciiEscape(c) && !isLoneSurrogate(text, i))) {
        continue;
      }
      out.append(text, copied, i);
      copied = i + 1;
      switch (c) {
        case '"' -> out.append("\\\"");
        case '\\' -> out.append("\\\\");
        case '\n' -> out.append("\\n");
        case '\r' -> out.append("\\r");
        case '\t' -> out.append("\\t");
        case '\f' -> out.append("\\f");
        case '\b' -> out.append("\\b");
        default -> out.append(String.format("\\u%04x", (int) c));
      }
    }
    out.append(text, copied, text.length()).append('"');
  }

  private static boolean isPlain(final char c) {
    return c >= FIRST_PRINTABLE && c <= LAST_ASCII && c != '"' && c != '\\';
  }

  private boolean needsAsciiEscape(final char c) {
    return asciiOnly && c > LAST_ASCII;
  }

  // Python cannot encode a lone surrogate as UTF-8; escaping keeps the request valid.
  private static boolean isLoneSurrogate(final String text, final int index) {
    final char c = text.charAt(index);
    if (Character.isHighSurrogate(c)) {
      return index + 1 == text.length() || !Character.isLowSurrogate(text.charAt(index + 1));
    }
    return Character.isLowSurrogate(c)
        && (index == 0 || !Character.isHighSurrogate(text.charAt(index - 1)));
  }
}
