// Ported from Headroom 0.46.0:
// crates/headroom-core/src/transforms/smart_crusher/compaction/formatter.rs
// Copyright 2025 Headroom Contributors. Licensed under the Apache License, Version 2.0.
package io.github.ghiloufibg.svigrum.compressors;

import io.github.ghiloufibg.svigrum.compressors.Table.Bucket;
import io.github.ghiloufibg.svigrum.compressors.Table.Cell;
import io.github.ghiloufibg.svigrum.compressors.Table.Column;
import io.github.ghiloufibg.svigrum.core.json.Json;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/** Writes a table as CSV under a header that declares its columns. */
final class TableWriter {
  static final String BUCKETS = "__buckets:";
  static final String ORDER = "__order:";
  static final String KEY = "__key:";
  private static final Pattern READS_AS_JSON =
      Pattern.compile(
          "[ \\t\\n\\r]*(?:[\\[{\"0-9-].*|(?:true|false|null|NaN|Infinity)[ \\t\\n\\r]*)",
          Pattern.DOTALL);

  private TableWriter() {}

  static String write(final Table table) {
    final StringBuilder out = new StringBuilder();
    append(out, table);
    return out.toString();
  }

  private static void append(final StringBuilder out, final Table table) {
    switch (table) {
      case final Table.Rows rows -> appendRows(out, rows);
      case Table.Buckets(
              final String discriminator,
              final List<Bucket> buckets,
              final var order) -> {
        out.append(BUCKETS).append(text(discriminator)).append('\n');
        out.append(ORDER).append(runs(order)).append('\n');
        for (final Bucket bucket : buckets) {
          out.append(KEY).append(text(bucket.key())).append('\n');
          appendRows(out, bucket.table());
        }
      }
    }
  }

  private static void appendRows(final StringBuilder out, final Table.Rows table) {
    final List<Column> columns = table.columns();
    final boolean nested = columns.stream().anyMatch(column -> column.type().equals(Table.TABLE));
    out.append('[').append(table.rows().size()).append(nested ? "+" : "").append("]{");
    out.append(
        columns.stream()
            .map(column -> column.name() + ":" + column.type() + (column.nullable() ? "?" : ""))
            .collect(Collectors.joining(",")));
    out.append("}\n");
    for (final List<Cell> row : table.rows()) {
      for (int i = 0; i < row.size(); i++) {
        out.append(i == 0 ? "" : ",")
            .append(cell(row.get(i), columns.get(i).type().equals(Table.JSON)));
      }
      out.append('\n');
    }
  }

  private static String cell(final Cell cell, final boolean jsonColumn) {
    return switch (cell) {
      case Table.Missing() -> "";
      case Table.LeftOut(final String marker) -> marker;
      case Table.Nested(final Table table) -> quote(write(table));
      case Table.Scalar(Json.Str(final String text)) ->
          jsonColumn && READS_AS_JSON.matcher(text).matches()
              ? quote(StrictJson.write(Json.of(text)))
              : text(text);
      case Table.Scalar(final Json value) ->
          value instanceof Json.Obj || value instanceof Json.Arr
              ? quote(StrictJson.write(value))
              : StrictJson.write(value);
    };
  }

  private static String text(final String text) {
    final boolean plain =
        !text.isEmpty()
            && !text.equals("null")
            && text.chars().noneMatch(c -> c == ',' || c == '"' || c == '\n' || c == '\r');
    return plain ? text : quote(text);
  }

  private static String quote(final String text) {
    return '"' + text.replace("\"", "\"\"") + '"';
  }

  private static String runs(final List<Integer> order) {
    final StringBuilder out = new StringBuilder();
    int start = 0;
    while (start < order.size()) {
      int end = start + 1;
      while (end < order.size() && order.get(end).equals(order.get(start))) {
        end++;
      }
      out.append(start == 0 ? "" : ",").append(order.get(start));
      if (end - start > 1) {
        out.append('*').append(end - start);
      }
      start = end;
    }
    return out.toString();
  }
}
