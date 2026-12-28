// Ported from Headroom 0.46.0: headroom/transforms/lossless_compaction.py
// Copyright 2025 Headroom Contributors. Licensed under the Apache License, Version 2.0.
package io.github.ghiloufibg.svigrum.transforms;

import java.util.regex.Pattern;

/** Tells the times in a log apart from the line numbers of search results. */
final class Clocks {
  private static final Pattern TIMESTAMP =
      PythonText.regex(
          "^\\s*\\[?(?:\\d{4}-\\d{2}-\\d{2}[ T]\\d{1,2}:\\d{2}"
              + "|\\d{4}/\\d{2}/\\d{2}[ T]\\d{1,2}:\\d{2}"
              + "|\\d{2}/\\d{2}/\\d{2,4}[ T]\\d{1,2}:\\d{2}"
              + "|[A-Z][a-z]{2}\\s+\\d{1,2}\\s+\\d{1,2}:\\d{2}"
              + "|[IWEF]\\d{4}\\s+\\d{1,2}:\\d{2}"
              + "|[DIWEFA], \\[\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}"
              + "|[\\w.-]{1,255} [^\\s:]+ [^\\s:]+ \\[\\d{2}/[A-Z][a-z]{2}/\\d{4}:\\d{2}:\\d{2}"
              + "|\\d{1,2}:\\d{2}:\\d{2}(?:[.,]\\d+)?(?:\\s|\\]|$))");
  private static final Pattern BEFORE_CLOCK =
      PythonText.regex("(?:\\d{4}-\\d{2}-\\d{2}[ T]|, \\d{4} |\\| |[\\[=\\x22])$");
  static final Pattern CLOCK = PythonText.regex("\\d{1,2}:[0-5]\\d:[0-5]\\d(?!\\d)");

  private Clocks() {}

  static boolean startsWithTime(final String line) {
    return TIMESTAMP.matcher(line).lookingAt();
  }

  static boolean opensClock(final String text) {
    return !text.isEmpty()
        && " T=[\"".indexOf(text.charAt(text.length() - 1)) >= 0
        && BEFORE_CLOCK.matcher(text).find();
  }

  static boolean isClockAt(final String line, final int start) {
    return CLOCK.matcher(line).useTransparentBounds(true).region(start, line.length()).lookingAt();
  }

  static boolean keepsColon(final String row) {
    return row.startsWith(":") && isClockAt(row, 1);
  }
}
