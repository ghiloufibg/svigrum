// Ported from Headroom 0.46.0:
// crates/headroom-core/src/transforms/smart_crusher/compaction/verify.rs
// Copyright 2025 Headroom Contributors. Licensed under the Apache License, Version 2.0.
package io.github.ghiloufibg.svigrum.compressors;

import io.github.ghiloufibg.svigrum.core.json.Json;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/** Reads a written table back, to prove that nothing was lost. */
final class TableReader {
  private static final int MAX_BYTES = 64 << 20;
  private static final int MAX_PATH = 64;
  private static final int MAX_EXPANSION = 64;
  private static final int MAX_NUMBER_LENGTH = 640;
  private static final List<String> REMOVAL_MARKERS =
      List.of("__dropped:", "_ccr_dropped", "Retrieve more: hash=");
  private static final Pattern COUNT = Pattern.compile("0|[1-9]\\d{0,17}");
  private static final Pattern NUMBER =
      Pattern.compile("-?(?:0|[1-9]\\d*+)(?:\\.\\d++)?(?:[eE][+-]?\\d++)?");
  private static final Pattern LEFT_OUT = Pattern.compile("<<ccr:([0-9a-fA-F]+),[^,]*,[^,]*>>");

  private final Map<String, String> originals;
  private final int budget;
  private final long maxCharacters;
  private final String text;
  private int position;
  private long characters;

  private TableReader(final String text, final Map<String, String> originals) {
    this.text = text;
    this.originals = originals;
    this.budget = Text.byteLength(text);
    this.maxCharacters = (long) MAX_EXPANSION * text.codePointCount(0, text.length());
  }

  private TableReader(final String text, final TableReader outer) {
    this.text = text;
    this.originals = outer.originals;
    this.budget = outer.budget;
    this.maxCharacters = outer.maxCharacters;
    this.characters = outer.characters;
  }

  /** Whether the text gives back exactly these items, using the originals of left-out strings. */
  static boolean restores(
      final String text, final List<Json.Obj> items, final Map<String, String> originals) {
    if (Text.byteLength(text) > MAX_BYTES || REMOVAL_MARKERS.stream().anyMatch(text::contains)) {
      return false;
    }
    try {
      return isSame(
          new Json.Arr(new TableReader(text, originals).readAll(0)),
          new Json.Arr(List.copyOf(items)));
    } catch (final UnreadableException e) {
      return false;
    }
  }

  /** Equality that also compares the order of members. */
  private static boolean isSame(final Json left, final Json right) {
    if (left instanceof Json.Obj(final var ours) && right instanceof Json.Obj(final var theirs)) {
      if (!List.copyOf(ours.keySet()).equals(List.copyOf(theirs.keySet()))) {
        return false;
      }
      return ours.keySet().stream().allMatch(name -> isSame(ours.get(name), theirs.get(name)));
    }
    if (left instanceof Json.Arr(final var ours) && right instanceof Json.Arr(final var theirs)) {
      if (ours.size() != theirs.size()) {
        return false;
      }
      for (int i = 0; i < ours.size(); i++) {
        if (!isSame(ours.get(i), theirs.get(i))) {
          return false;
        }
      }
      return true;
    }
    return left.equals(right);
  }

  private List<Json> readAll(final int nesting) {
    final List<Json> items =
        text.startsWith(TableWriter.BUCKETS) ? readBuckets(nesting) : readRows(nesting);
    require(position == text.length());
    return items;
  }

  private List<Json> readBuckets(final int nesting) {
    expect(TableWriter.BUCKETS);
    readCell();
    expect("\n" + TableWriter.ORDER);
    final List<Integer> order = readOrder(readLine());
    final int buckets = order.stream().mapToInt(Integer::intValue).max().orElseThrow() + 1;
    require(buckets <= order.size());
    final List<Iterator<Json>> tables = new ArrayList<>();
    for (int i = 0; i < buckets; i++) {
      final int bucket = i;
      expect(TableWriter.KEY);
      readCell();
      expect("\n");
      final List<Json> rows = readRows(nesting);
      final long expected = order.stream().filter(index -> index == bucket).count();
      require(expected > 0 && rows.size() == expected);
      tables.add(rows.iterator());
    }
    return order.stream().map(index -> tables.get(index).next()).toList();
  }

  private List<Integer> readOrder(final String line) {
    final List<Integer> order = new ArrayList<>();
    for (final String run : line.split(",", -1)) {
      final int star = run.indexOf('*');
      final int index = count(star < 0 ? run : run.substring(0, star));
      final int times = star < 0 ? 1 : count(run.substring(star + 1));
      require(times > 0 && order.size() + (long) times <= budget);
      for (int i = 0; i < times; i++) {
        order.add(index);
      }
    }
    return order;
  }

  private record Column(List<String> path, String type, int length) {
    static Column of(final String declaration) {
      final int colon = declaration.lastIndexOf(':');
      require(colon >= 0);
      final String type = declaration.substring(colon + 1);
      final List<String> path = List.of(declaration.substring(0, colon).split("\\.", -1));
      require(path.size() <= MAX_PATH);
      return new Column(
          path,
          type.endsWith("?") ? type.substring(0, type.length() - 1) : type,
          path.stream().mapToInt(TableReader::length).sum());
    }
  }

