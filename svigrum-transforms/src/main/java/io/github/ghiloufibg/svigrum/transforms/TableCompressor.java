// Ported from Headroom 0.46.0: headroom/transforms/tabular_ingest.py
// Copyright 2025 Headroom Contributors. Licensed under the Apache License, Version 2.0.
package io.github.ghiloufibg.svigrum.transforms;

import io.github.ghiloufibg.svigrum.compressors.Crushed;
import io.github.ghiloufibg.svigrum.compressors.SmartCrusher;
import io.github.ghiloufibg.svigrum.core.json.Json;
import io.github.ghiloufibg.svigrum.core.json.JsonWriter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Compresses tables like the lists of objects they stand for. */
public final class TableCompressor {
  private final SmartCrusher crusher = new SmartCrusher(true, false);

  public Crushed compress(final String content, final String question, final double bias) {
    final List<List<String>> rows = rows(content);
    if (rows.size() < 2) {
      return new Crushed(content, Map.of());
    }
    final List<String> names = rows.getFirst();
    final List<Json> records = rows.stream().skip(1).<Json>map(row -> record(names, row)).toList();
    final String json = JsonWriter.SPACED.write(new Json.Arr(records));
    final Crushed crushed = crusher.crush(json, question, bias);
    return !crushed.text().equals(json)
            && PythonText.length(crushed.text()) < PythonText.length(content)
        ? crushed
        : new Crushed(content, Map.of());
  }

  private static Json.Obj record(final List<String> names, final List<String> row) {
    final Map<String, Json> members = new LinkedHashMap<>();
    for (int i = 0; i < names.size(); i++) {
      members.put(names.get(i), Json.of(row.get(i)));
    }
    return new Json.Obj(members);
  }

  /** The header and the rows, or nothing unless all of them have the same columns. */
  private static List<List<String>> rows(final String content) {
    final Detection detection = ContentDetector.detect(content);
    final List<List<String>> rows =
        switch (detection.format()) {
          case MARKDOWN -> markdown(content);
          case FIXED_WIDTH -> fixedWidth(content);
          case DELIMITED -> delimited(content, detection.delimiter());
          default -> List.of();
        };
    if (rows.isEmpty()) {
      return rows;
    }
    final int columns = rows.getFirst().size();
    return rows.stream().allMatch(row -> row.size() == columns)
            && new HashSet<>(rows.getFirst()).size() == columns
            && !(detection.format() == Detection.Format.FIXED_WIDTH && columns < 2)
        ? rows
        : List.of();
  }

  private static List<List<String>> markdown(final String content) {
    final List<String> lines =
        PythonText.lines(content).stream().filter(line -> line.indexOf('|') >= 0).toList();
    final List<List<String>> rows = new ArrayList<>();
    for (int i = 0; i < lines.size(); i++) {
      if (i != 1 || !TableDetector.isMarkdownSeparator(lines.get(i))) {
        rows.add(TableDetector.cells(lines.get(i)));
      }
    }
    return rows;
  }

  private static List<List<String>> fixedWidth(final String content) {
    final List<int[]> lines =
        PythonText.lines(content).stream()
            .filter(line -> !PythonText.isBlank(line))
            .map(line -> PythonText.stripEnd(line).codePoints().toArray())
            .toList();
    if (lines.size() < 2
        || lines.stream().anyMatch(line -> Arrays.stream(line).anyMatch(c -> c == '\t'))) {
      return List.of();
    }
    final List<EmbeddedJson.Span> columns = columns(lines);
    final List<List<String>> rows =
        lines.stream()
            .map(
                line ->
                    columns.stream()
                        .map(
                            column -> {
                              final int start = Math.min(column.start(), line.length);
                              final int end = Math.min(column.end(), line.length);
                              return PythonText.strip(new String(line, start, end - start));
                            })
                        .toList())
            .toList();
    return rows.getFirst().stream().anyMatch(name -> name.isEmpty() || name.contains("  "))
        ? List.of()
        : rows;
  }

  /** Columns are separated by two or more characters that are blank in every line. */
  private static List<EmbeddedJson.Span> columns(final List<int[]> lines) {
    final int width = lines.stream().mapToInt(line -> line.length).max().orElse(0);
    final boolean[] filled = new boolean[width + 2];
    for (final int[] line : lines) {
      for (int i = 0; i < line.length; i++) {
        filled[i] |= line[i] != ' ';
      }
    }
    final List<EmbeddedJson.Span> columns = new ArrayList<>();
    int start = -1;
    int blanks = 0;
    for (int i = 0; i < filled.length; i++) {
      if (filled[i]) {
        start = start < 0 ? i : start;
        blanks = 0;
      } else if (++blanks == 2 && start >= 0) {
        columns.add(new EmbeddedJson.Span(start, i - 1));
        start = -1;
      }
    }
    return columns;
  }

  private static List<List<String>> delimited(final String content, final char delimiter) {
    final List<List<String>> rows =
        new ArrayList<>(
            new Csv(content, delimiter)
                .rows().stream()
                    .filter(row -> row.size() > 1 || !PythonText.isBlank(row.getFirst()))
                    .toList());
    while (!rows.isEmpty() && isBlank(rows.getFirst())) {
      rows.removeFirst();
    }
    while (!rows.isEmpty() && isBlank(rows.getLast())) {
      rows.removeLast();
    }
    if (rows.isEmpty()) {
      return rows;
    }
    rows.replaceAll(row -> isBlank(row) ? row.stream().map(cell -> "").toList() : row);
    rows.set(0, rows.getFirst().stream().map(PythonText::strip).toList());
    return rows;
  }

  private static boolean isBlank(final List<String> row) {
    return row.stream().allMatch(PythonText::isBlank);
  }

  /** Reads comma-separated values the way Python's reader does. */
  private static final class Csv {
    private enum State {
      ROW_START,
      CELL_START,
      CELL,
      QUOTED,
      QUOTE_IN_QUOTED
    }

    private final List<List<String>> rows = new ArrayList<>();
    private final StringBuilder cell = new StringBuilder();
    private List<String> row = new ArrayList<>();

    Csv(final String content, final char delimiter) {
      State state = State.ROW_START;
      for (int i = 0; i < content.length(); i++) {
        final char c = content.charAt(i);
        if (state == State.QUOTED) {
          if (c == '"') {
            state = State.QUOTE_IN_QUOTED;
          } else {
            cell.append(c);
          }
        } else if (c == '\r' && !content.startsWith("\n", i + 1) && i + 1 < content.length()) {
          rows.clear();
          return;
        } else if (c == '\n' || c == '\r') {
          if (state != State.ROW_START) {
            endRow();
          }
          state = State.ROW_START;
        } else if (c == delimiter) {
          endCell();
          state = State.CELL_START;
        } else if (c == '"' && state != State.CELL) {
          if (state == State.QUOTE_IN_QUOTED) {
            cell.append(c);
          }
          state = State.QUOTED;
        } else {
          cell.append(c);
          state = State.CELL;
        }
      }
      if (state != State.ROW_START) {
        endRow();
      }
    }

    List<List<String>> rows() {
      return rows;
    }

    private void endCell() {
      row.add(cell.toString());
      cell.setLength(0);
    }

    private void endRow() {
      endCell();
      rows.add(row);
      row = new ArrayList<>();
    }
  }
}
