package io.github.ghiloufibg.svigrum.transforms;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/** Text rules of Python, which the reference's routing is written in. */
public final class PythonText {
  private static final String WORD = "\\p{L}\\p{N}_";
  private static final String SPACES =
      "\\t-\\r\\x1c-\\x20\\x85\\xa0\\u1680\\u2000-\\u200a\\u2028\\u2029\\u202f\\u205f\\u3000";
  private static final String LINE_ENDS = "\n\u000B\f\u001C\u001D\u001E\u0085\u2028\u2029";

  private PythonText() {}

  static boolean isSpace(final int c) {
    return (c >= '\t' && c <= '\r')
        || (c >= 0x1C && c <= ' ')
        || (c >= 0x80
            && (c == 0x85
                || c == 0xA0
                || c == 0x1680
                || (c >= 0x2000 && c <= 0x200A)
                || c == 0x2028
                || c == 0x2029
                || c == 0x202F
                || c == 0x205F
                || c == 0x3000));
  }

  static boolean isBlank(final String text) {
    return text.chars().allMatch(PythonText::isSpace);
  }

  static String stripStart(final String text) {
    int start = 0;
    while (start < text.length() && isSpace(text.charAt(start))) {
      start++;
    }
    return text.substring(start);
  }

  static String stripEnd(final String text) {
    int end = text.length();
    while (end > 0 && isSpace(text.charAt(end - 1))) {
      end--;
    }
    return text.substring(0, end);
  }

  public static String strip(final String text) {
    return stripEnd(stripStart(text));
  }

  /** Removes the characters of {@code set} from both ends. */
  static String strip(final String text, final String set) {
    int start = 0;
    int end = text.length();
    while (start < end && set.indexOf(text.charAt(start)) >= 0) {
      start++;
    }
    while (end > start && set.indexOf(text.charAt(end - 1)) >= 0) {
      end--;
    }
    return text.substring(start, end);
  }

  public static List<String> words(final String text) {
    final List<String> words = new ArrayList<>();
    int start = -1;
    for (int i = 0; i <= text.length(); i++) {
      final boolean space = i == text.length() || isSpace(text.charAt(i));
      if (space && start >= 0) {
        words.add(text.substring(start, i));
        start = -1;
      } else if (!space && start < 0) {
        start = i;
      }
    }
    return words;
  }

  static List<String> split(final String text, final char separator) {
    final List<String> parts = new ArrayList<>();
    int start = 0;
    for (int end = text.indexOf(separator); end >= 0; end = text.indexOf(separator, start)) {
      parts.add(text.substring(start, end));
      start = end + 1;
    }
    parts.add(text.substring(start));
    return parts;
  }

  public static List<String> lines(final String text) {
    return split(text, '\n');
  }

  static List<String> firstLines(final String text, final int limit) {
    final List<String> lines = new ArrayList<>();
    int start = 0;
    while (lines.size() < limit) {
      final int end = text.indexOf('\n', start);
      if (end < 0) {
        lines.add(text.substring(start));
        return lines;
      }
      lines.add(text.substring(start, end));
      start = end + 1;
    }
    return lines;
  }

  /** Splits at every kind of line end, which each line keeps. */
  static List<String> linesWithEnds(final String text) {
    final List<String> lines = new ArrayList<>();
    int start = 0;
    for (int i = 0; i < text.length(); i++) {
      final char c = text.charAt(i);
      final boolean pair = c == '\r' && i + 1 < text.length() && text.charAt(i + 1) == '\n';
      if (!pair && (c == '\r' || LINE_ENDS.indexOf(c) >= 0)) {
        lines.add(text.substring(start, i + 1));
        start = i + 1;
      }
    }
    if (start < text.length()) {
      lines.add(text.substring(start));
    }
    return lines;
  }

  static List<String> linesWithoutEnds(final String text) {
    return linesWithEnds(text).stream()
        .map(
            line -> {
              final int length = line.length();
              final char last = line.charAt(length - 1);
              if (last != '\r' && LINE_ENDS.indexOf(last) < 0) {
                return line;
              }
              return line.substring(0, line.endsWith("\r\n") ? length - 2 : length - 1);
            })
        .toList();
  }

  static int leadingSpaces(final String line) {
    int count = 0;
    while (count < line.length() && line.charAt(count) == ' ') {
      count++;
    }
    return count;
  }

  static int length(final String text) {
    return text.codePointCount(0, text.length());
  }

  static String head(final String text, final int characters) {
    return length(text) <= characters
        ? text
        : text.substring(0, text.offsetByCodePoints(0, characters));
  }

  static String tail(final String text, final int characters) {
    return length(text) <= characters
        ? text
        : text.substring(text.offsetByCodePoints(text.length(), -characters));
  }

  static int count(final String text, final char wanted) {
    int count = 0;
    for (int i = text.indexOf(wanted); i >= 0; i = text.indexOf(wanted, i + 1)) {
      count++;
    }
    return count;
  }

  /** Writes a text as a Python string literal. */
  static String quoted(final String text) {
    final char quote = text.indexOf('\'') >= 0 && text.indexOf('"') < 0 ? '"' : '\'';
    final StringBuilder out = new StringBuilder().append(quote);
    text.codePoints()
        .forEach(
            c -> {
              switch (c) {
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                case '\\' -> out.append("\\\\");
                default -> {
                  if (c == quote) {
                    out.append('\\').append(quote);
                  } else if (isPrintable(c)) {
                    out.appendCodePoint(c);
                  } else {
                    final String format =
                        c < 0x100 ? "\\x%02x" : c < 0x10000 ? "\\u%04x" : "\\U%08x";
                    out.append(format.formatted(c));
                  }
                }
              }
            });
    return out.append(quote).toString();
  }

  private static boolean isPrintable(final int c) {
    return switch (Character.getType(c)) {
      case Character.CONTROL,
          Character.FORMAT,
          Character.SURROGATE,
          Character.PRIVATE_USE,
          Character.UNASSIGNED,
          Character.LINE_SEPARATOR,
          Character.PARAGRAPH_SEPARATOR ->
          false;
      case Character.SPACE_SEPARATOR -> c == ' ';
      default -> true;
    };
  }

  /**
   * Compiles an expression whose {@code \s}, {@code \w}, {@code .}, {@code ^} and {@code $} mean
   * the same.
   */
  static Pattern regex(final String expression, final int flags) {
    final StringBuilder java = new StringBuilder();
    boolean inClass = false;
    for (int i = 0; i < expression.length(); i++) {
      final char c = expression.charAt(i);
      if (c == '\\') {
        final char escaped = expression.charAt(++i);
        switch (escaped) {
          case 's' -> java.append(inClass ? SPACES : "[" + SPACES + "]");
          case 'w' -> java.append(inClass ? WORD : "[" + WORD + "]");
          case 'S' -> java.append("[^" + SPACES + "]");
          default -> java.append(c).append(escaped);
        }
      } else if (inClass) {
        java.append(c == '[' ? "\\[" : c);
        inClass = c != ']';
      } else {
        java.append(c);
        inClass = c == '[';
      }
    }
    return Pattern.compile(
        java.toString(), flags | Pattern.UNIX_LINES | Pattern.UNICODE_CHARACTER_CLASS);
  }

  public static Pattern regex(final String expression) {
    return regex(expression, 0);
  }
}
