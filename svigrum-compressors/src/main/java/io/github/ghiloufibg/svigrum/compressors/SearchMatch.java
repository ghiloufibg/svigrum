// Ported from Headroom 0.46.0: crates/headroom-core/src/transforms/search_compressor.rs
// Copyright 2025 Headroom Contributors. Licensed under the Apache License, Version 2.0.
package io.github.ghiloufibg.svigrum.compressors;

import java.math.BigInteger;
import java.util.Optional;

/** One line of grep-like output: {@code file:12:content}, or {@code file-12-content}. */
record SearchMatch(String line, String file, BigInteger number, int numberStart, int contentStart) {
  private static final int MAX_NUMBER_BITS = 64;
  private static final int MAX_EXTENSION = 8;

  /** The place of a line number, and whether the text before it is certainly a file name. */
  private record Marker(int separator, int end, boolean certain) {}

  static Optional<SearchMatch> parse(final String line) {
    final String text = Text.trimStart(line);
    return marker(text)
        .map(
            marker -> {
              final int indent = line.length() - text.length();
              return new SearchMatch(
                  line,
                  text.substring(0, marker.separator()),
                  new BigInteger(text.substring(marker.separator() + 1, marker.end())),
                  indent + marker.separator() + 1,
                  indent + marker.end() + 1);
            })
        .filter(match -> match.number().bitLength() <= MAX_NUMBER_BITS);
  }

  String content() {
    return line.substring(contentStart);
  }

  String withoutFile() {
    return line.substring(numberStart);
  }

  private static Optional<Marker> marker(final String text) {
    final Optional<Marker> colon = scan(text, ":", true);
    final Optional<Marker> dash = scan(text, "-", true);
    if (dash.isPresent()
        && dash.get().certain()
        && colon.filter(found -> found.separator() > dash.get().end()).isPresent()) {
      return dash;
    }
    return colon.or(() -> dash).or(() -> scan(text, ":-", false));
  }

  /** In strict mode, both separators are the same and nothing before them contains spaces. */
  private static Optional<Marker> scan(
      final String text, final String separators, final boolean strict) {
    Marker first = null;
    int i = startsWithDrive(text) ? 2 : 0;
    while (i < text.length()) {
      final char c = text.charAt(i);
      if (strict && isAsciiSpace(c)) {
        break;
      }
      if (separators.indexOf(c) < 0 || (i > 0 && ":-".indexOf(text.charAt(i - 1)) >= 0)) {
        i++;
        continue;
      }
      int end = i + 1;
      while (end < text.length() && Text.isDigit(text.charAt(end))) {
        end++;
      }
      final boolean closed =
          end > i + 1
              && text.charAt(i + 1) != '0'
              && end < text.length()
              && (strict ? text.charAt(end) == c : separators.indexOf(text.charAt(end)) >= 0);
      if (!closed) {
        i++;
        continue;
      }
      if (i == 0) {
        return Optional.empty();
      }
      final boolean certain =
          !separators.equals("-")
              || endsWithFileName(text.substring(0, i))
              || !startsWithPath(text.substring(end + 1));
      if (certain) {
        return Optional.of(new Marker(i, end, true));
      }
      first = first == null ? new Marker(i, end, false) : first;
      i = end + 1;
    }
    return Optional.ofNullable(first);
  }

  private static boolean isAsciiSpace(final char c) {
    return c == ' ' || c == '\t' || c == '\n' || c == '\f' || c == '\r';
  }

  private static boolean startsWithDrive(final String text) {
    return text.length() >= 3
        && Text.isAlphanumeric(text.charAt(0))
        && !Text.isDigit(text.charAt(0))
        && text.charAt(1) == ':'
        && isPathSeparator(text.charAt(2));
  }

  private static boolean isPathSeparator(final char c) {
    return c == '/' || c == '\\';
  }

  private static boolean endsWithFileName(final String path) {
    return hasExtension(
        path.substring(Math.max(path.lastIndexOf('/'), path.lastIndexOf('\\')) + 1));
  }

  private static boolean startsWithPath(final String text) {
    final var words = Text.words(text);
    if (words.isEmpty()) {
      return false;
    }
    final String word = words.getFirst();
    return word.contains("/") || word.contains("\\") || hasExtension(word);
  }

  private static boolean hasExtension(final String word) {
    for (int dot = word.indexOf('.'); dot >= 0; dot = word.indexOf('.', dot + 1)) {
      int end = dot + 1;
      boolean letter = false;
      while (end < word.length() && Text.isAlphanumeric(word.charAt(end))) {
        letter |= !Text.isDigit(word.charAt(end));
        end++;
      }
      if (letter && end - dot - 1 <= MAX_EXTENSION) {
        return true;
      }
    }
    return false;
  }
}
