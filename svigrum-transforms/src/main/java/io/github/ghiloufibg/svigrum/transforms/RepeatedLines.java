// Ported from Headroom 0.46.0: headroom/transforms/lossless_compaction.py
// Copyright 2025 Headroom Contributors. Licensed under the Apache License, Version 2.0.
package io.github.ghiloufibg.svigrum.transforms;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Writes lines that repeat once, followed by how often or from where they repeat. */
final class RepeatedLines {
  private static final Pattern RUN = Pattern.compile("\\.\\.\\. \\(repeated (\\d+) times\\)");
  private static final Pattern BLOCK =
      Pattern.compile("\\.\\.\\. \\(repeats (\\d+) lines from (\\d+) lines back\\)");
  private static final int MIN_BLOCK = 3;
  private static final int MAX_BLOCK = 64;
  private static final int MAX_CANDIDATES = 8;
  private static final int MAX_LINES = 20_000;
  private static final int MAX_DIGITS = 9;

  private RepeatedLines() {}

  static String foldRuns(final String text) {
    return Rows.of(text)
        .map(
            rows -> {
              final List<String> out = new ArrayList<>();
              int i = 0;
              while (i < rows.size()) {
                final String row = rows.get(i);
                int end = i + 1;
                while (end < rows.size() && rows.get(end).equals(row)) {
                  end++;
                }
                out.add(row);
                if (end - i > 1) {
                  out.add("... (repeated " + (end - i) + " times)");
                }
                i = end;
              }
              return out;
            })
        .join();
  }

  /** Returns {@code null} when the text would become longer than {@code limit}. */
  static String unfoldRuns(final String text, final int limit) {
    final Rows rows = Rows.of(text);
    final StringBuilder out = new StringBuilder();
    for (int i = 0; i < rows.rows().size(); i++) {
      final String row = rows.rows().get(i);
      final int times = i + 1 < rows.rows().size() ? number(RUN, rows.rows().get(i + 1), 1) : -1;
      if (times >= 0) {
        i++;
      }
      for (int n = 0; n < (times < 0 ? 1 : times); n++) {
        out.append(row).append('\n');
        if (out.length() > limit + 1) {
          return null;
        }
      }
    }
    return finish(out, rows, limit);
  }

  private static String finish(final StringBuilder out, final Rows rows, final int limit) {
    if (!rows.endsLine() && !out.isEmpty()) {
      out.setLength(out.length() - 1);
    }
    return out.length() > limit ? null : out.toString();
  }

  private static int number(final Pattern pattern, final String row, final int group) {
    final Matcher matcher = pattern.matcher(row);
    return matcher.matches() && matcher.group(group).length() <= MAX_DIGITS
        ? Integer.parseInt(matcher.group(group))
        : -1;
  }

  static String foldBlocks(final String text) {
    return Rows.of(text)
        .map(
            rows ->
                rows.size() < MIN_BLOCK * 2 || rows.size() > MAX_LINES ? rows : foldBlocks(rows))
        .join();
  }

  private static List<String> foldBlocks(final List<String> rows) {
    final Map<String, Deque<Integer>> positions = new HashMap<>();
    final List<String> out = new ArrayList<>();
    int i = 0;
    while (i < rows.size()) {
      int bestLength = 0;
      int bestDistance = 0;
      final Iterator<Integer> latestFirst =
          positions.getOrDefault(rows.get(i), new ArrayDeque<>()).descendingIterator();
      while (latestFirst.hasNext()) {
        final int start = latestFirst.next();
        final int length = commonLength(rows, start, i);
        if (length > bestLength) {
          bestLength = length;
          bestDistance = i - start;
        }
      }
      final String marker =
          "... (repeats " + bestLength + " lines from " + bestDistance + " lines back)";
      if (bestLength >= MIN_BLOCK
          && String.join("\n", rows.subList(i, i + bestLength)).length() > marker.length()) {
        out.add(marker);
      } else {
        bestLength = 1;
        out.add(rows.get(i));
      }
      for (final int end = i + bestLength; i < end; i++) {
        remember(positions, rows.get(i), i);
      }
    }
    return out;
  }

  private static int commonLength(final List<String> rows, final int start, final int current) {
    final int limit = Math.min(MAX_BLOCK, Math.min(rows.size() - current, current - start));
    int length = 0;
    while (length < limit && rows.get(start + length).equals(rows.get(current + length))) {
      length++;
    }
    return length;
  }

  private static void remember(
      final Map<String, Deque<Integer>> positions, final String row, final int index) {
    final Deque<Integer> known = positions.computeIfAbsent(row, key -> new ArrayDeque<>());
    known.add(index);
    if (known.size() > MAX_CANDIDATES) {
      known.remove();
    }
  }

  /** Returns {@code null} when the text would become longer than {@code limit}. */
  static String unfoldBlocks(final String text, final int limit) {
    final Rows rows = Rows.of(text);
    final List<String> out = new ArrayList<>();
    long length = 0;
    for (final String row : rows.rows()) {
      final int count = number(BLOCK, row, 1);
      final int distance = number(BLOCK, row, 2);
      final int start = out.size() - distance;
      final List<String> added =
          count >= 0 && distance >= count && start >= 0
              ? List.copyOf(out.subList(start, start + count))
              : List.of(row);
      length += added.stream().mapToLong(line -> line.length() + 1L).sum();
      if (length > limit + 1L) {
        return null;
      }
      out.addAll(added);
    }
    final String unfolded = new Rows(out, rows.endsLine()).join();
    return unfolded.length() > limit ? null : unfolded;
  }
}
