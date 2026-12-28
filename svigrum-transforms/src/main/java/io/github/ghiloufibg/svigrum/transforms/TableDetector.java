// Ported from Headroom 0.46.0: headroom/transforms/content_detector.py
// Copyright 2025 Headroom Contributors. Licensed under the Apache License, Version 2.0.
package io.github.ghiloufibg.svigrum.transforms;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Predicate;
import java.util.regex.Pattern;

/** Recognises tables: Markdown, separated by a character, or aligned in columns. */
final class TableDetector {
  private static final int LINES = 50;
  private static final int DELIMITED_LINES = 20;
  private static final int MAX_COLUMN = 400;
  private static final Pattern SEPARATOR_CELL = PythonText.regex("^:?-{2,}:?$");
  private static final Pattern LIST_ROW = PythonText.regex("^\\s*(?:[-*+•]|\\d{1,3}[.)])\\s");
  private static final Pattern PROSE_END = PythonText.regex("[A-Za-z][.!?][\"')\\]]?$");
  private static final String CODE_ENDS = "{};(),:\\";
  private static final List<String> CODE_STARTS = List.of("#", "//", "/*", "--");

  private TableDetector() {}

  static Optional<Detection> detect(final String content) {
    final List<String> lines = filledLines(content);
    if (lines.size() < 3) {
      return Optional.empty();
    }
    if (hasMarkdownHeader(lines)) {
      return isWholeMarkdownTable(content)
          ? Optional.of(Detection.of(ContentType.TABULAR, 0.95, Detection.Format.MARKDOWN))
          : delimited(lines).filter(found -> found.delimiter() != '|');
    }
    return delimited(lines);
  }

  private static List<String> filledLines(final String content) {
    return PythonText.lines(content).stream()
        .filter(line -> !PythonText.isBlank(line))
        .limit(LINES)
        .toList();
  }

  static List<String> cells(final String row) {
    return PythonText.split(PythonText.strip(PythonText.strip(row), "|"), '|').stream()
        .map(PythonText::strip)
        .toList();
  }

  static boolean isMarkdownSeparator(final String row) {
    final List<String> cells = cells(row).stream().filter(cell -> !cell.isEmpty()).toList();
    return cells.size() > 1
        && cells.stream().allMatch(cell -> SEPARATOR_CELL.matcher(cell).lookingAt());
  }

  private static boolean hasMarkdownHeader(final List<String> lines) {
    for (int i = 0; i + 1 < lines.size(); i++) {
      if (lines.get(i).indexOf('|') >= 0
          && isMarkdownSeparator(lines.get(i + 1))
          && cells(lines.get(i)).size() > 1) {
        return true;
      }
    }
    return false;
  }

  private static boolean isWholeMarkdownTable(final String content) {
    final List<String> rows = PythonText.lines(PythonText.strip(content));
    if (content.contains("\\|") || rows.size() < 3 || !isMarkdownSeparator(rows.get(1))) {
      return false;
    }
    final int columns = cells(rows.getFirst()).size();
    final boolean leadingPipe = startsWithPipe(rows.getFirst());
    return columns > 1
        && rows.stream()
            .skip(2)
            .allMatch(
                row ->
                    cells(row).size() == columns
                        && startsWithPipe(row) == leadingPipe
                        && !isMarkdownSeparator(row)
                        && !LIST_ROW.matcher(row).lookingAt());
  }

  private static boolean startsWithPipe(final String row) {
    return PythonText.stripStart(row).startsWith("|");
  }

  private static Optional<Detection> delimited(final List<String> lines) {
    final List<String> sample = lines.subList(0, Math.min(lines.size(), DELIMITED_LINES));
    Detection best = null;
    for (final char delimiter : new char[] {',', '\t', ';', '|'}) {
      final double consistency = delimited(sample, delimiter);
      if (consistency < (delimiter == '\t' ? 0.7 : 0.85)) {
        continue;
      }
      final int columns = commonCount(sample, delimiter).getKey() + 1;
      final double confidence =
          Math.min(0.95, 0.5 + consistency * 0.3 + Math.min(columns, 5) * 0.03);
      if (best == null || confidence > best.confidence()) {
        best =
            new Detection(ContentType.TABULAR, confidence, Detection.Format.DELIMITED, delimiter);
      }
    }
    return Optional.ofNullable(best);
  }