  private List<Json> readRows(final int nesting) {
    final String header = readLine();
    final int bracket = header.indexOf("]{");
    require(
        header.startsWith("[") && bracket > 0 && header.endsWith("}") && header.indexOf('\r') < 0);
    final boolean nested = header.charAt(bracket - 1) == '+';
    final int size = count(header.substring(1, nested ? bracket - 1 : bracket));
    require(size <= budget);
    final String declarations = header.substring(bracket + 2, header.length() - 1);
    final List<Column> columns = new ArrayList<>();
    if (!declarations.isEmpty()) {
      for (final String declaration : declarations.split(",", -1)) {
        columns.add(Column.of(declaration));
      }
    }
    require(new HashSet<>(columns.stream().map(Column::path).toList()).size() == columns.size());
    require(nested == columns.stream().anyMatch(column -> column.type().equals(Table.TABLE)));
    final List<Json> rows = new ArrayList<>();
    for (int i = 0; i < size; i++) {
      rows.add(readRow(columns, nesting));
    }
    return rows;
  }

  private Json readRow(final List<Column> columns, final int nesting) {
    final Map<String, Object> members = new LinkedHashMap<>();
    if (columns.isEmpty()) {
      expect("\n");
    }
    for (int i = 0; i < columns.size(); i++) {
      final Cell cell = readCell();
      if (cell.quoted() || !cell.text().isEmpty()) {
        assign(members, columns.get(i).path(), value(cell, columns.get(i), nesting));
      }
      expect(i + 1 == columns.size() ? "\n" : ",");
    }
    return toObject(members);
  }

  @SuppressWarnings("unchecked")
  private static void assign(
      final Map<String, Object> members, final List<String> path, final Json value) {
    Map<String, Object> current = members;
    for (final String name : path.subList(0, path.size() - 1)) {
      final Object next = current.computeIfAbsent(name, key -> new LinkedHashMap<String, Object>());
      require(next instanceof Map);
      current = (Map<String, Object>) next;
    }
    require(current.putIfAbsent(path.getLast(), value) == null);
  }

  @SuppressWarnings("unchecked")
  private static Json.Obj toObject(final Map<String, Object> members) {
    final Map<String, Json> object = new LinkedHashMap<>();
    members.forEach(
        (name, value) ->
            object.put(
                name,
                value instanceof final Json json ? json : toObject((Map<String, Object>) value)));
    return new Json.Obj(object);
  }

  private Json value(final Cell cell, final Column column, final int nesting) {
    final String content = cell.text();
    characters += column.length() + length(content);
    require(characters <= maxCharacters);
    if (!cell.quoted() && content.equals("null")) {
      return Json.NULL;
    }
    if (!cell.quoted() && content.startsWith(CellContent.MARKER)) {
      final var marker = LEFT_OUT.matcher(content);
      require(
          marker.matches() && (column.type().equals("string") || column.type().equals(Table.JSON)));
      final String original = originals.get(marker.group(1));
      require(original != null);
      return Json.of(original);
    }
    return switch (column.type()) {
      case "string" -> Json.of(content);
      case Table.JSON -> jsonOrText(content);
      case Table.TABLE -> {
        require(cell.quoted() && nesting < TableBuilder.MAX_NESTING);
        final TableReader inner = new TableReader(content, this);
        final Json rows = new Json.Arr(inner.readAll(nesting + 1));
        characters = inner.characters;
        yield rows;
      }
      case "bool" -> {
        require(!cell.quoted() && (content.equals("true") || content.equals("false")));
        yield Json.of(content.equals("true"));
      }
      case "int", "float" -> {
        require(
            !cell.quoted()
                && content.length() <= MAX_NUMBER_LENGTH
                && NUMBER.matcher(content).matches());
        yield new Json.Num(content);
      }
      default -> throw new UnreadableException();
    };
  }

  private static Json jsonOrText(final String content) {
    final Json value = StrictJson.parse(content).orElse(null);
    if (value == null) {
      return Json.of(content);
    }
    require(numbersFit(value));
    require(!(value instanceof final Json.Obj object && object.get("_compaction") != null));
    return value;
  }

  private static boolean numbersFit(final Json value) {
    return switch (value) {
      case Json.Num(final String source) -> source.length() <= MAX_NUMBER_LENGTH;
      case Json.Arr(final List<Json> items) -> items.stream().allMatch(TableReader::numbersFit);
      case final Json.Obj object ->
          object.members().values().stream().allMatch(TableReader::numbersFit);
      default -> true;
    };
  }

  private record Cell(boolean quoted, String text) {}

  private Cell readCell() {
    if (text.startsWith("\"", position)) {
      final StringBuilder content = new StringBuilder();
      int start = position + 1;
      while (true) {
        final int quote = text.indexOf('"', start);
        require(quote >= 0);
        content.append(text, start, quote);
        start = quote + 1;
        if (!text.startsWith("\"", start)) {
          position = start;
          return new Cell(true, content.toString());
        }
        content.append('"');
        start++;
      }
    }
    final int start = position;
    if (text.startsWith(CellContent.MARKER, position)) {
      position = text.indexOf(">>", position) + 2;
      require(position >= 2 && text.substring(start, position).indexOf('\n') < 0);
    } else {
      while (position < text.length()
          && text.charAt(position) != ','
          && text.charAt(position) != '\n') {
        position++;
      }
    }
    final String content = text.substring(start, position);
    require(content.indexOf('"') < 0 && content.indexOf('\r') < 0);
    return new Cell(false, content);
  }

  private String readLine() {
    final int end = text.indexOf('\n', position);
    require(end >= 0);
    final String line = text.substring(position, end);
    position = end + 1;
    return line;
  }

  private void expect(final String expected) {
    require(text.startsWith(expected, position));
    position += expected.length();
  }

  private static int count(final String digits) {
    require(COUNT.matcher(digits).matches());
    final long value = Long.parseLong(digits);
    require(value < Integer.MAX_VALUE);
    return (int) value;
  }

  private static int length(final String text) {
    return text.codePointCount(0, text.length());
  }

  private static void require(final boolean condition) {
    if (!condition) {
      throw new UnreadableException();
    }
  }

  private static final class UnreadableException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    UnreadableException() {
      super(null, null, false, false);
    }
  }
}
