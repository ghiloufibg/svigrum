package io.github.ghiloufibg.svigrum.transforms;

import java.nio.charset.StandardCharsets;

/**
 * Counts tokens as OpenAI models do. For other models this is an approximation.
 *
 * <p>Both encodings first cut a text into pieces such as words. The patterns that define them are
 * written out here as code, because regular expressions take most of the time otherwise.
 */
public final class ModelTokens implements TokenCounter {
  private static final class Cl100k {
    static final ModelTokens COUNTER = new ModelTokens(Vocabulary.load("cl100k_base"), false);
  }

  private static final class O200k {
    static final ModelTokens COUNTER = new ModelTokens(Vocabulary.load("o200k_base"), true);
  }

  private static final int NO_MATCH = -1;
  private static final int LINE_BREAK = 1;
  private static final int SPACE = 2;
  private static final int UPPER = 4;
  private static final int LOWER = 8;
  private static final int OTHER_LETTER = 16;
  private static final int MARK = 32;
  private static final int NUMBER = 64;
  private static final int SIGN = 128;
  private static final int LETTER = UPPER | LOWER | OTHER_LETTER;
  private static final byte[] ASCII = new byte[128];

  static {
    for (int c = 0; c < ASCII.length; c++) {
      ASCII[c] = (byte) kindOf(c);
    }
  }

  private final Vocabulary vocabulary;
  private final boolean splitsAtCapitals;

  private ModelTokens(final Vocabulary vocabulary, final boolean splitsAtCapitals) {
    this.vocabulary = vocabulary;
    this.splitsAtCapitals = splitsAtCapitals;
  }

  public static TokenCounter of(final String model) {
    final boolean isOld =
        model.startsWith("gpt-3.5")
            || (model.startsWith("gpt-4")
                && !model.startsWith("gpt-4o")
                && !model.startsWith("gpt-4.1"));
    return isOld ? Cl100k.COUNTER : O200k.COUNTER;
  }

  private static int kindOf(final int c) {
    if (c == '\n' || c == '\r') {
      return LINE_BREAK | SPACE;
    }
    if (Character.isWhitespace(c) && (c < 0x1C || c > 0x1F)
        || Character.isSpaceChar(c)
        || c == 0x85) {
      return SPACE;
    }
    return switch (Character.getType(c)) {
      case Character.UPPERCASE_LETTER, Character.TITLECASE_LETTER -> UPPER;
      case Character.LOWERCASE_LETTER -> LOWER;
      case Character.MODIFIER_LETTER, Character.OTHER_LETTER -> OTHER_LETTER;
      case Character.NON_SPACING_MARK, Character.ENCLOSING_MARK, Character.COMBINING_SPACING_MARK ->
          MARK;
      case Character.DECIMAL_DIGIT_NUMBER, Character.LETTER_NUMBER, Character.OTHER_NUMBER ->
          NUMBER;
      default -> SIGN;
    };
  }

  @Override
  public int count(final String text) {
    final byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
    final boolean isAscii = bytes.length == text.length();
    int count = 0;
    int start = 0;
    int byteStart = 0;
    while (start < text.length()) {
      final int end = pieceEnd(text, start);
      final int byteEnd = byteStart + (isAscii ? end - start : utf8Length(text, start, end));
      count += vocabulary.count(bytes, byteStart, byteEnd);
      start = end;
      byteStart = byteEnd;
    }
    return count;
  }

  private static int utf8Length(final String text, final int start, final int end) {
    int length = 0;
    int i = start;
    while (i < end) {
      final int c = text.codePointAt(i);
      final boolean isLoneSurrogate = c >= 0xD800 && c <= 0xDFFF;
      length += c < 0x80 || isLoneSurrogate ? 1 : c < 0x800 ? 2 : c < 0x10000 ? 3 : 4;
      i += Character.charCount(c);
    }
    return length;
  }

  private static int kind(final String text, final int index) {
    if (index >= text.length()) {
      return 0;
    }
    final char c = text.charAt(index);
    return c < ASCII.length ? ASCII[c] & 0xFF : kindOf(text.codePointAt(index));
  }

  private static boolean is(final String text, final int index, final int kinds) {
    return (kind(text, index) & kinds) != 0;
  }

