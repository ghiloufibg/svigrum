// Ported from Headroom 0.46.0: headroom/transforms/dense_line_elider.py
// Copyright 2025 Headroom Contributors. Licensed under the Apache License, Version 2.0.
package io.github.ghiloufibg.svigrum.transforms;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/** Cuts the middle out of long lines without spaces, such as minified code or encoded data. */
final class DenseLines {
  private static final int MIN_LINE = 300;
  private static final int MIN_TOTAL = 2000;
  private static final int HEAD = 160;
  private static final int TAIL = 80;
  private static final double MAX_SPACES = 0.06;
  private static final double MAX_NON_ASCII = 0.1;

  private DenseLines() {}

  /** A text without the middle of {@code count} lines. */
  record Shortened(String text, int count) {}

  static Optional<Shortened> shorten(final String text) {
    if (text.length() < MIN_LINE) {
      return Optional.empty();
    }
    final List<String> out = new ArrayList<>();
    int total = 0;
    int count = 0;
    for (final String line : PythonText.lines(text)) {
      final int length = line.length() < MIN_LINE ? 0 : PythonText.length(line);
      if (length >= MIN_LINE && isDense(line, length)) {
        total += length;
        count++;
        out.add(
            PythonText.head(line, HEAD)
                + " ...["
                + (length - HEAD - TAIL)
                + " chars of dense machine-generated content elided]... "
                + PythonText.tail(line, TAIL));
      } else {
        out.add(line);
      }
    }
    return total < MIN_TOTAL
        ? Optional.empty()
        : Optional.of(new Shortened(String.join("\n", out), count));
  }

  private static boolean isDense(final String line, final int length) {
    if (line.indexOf('\t') >= 0
        || (double) PythonText.count(line, ' ') / length >= MAX_SPACES
        || line.codePoints().filter(c -> c >= 0x80).count() > length * MAX_NON_ASCII) {
      return false;
    }
    final String text = PythonText.strip(line);
    if ((text.startsWith("{") || text.startsWith("["))
        && (text.endsWith("}") || text.endsWith("]"))) {
      return false;
    }
    final EmbeddedJson.Found json = EmbeddedJson.documents(line);
    return json.complete() && json.spans().isEmpty();
  }
}