  /** The share of rows with the usual number of columns, or 0 when this is not a table. */
  private static double delimited(final List<String> sample, final char delimiter) {
    if (sample.getFirst().indexOf(delimiter) < 0) {
      return 0;
    }
    final Map.Entry<Integer, Integer> common = commonCount(sample, delimiter);
    return common.getKey() == 0 || looksLikeProse(sample, delimiter)
        ? 0
        : (double) common.getValue() / sample.size();
  }

  private static Map.Entry<Integer, Integer> commonCount(
      final List<String> sample, final char delimiter) {
    final Map<Integer, Integer> frequencies = new LinkedHashMap<>();
    sample.forEach(row -> frequencies.merge(PythonText.count(row, delimiter), 1, Integer::sum));
    Map.Entry<Integer, Integer> common = null;
    for (final Map.Entry<Integer, Integer> entry : frequencies.entrySet()) {
      if (common == null || entry.getValue() > common.getValue()) {
        common = entry;
      }
    }
    return common;
  }

  private static boolean looksLikeProse(final List<String> sample, final char delimiter) {
    if (sentenceEnds(sample) >= sample.size() * 0.5) {
      return true;
    }
    final List<String> cells =
        sample.stream().flatMap(row -> PythonText.split(row, delimiter).stream()).toList();
    final int words = cells.stream().mapToInt(cell -> PythonText.words(cell).size()).sum();
    return (double) words / cells.size() > 3;
  }

  static long sentenceEnds(final List<String> lines) {
    return lines.stream()
        .map(PythonText::stripEnd)
        .filter(line -> line.endsWith(".") || line.endsWith("!") || line.endsWith("?"))
        .count();
  }

  static Optional<Detection> fixedWidth(final String content) {
    final List<String> lines = filledLines(content).stream().map(PythonText::stripEnd).toList();
    final int size = lines.size();
    if (size < 4
        || lines.stream().anyMatch(line -> line.indexOf('\t') >= 0)
        || share(lines, line -> LIST_ROW.matcher(line).lookingAt()) >= 0.5
        || share(lines, line -> PROSE_END.matcher(line).find()) >= 0.3
        || share(lines, TableDetector::looksLikeCode) >= 0.3) {
      return Optional.empty();
    }
    int gaps = gaps(lines);
    if (gaps < 2 && size > 4) {
      gaps = gaps(lines.subList(1, size));
    }
    return gaps < 2
        ? Optional.empty()
        : Optional.of(Detection.of(ContentType.TABULAR, 0.7, Detection.Format.FIXED_WIDTH));
  }

  private static double share(final List<String> lines, final Predicate<String> condition) {
    return (double) lines.stream().filter(condition).count() / lines.size();
  }

  private static boolean looksLikeCode(final String line) {
    final String start = PythonText.stripStart(line);
    return CODE_ENDS.indexOf(line.charAt(line.length() - 1)) >= 0
        || CODE_STARTS.stream().anyMatch(start::startsWith);
  }

  /** How many blank columns nine of ten lines share. */
  private static int gaps(final List<String> lines) {
    final int needed = (9 * lines.size() + 9) / 10;
    final int[] blanks = new int[MAX_COLUMN];
    for (final String line : lines) {
      final int[] characters = line.codePoints().limit(MAX_COLUMN).toArray();
      int column = 0;
      while (column < characters.length && characters[column] == ' ') {
        column++;
      }
      for (; column < characters.length; column++) {
        if (characters[column] == ' ') {
          blanks[column]++;
        }
      }
    }
    int gaps = 0;
    boolean inGap = false;
    for (final int count : blanks) {
      final boolean gap = count >= needed;
      gaps += gap && !inGap ? 1 : 0;
      inGap = gap;
    }
    return gaps;
  }
}
