// Ported from Headroom 0.46.0: headroom/transforms/lossless_compaction.py
// Copyright 2025 Headroom Contributors. Licensed under the Apache License, Version 2.0.
package io.github.ghiloufibg.svigrum.transforms;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Writes the folder that listed files share once, on a line above them. */
final class PathFolds {
  private static final Pattern ROW =
      PythonText.regex("^((?:\\.{0,2}/)?(?:(?=[^/]*\\w)[^/\\s:<>;]+/)+)([^/\\s:<>;]+)$");
  private static final Pattern WINDOWS_ROW =
      PythonText.regex(
          "^((?:\\.{0,2}/|\\.{1,2}\\\\)?(?:(?=[^/\\\\]*\\w)[^/\\\\\\s:<>;]+[/\\\\])+)"
              + "([^/\\\\\\s:<>;]+)$");

  private PathFolds() {}

  /** Returns the text unchanged unless every line is a path. */
  static String fold(final String text, final boolean windows) {
    final Rows rows = Rows.of(text);
    final List<String> out = new ArrayList<>();
    String current = null;
    int paths = 0;
    for (final String row : rows.rows()) {
      if (row.isEmpty()) {
        out.add(row);
        current = null;
        continue;
      }
      final Matcher matcher = (windows ? WINDOWS_ROW : ROW).matcher(row);
      if (!matcher.lookingAt()) {
        return text;
      }
      paths++;
      if (!matcher.group(1).equals(current)) {
        current = matcher.group(1);
        out.add(current);
      }
      out.add(matcher.group(2));
    }
    return paths < 2 ? text : new Rows(out, rows.endsLine()).join();
  }

  static String unfold(final String text, final boolean windows) {
    return Rows.of(text).map(rows -> unfold(rows, windows)).join();
  }

  private static List<String> unfold(final List<String> rows, final boolean windows) {
    final List<String> out = new ArrayList<>();
    String current = null;
    for (int i = 0; i < rows.size(); i++) {
      final String row = rows.get(i);
      if (current != null && isFileName(row, windows)) {
        out.add(current + row);
      } else if ((row.endsWith("/") || (windows && row.endsWith("\\")))
          && i + 1 < rows.size()
          && isFileName(rows.get(i + 1), windows)) {
        current = row;
      } else {
        current = null;
        out.add(row);
      }
    }
    return out;
  }

  private static boolean isFileName(final String row, final boolean windows) {
    return !row.isEmpty() && row.indexOf('/') < 0 && !(windows && row.indexOf('\\') >= 0);
  }
}
