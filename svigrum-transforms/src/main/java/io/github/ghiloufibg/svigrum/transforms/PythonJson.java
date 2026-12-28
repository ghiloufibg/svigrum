package io.github.ghiloufibg.svigrum.transforms;

import io.github.ghiloufibg.svigrum.core.json.Json;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Reads a JSON value that may be followed by other text. Accepts what Python's parser accepts:
 * {@code NaN}, infinities and unpaired surrogates too.
 */
final class PythonJson {
  private static final int MAX_DEPTH = 900;

  private final String text;
  private int position;

  private PythonJson(final String text, final int position) {
    this.text = text;
    this.position = position;
  }

  record Decoded(Json value, int end) {}

  /** Thrown when a value is nested too deeply to be looked at. */
  static final class TooDeepException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    TooDeepException() {
      super("JSON nested too deeply", null, false, false);
    }
  }

  private static final class InvalidException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    InvalidException() {
      super("Invalid JSON", null, false, false);
    }
  }

  /** Reads the value that starts exactly at {@code start}. */
  static Optional<Decoded> decode(final String text, final int start) {
    final PythonJson reader = new PythonJson(text, start);
    try {
      final Json value = reader.value(0);
      return Optional.of(new Decoded(value, reader.position));
    } catch (final InvalidException e) {
      return Optional.empty();
    }
  }

  /** Reads a text that holds one value and nothing else but spaces. */
  static Optional<Json> parse(final String text) {
    final PythonJson reader = new PythonJson(text, 0);
    try {
      reader.skipSpaces();
      final Json value = reader.value(0);
      reader.skipSpaces();
      return reader.position == text.length() ? Optional.of(value) : Optional.empty();
    } catch (final InvalidException e) {
      return Optional.empty();
    }
  }

  static boolean isValid(final String text) {
    try {
      return parse(text).isPresent();
    } catch (final TooDeepException e) {
      return false;
    }
  }

  private Json value(final int depth) {
    return switch (peek()) {
      case '{' -> object(depth);
      case '[' -> array(depth);
      case '"' -> new Json.Str(string());
      case 't' -> literal("true", new Json.Bool(true));
      case 'f' -> literal("false", new Json.Bool(false));
      case 'n' -> literal("null", Json.NULL);
      case 'N' -> literal("NaN", new Json.Num("NaN"));
      case 'I' -> literal("Infinity", new Json.Num("Infinity"));
      default ->
          text.startsWith("-Infinity", position)
              ? literal("-Infinity", new Json.Num("-Infinity"))
              : number();
    };
  }

  private char peek() {
    if (position >= text.length()) {
      throw new InvalidException();
    }
    return text.charAt(position);
  }

  private void skipSpaces() {
    while (position < text.length() && " \t\n\r".indexOf(text.charAt(position)) >= 0) {
      position++;
    }
  }

  private boolean accept(final char wanted) {
    if (peek() == wanted) {
      position++;
      return true;
    }
    return false;
  }

  private void expect(final char wanted) {
    if (!accept(wanted)) {
      throw new InvalidException();
    }
  }

  private Json literal(final String name, final Json value) {
    if (!text.startsWith(name, position)) {
      throw new InvalidException();
    }
    position += name.length();
    return value;
  }

  private Json object(final int depth) {
    enter(depth);
    final Map<String, Json> members = new LinkedHashMap<>();
    skipSpaces();
    if (accept('}')) {
      return new Json.Obj(members);
    }
    while (true) {
      if (peek() != '"') {
        throw new InvalidException();
      }
      final String name = string();
      skipSpaces();
      expect(':');
      skipSpaces();
      members.put(name, value(depth + 1));
      skipSpaces();
      if (accept('}')) {
        return new Json.Obj(members);
      }
      expect(',');
      skipSpaces();
    }
  }

  private Json array(final int depth) {
    enter(depth);
    final List<Json> items = new ArrayList<>();
    skipSpaces();
    if (accept(']')) {
      return new Json.Arr(items);
    }
    while (true) {
      items.add(value(depth + 1));
      skipSpaces();
      if (accept(']')) {
        return new Json.Arr(items);
      }
      expect(',');
      skipSpaces();
    }
  }

  private void enter(final int depth) {
    if (depth >= MAX_DEPTH) {
      throw new TooDeepException();
    }
    position++;
  }

  private Json number() {
    final int start = position;
    if (peek() == '-') {
      position++;
    }
    if (!accept('0')) {
      digits();
    }
    fraction();
    exponent();
    return new Json.Num(text.substring(start, position));
  }

  private void digits() {
    final int start = position;
    while (isDigitAt(position)) {
      position++;
    }
    if (position == start) {
      throw new InvalidException();
    }
  }

  private void fraction() {
    if (position < text.length() && text.charAt(position) == '.' && isDigitAt(position + 1)) {
      position++;
      digits();
    }
  }

  private void exponent() {
    if (position < text.length() && (text.charAt(position) | 0x20) == 'e') {
      final int next = position + 1;
      final boolean signed = next < text.length() && "+-".indexOf(text.charAt(next)) >= 0;
      if (isDigitAt(signed ? next + 1 : next)) {
        position = signed ? next + 1 : next;
        digits();
      }
    }
  }

  private boolean isDigitAt(final int index) {
    return index < text.length() && text.charAt(index) >= '0' && text.charAt(index) <= '9';
  }

  private String string() {
    final int start = ++position;
    while (position < text.length()) {
      final char c = text.charAt(position);
      if (c == '"') {
        return text.substring(start, position++);
      }
      if (c == '\\') {
        return escapedString(start);
      }
      if (c < ' ') {
        break;
      }
      position++;
    }
    throw new InvalidException();
  }

  private String escapedString(final int start) {
    final StringBuilder value = new StringBuilder(text.substring(start, position));
    while (position < text.length()) {
      final char c = text.charAt(position++);
      if (c == '"') {
        return value.toString();
      }
      if (c < ' ') {
        break;
      }
      value.append(c == '\\' ? escape() : c);
    }
    throw new InvalidException();
  }

  private char escape() {
    final char c = peek();
    position++;
    return switch (c) {
      case '"', '\\', '/' -> c;
      case 'b' -> '\b';
      case 'f' -> '\f';
      case 'n' -> '\n';
      case 'r' -> '\r';
      case 't' -> '\t';
      case 'u' -> unicode();
      default -> throw new InvalidException();
    };
  }

  private char unicode() {
    int value = 0;
    for (int i = 0; i < 4; i++) {
      final char c = peek();
      final int digit = c < 0x80 ? Character.digit(c, 16) : -1;
      if (digit < 0) {
        throw new InvalidException();
      }
      value = value * 16 + digit;
      position++;
    }
    return (char) value;
  }
}
