// Ported from Headroom 0.46.0: headroom/transforms/cache_aligner.py
// Copyright 2025 Headroom Contributors. Licensed under the Apache License, Version 2.0.
package io.github.ghiloufibg.svigrum.transforms;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Finds parts of a system prompt that may differ each time and so defeat the provider's cache. */
final class VolatileText {
  private static final String PUNCTUATION = ".,;:!?\"'()[]{}<>";
  private static final Pattern HEX = Pattern.compile("[0-9a-fA-F]+");
  private static final Pattern DATE =
      Pattern.compile(
          "(?:\\d{4}-(\\d\\d)-(\\d\\d)|\\d{4}(\\d\\d)(\\d\\d)|\\d{4}-?W\\d\\d(?:-?[1-7])?)"
              + "(?:.(?:[01]\\d|2[0-3])(?::?[0-5]\\d(?::?[0-5]\\d(?:[.,]\\d+)?)?)?"
              + "(?:Z|[+-]\\d\\d(?::?\\d\\d(?::?\\d\\d)?)?)?)?");
  private static final int UUID_LENGTH = 36;
  private static final int JWT_SEGMENTS = 3;
  private static final int MIN_JWT_SEGMENT = 4;

  private VolatileText() {}

  /** What kinds of changing text there are, in the order found, by the reference's names. */
  static List<String> kinds(final String text) {
    final List<String> kinds = new ArrayList<>();
    for (final String word : PythonText.words(text)) {
      final String token = PythonText.strip(word, PUNCTUATION);
      if (!token.isEmpty()) {
        kind(token).ifPresent(kinds::add);
      }
    }
    return List.copyOf(kinds);
  }

  private static Optional<String> kind(final String token) {
    if (isUuid(token)) {
      return Optional.of("uuid");
    }
    if (isJwt(token)) {
      return Optional.of("jwt");
    }
    if (isDate(token)) {
      return Optional.of("iso8601");
    }
    final int length = token.length();
    return (length == 32 || length == 40 || length == 64) && HEX.matcher(token).matches()
        ? Optional.of("hex_hash")
        : Optional.empty();
  }

  private static boolean isUuid(final String token) {
    return token.length() == UUID_LENGTH
        && PythonText.count(token, '-') == 4
        && HEX.matcher(token.replace("-", "")).matches();
  }

  private static boolean isJwt(final String token) {
    final List<String> segments = PythonText.split(token, '.');
    return segments.size() == JWT_SEGMENTS
        && segments.stream().allMatch(part -> part.length() >= MIN_JWT_SEGMENT && isBase64(part));
  }

  /** Skips other characters, as Python does when it decodes a segment. */
  private static boolean isBase64(final String segment) {
    final long digits =
        segment
            .chars()
            .filter(c -> c < 128 && (Character.isLetterOrDigit(c) || "-_+/".indexOf(c) >= 0))
            .count();
    final int padding = Math.floorMod(-segment.length(), 4);
    return segment.chars().allMatch(c -> c < 128)
        && digits % 4 != 1
        && Math.floorMod(-digits, 4) <= padding;
  }

  private static boolean isDate(final String token) {
    final Matcher date = DATE.matcher(token);
    if (token.length() < 8 || !(token.contains("T") || token.contains("-")) || !date.matches()) {
      return false;
    }
    final String month = date.group(1) == null ? date.group(3) : date.group(1);
    final String day = date.group(2) == null ? date.group(4) : date.group(2);
    return month == null || (isBetween(month, 1, 12) && isBetween(day, 1, 31));
  }

  private static boolean isBetween(final String number, final int first, final int last) {
    final int value = Integer.parseInt(number);
    return value >= first && value <= last;
  }
}