  private static int next(final String text, final int index) {
    return index
        + (Character.isHighSurrogate(text.charAt(index)) && index + 1 < text.length()
            ? Character.charCount(text.codePointAt(index))
            : 1);
  }

  /** Skips all characters of some kinds. */
  private static int skip(final String text, final int start, final int kinds) {
    int i = start;
    while (is(text, i, kinds)) {
      i = next(text, i);
    }
    return i;
  }

  private int pieceEnd(final String text, final int start) {
    final int word = splitsAtCapitals ? newWordEnd(text, start) : oldWordEnd(text, start);
    if (word != NO_MATCH) {
      return word;
    }
    if (is(text, start, NUMBER)) {
      int end = start;
      for (int i = 0; i < 3 && is(text, end, NUMBER); i++) {
        end = next(text, end);
      }
      return end;
    }
    final int signs = text.charAt(start) == ' ' ? start + 1 : start;
    if (is(text, signs, SIGN | MARK)) {
      int end = skip(text, signs, SIGN | MARK);
      while (is(text, end, LINE_BREAK)
          || (splitsAtCapitals && end < text.length() && text.charAt(end) == '/')) {
        end++;
      }
      return end;
    }
    return spaceEnd(text, start);
  }

  private static int spaceEnd(final String text, final int start) {
    final int end = skip(text, start, SPACE);
    for (int i = end - 1; i >= start; i--) {
      if (is(text, i, LINE_BREAK)) {
        return i + 1;
      }
    }
    // The last space belongs to the word after it.
    return end < text.length() && end - start > 1 ? end - 1 : end;
  }

  private static int oldWordEnd(final String text, final int start) {
    final int contraction = contractionEnd(text, start);
    if (contraction != start) {
      return contraction;
    }
    int letters = start;
    if (!is(text, start, LETTER)) {
      if (is(text, start, LINE_BREAK | NUMBER)) {
        return NO_MATCH;
      }
      letters = next(text, start);
    }
    final int end = skip(text, letters, LETTER);
    return end == letters ? NO_MATCH : end;
  }

  private static int newWordEnd(final String text, final int start) {
    final boolean mayHavePrefix = !is(text, start, LETTER | LINE_BREAK | NUMBER);
    final int afterPrefix = mayHavePrefix ? next(text, start) : start;
    int end = mayHavePrefix ? lowerWordEnd(text, afterPrefix) : NO_MATCH;
    end = end == NO_MATCH ? lowerWordEnd(text, start) : end;
    if (end == NO_MATCH) {
      final int capitals = skip(text, afterPrefix, UPPER | OTHER_LETTER | MARK);
      end = capitals == afterPrefix ? NO_MATCH : capitals;
    }
    if (end == NO_MATCH && mayHavePrefix) {
      final int capitals = skip(text, start, UPPER | OTHER_LETTER | MARK);
      end = capitals == start ? NO_MATCH : capitals;
    }
    return end == NO_MATCH ? NO_MATCH : contractionEnd(text, end);
  }

  /** Any capitals, then at least one letter that is none. */
  private static int lowerWordEnd(final String text, final int start) {
    final int capitals = skip(text, start, UPPER | OTHER_LETTER | MARK);
    if (is(text, capitals, LOWER)) {
      return skip(text, capitals, LOWER | OTHER_LETTER | MARK);
    }
    int end = capitals;
    while (end > start) {
      final int last = text.offsetByCodePoints(end, -1);
      if (is(text, last, OTHER_LETTER | MARK)) {
        return end;
      }
      end = last;
    }
    return NO_MATCH;
  }

  /** The end of an English ending such as {@code 'll}, or {@code start} if there is none. */
  private static int contractionEnd(final String text, final int start) {
    if (start + 1 >= text.length() || text.charAt(start) != '\'') {
      return start;
    }
    final char first = Character.toLowerCase(text.charAt(start + 1));
    if ("stmd".indexOf(first) >= 0 || first == 'ſ') {
      return start + 2;
    }
    final char second =
        start + 2 < text.length() ? Character.toLowerCase(text.charAt(start + 2)) : 0;
    final boolean isLong =
        (first == 'l' && second == 'l') || ((first == 'r' || first == 'v') && second == 'e');
    return isLong ? start + 3 : start;
  }
}
