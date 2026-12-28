package io.github.ghiloufibg.svigrum.compressors;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.SortedSet;
import java.util.TreeSet;

/**
 * Text rules of the reference, which Java's own methods do not follow: Unicode's White_Space
 * property, ASCII character classes, and lengths in UTF-8 bytes.
 */
final class Text {
  private static final int CCR_KEY_LENGTH = 24;

  /** The order of UTF-8 bytes, which differs from Java's order for characters beyond U+FFFF. */
  static final Comparator<String> BY_CODE_POINT = Text::compareCodePoints;

  private Text() {}

  private static int compareCodePoints(final String left, final String right) {
    final int length = Math.min(left.length(), right.length());
    for (int i = 0; i < length; i++) {
      final char a = left.charAt(i);
      final char b = right.charAt(i);
      if (a != b) {
        return Character.isSurrogate(a) == Character.isSurrogate(b)
            ? Character.compare(a, b)
            : Character.isSurrogate(a) ? 1 : -1;
      }
    }
    return Integer.compare(left.length(), right.length());
  }

  static boolean isLetter(final int c) {
    return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z');
  }

  static boolean isSpace(final int c) {
    return (c >= '\t' && c <= '\r')
        || c == ' '
        || c == 0x85
        || c == 0xA0
        || c == 0x1680
        || (c >= 0x2000 && c <= 0x200A)
        || c == 0x2028
        || c == 0x2029
        || c == 0x202F
        || c == 0x205F
        || c == 0x3000;
  }

  static boolean isDigit(final int c) {
    return c >= '0' && c <= '9';
  }

  static boolean isAlphanumeric(final int c) {
    return isDigit(c) || isLetter(c);
  }

  static boolean isWordCharacter(final int c) {
    return isAlphanumeric(c) || c == '_';
  }

  static String trimStart(final String text) {
    int start = 0;
    while (start < text.length() && isSpace(text.charAt(start))) {
      start++;
    }
    return text.substring(start);
  }

  static String trimEnd(final String text) {
    int end = text.length();
    while (end > 0 && isSpace(text.charAt(end - 1))) {
      end--;
    }
    return text.substring(0, end);
  }

  static String trim(final String text) {
    return trimEnd(trimStart(text));
  }

  /** Splits at every line feed, keeping empty lines and carriage returns. */
  static List<String> lines(final String text) {
    return List.of(text.split("\n", -1));
  }

  static List<String> words(final String text) {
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

  static boolean isCjk(final int c) {
    return (c >= 0x3040 && c <= 0x30FF)
        || (c >= 0x3400 && c <= 0x4DBF)
        || (c >= 0x4E00 && c <= 0x9FFF)
        || (c >= 0xAC00 && c <= 0xD7AF)
        || (c >= 0xF900 && c <= 0xFAFF);
  }

  /** Every pair of adjacent CJK characters. These scripts do not separate words by spaces. */
  static SortedSet<String> cjkPairs(final String text) {
    final SortedSet<String> pairs = new TreeSet<>();
    for (int i = 0; i + 1 < text.length(); i++) {
      if (isCjk(text.charAt(i)) && isCjk(text.charAt(i + 1))) {
        pairs.add(text.substring(i, i + 2));
      }
    }
    return pairs;
  }

  /** How many ASCII digits a text starts with. */
  static int leadingDigits(final String text) {
    int count = 0;
    while (count < text.length() && isDigit(text.charAt(count))) {
      count++;
    }
    return count;
  }

  /** Whether every character is an ASCII letter or digit, or one of {@code others}. */
  static boolean isMadeOf(final String text, final String others) {
    return text.chars().allMatch(c -> isAlphanumeric(c) || others.indexOf(c) >= 0);
  }

  static int byteLength(final String text) {
    int length = 0;
    for (int i = 0; i < text.length(); i++) {
      final char c = text.charAt(i);
      if (c < 0x80) {
        length++;
      } else if (c < 0x800) {
        length += 2;
      } else if (Character.isHighSurrogate(c)
          && i + 1 < text.length()
          && Character.isLowSurrogate(text.charAt(i + 1))) {
        length += 4;
        i++;
      } else {
        length += 3;
      }
    }
    return length;
  }

  static byte[] md5(final String text) {
    try {
      return MessageDigest.getInstance("MD5").digest(text.getBytes(StandardCharsets.UTF_8));
    } catch (final NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  /** The key under which the original of a compressed text can be retrieved. */
  static String retrievalKey(final String original) {
    return HexFormat.of().formatHex(md5(original)).substring(0, CCR_KEY_LENGTH);
  }
}
