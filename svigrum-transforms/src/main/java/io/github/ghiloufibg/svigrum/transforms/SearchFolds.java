// Ported from Headroom 0.46.0: headroom/transforms/lossless_compaction.py
// Copyright 2025 Headroom Contributors. Licensed under the Apache License, Version 2.0.
package io.github.ghiloufibg.svigrum.transforms;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Writes the file or folder that search results share once, on a line above them. */
final class SearchFolds {
  private static final Pattern ROW = PythonText.regex("^([^\\n:]+):(\\d+):(.*)$");
  private static final Pattern FOLDED_ROW = PythonText.regex("^(\\d+):(.*)$");
  private static final Pattern FILE_ROW = PythonText.regex("^([^/\\n:]+):(\\d+):(.*)$");

  private SearchFolds() {}

  private record Split(String heading, String rest) {}

  /** With {@code clocks}, times such as {@code 10:20:30} are not split. */
  static String byFile(final String text, final boolean clocks) {
    return Rows.of(text).map(rows -> foldByFile(rows, clocks)).join();
  }

  private static List<String> foldByFile(final List<String> rows, final boolean clocks) {
    final List<Split> splits = splits(rows, clocks);
    final List<String> out = new ArrayList<>();
    String current = null;
    for (int i = 0; i < rows.size(); i++) {
      final String row = rows.get(i);
      final Split split = splits.get(i);
      final boolean last = i + 1 == rows.size();
      if (split == null
          || (clocks
              && !last
              && Clocks.keepsColon(rows.get(i + 1))
              && Clocks.opensClock(split.heading()))) {
        out.add(row);
        current = null;
        continue;
      }
      if (!split.heading().equals(current)) {
        final Split next = last ? null : splits.get(i + 1);
        if (split.heading().length() + split.rest().length() == row.length()
            && (next == null || !next.heading().equals(split.heading()))) {
          out.add(row);
          current = null;
          continue;
        }
        current = split.heading();
        out.add(current);
      }
      out.add(split.rest());
    }
    return out;
  }

  private static List<Split> splits(final List<String> rows, final boolean clocks) {
    final List<Split> splits = new ArrayList<>(Collections.nCopies(rows.size(), null));
    final Map<Integer, Integer> hours = new LinkedHashMap<>();
    final Set<String> files = new HashSet<>();
    for (int i = 0; i < rows.size(); i++) {
      final String row = rows.get(i);
      final Matcher matcher = ROW.matcher(row);
      if (row.indexOf(':') < 0 || Clocks.startsWithTime(row) || !matcher.lookingAt()) {
        continue;
      }
      final String path = matcher.group(1);
      int cut = matcher.start(2);
      if (clocks && Clocks.isClockAt(row, cut) && Clocks.opensClock(path)) {
        cut--;
      }
      splits.set(i, new Split(path, row.substring(cut)));
      final int hour = clocks ? withoutDigits(path) : path.length();
      if (hour < path.length()
          && Clocks.isClockAt(row, hour)
          && Clocks.opensClock(row.substring(0, hour))) {
        hours.put(i, hour);
      } else {
        files.add(path);
      }
    }
    hours.forEach(
        (i, hour) -> {
          if (!files.contains(splits.get(i).heading())) {
            splits.set(i, new Split(rows.get(i).substring(0, hour), rows.get(i).substring(hour)));
          }
        });
    return splits;
  }

  private static int withoutDigits(final String path) {
    int end = path.length();
    while (end > 0 && path.charAt(end - 1) >= '0' && path.charAt(end - 1) <= '9') {
      end--;
    }
    return end;
  }

  static String unfoldByFile(final String text, final boolean clocks) {
    return Rows.of(text).map(rows -> unfoldByFile(rows, clocks)).join();
  }

  private static List<String> unfoldByFile(final List<String> rows, final boolean clocks) {
    final List<String> out = new ArrayList<>();
    String current = null;
    boolean clock = false;
    for (int i = 0; i < rows.size(); i++) {
      final String row = rows.get(i);
      final boolean folded = FOLDED_ROW.matcher(row).lookingAt();
      if (current != null && (folded || (clock && Clocks.keepsColon(row)))) {
        final boolean joined = clock && (row.startsWith(":") || Clocks.isClockAt(row, 0));
        out.add(current + (joined ? "" : ":") + row);
        continue;
      }
      if (!folded && i + 1 < rows.size()) {
        clock = clocks && Clocks.opensClock(row);
        if (FOLDED_ROW.matcher(rows.get(i + 1)).lookingAt()
            || (clock && Clocks.keepsColon(rows.get(i + 1)))) {
          current = row;
          continue;
        }
      }
      current = null;
      out.add(row);
    }
    return out;
  }

  static String byFolder(final String text, final boolean windows) {
    return Rows.of(text).map(rows -> foldByFolder(rows, windows)).join();
  }

  private static List<String> foldByFolder(final List<String> rows, final boolean windows) {
    final List<String> out = new ArrayList<>();
    String current = null;
    for (final String row : rows) {
      final Matcher matcher = ROW.matcher(row);
      final boolean found =
          row.indexOf(':') >= 0 && !Clocks.startsWithTime(row) && matcher.lookingAt();
      final int cut = found ? folderEnd(matcher.group(1), windows) : 0;
      if (cut == 0) {
        out.add(row);
        current = null;
        continue;
      }
      final String folder = row.substring(0, cut);
      if (!folder.equals(current)) {
        current = folder;
        out.add(folder);
      }
      out.add(row.substring(cut));
    }
    return out;
  }

  private static int folderEnd(final String path, final boolean windows) {
    return Math.max(path.lastIndexOf('/'), windows ? path.lastIndexOf('\\') : -1) + 1;
  }

  static String unfoldByFolder(final String text, final boolean windows) {
    return Rows.of(text).map(rows -> unfoldByFolder(rows, windows)).join();
  }

  private static List<String> unfoldByFolder(final List<String> rows, final boolean windows) {
    final List<String> out = new ArrayList<>();
    String current = null;
    for (int i = 0; i < rows.size(); i++) {
      final String row = rows.get(i);
      if (current != null && FILE_ROW.matcher(row).lookingAt()) {
        out.add(current + row);
      } else if ((row.endsWith("/") || (windows && row.endsWith("\\")))
          && i + 1 < rows.size()
          && FILE_ROW.matcher(rows.get(i + 1)).lookingAt()) {
        current = row;
      } else {
        current = null;
        out.add(row);
      }
    }
    return out;
  }
}
