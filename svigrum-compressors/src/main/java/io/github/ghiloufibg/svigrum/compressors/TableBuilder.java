// Ported from Headroom 0.46.0:
// crates/headroom-core/src/transforms/smart_crusher/compaction/compactor.rs
// Copyright 2025 Headroom Contributors. Licensed under the Apache License, Version 2.0.
package io.github.ghiloufibg.svigrum.compressors;

import io.github.ghiloufibg.svigrum.compressors.Table.Bucket;
import io.github.ghiloufibg.svigrum.compressors.Table.Buckets;
import io.github.ghiloufibg.svigrum.compressors.Table.Cell;
import io.github.ghiloufibg.svigrum.compressors.Table.Column;
import io.github.ghiloufibg.svigrum.compressors.Table.LeftOut;
import io.github.ghiloufibg.svigrum.compressors.Table.Missing;
import io.github.ghiloufibg.svigrum.compressors.Table.Nested;
import io.github.ghiloufibg.svigrum.compressors.Table.Rows;
import io.github.ghiloufibg.svigrum.compressors.Table.Scalar;
import io.github.ghiloufibg.svigrum.core.json.Json;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.PriorityQueue;
import java.util.Set;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

/** Turns an array of objects into a table. */
final class TableBuilder {
  static final int MAX_NESTING = 3;
  private static final int SMALLEST = 2;
  private static final double COMMON = 0.8;
  private static final double SIMILAR = 0.6;
  private static final int MAX_INNER_COLUMNS = 6;
  private static final int MIN_BUCKETS = 2;
  private static final int MAX_BUCKETS = 8;
  private static final double MAX_BUCKET_RATIO = 0.7;
  private static final BigInteger SMALLEST_INTEGER = BigInteger.valueOf(Long.MIN_VALUE);
  private static final BigInteger LARGEST_INTEGER = BigInteger.ONE.shiftLeft(Long.SIZE);

  private final boolean leaveOut;
  private final Map<String, String> originals;

  /**
   * @param leaveOut whether long strings are replaced by a marker
   * @param originals receives the strings that were replaced
   */
  TableBuilder(final boolean leaveOut, final Map<String, String> originals) {
    this.leaveOut = leaveOut;
    this.originals = originals;
  }

  Table build(final List<Json.Obj> items) {
    return build(items, 0);
  }

  private Table build(final List<Json.Obj> items, final int nesting) {
    final SortedMap<String, Integer> counts = memberCounts(items);
    final int needed = (int) Math.ceil(items.size() * COMMON);
    final long common = counts.values().stream().filter(count -> count >= needed).count();
    if (!counts.isEmpty() && (double) common / counts.size() < SIMILAR) {
      final Optional<String> discriminator = discriminator(items, counts);
      if (discriminator.isPresent()) {
        return buckets(items, discriminator.get(), nesting);
      }
    }
    return rows(items, counts, nesting);
  }

  private static SortedMap<String, Integer> memberCounts(final List<Json.Obj> items) {
    final SortedMap<String, Integer> counts = new TreeMap<>(Text.BY_CODE_POINT);
    items.forEach(
        item -> item.members().keySet().forEach(name -> counts.merge(name, 1, Integer::sum)));
    return counts;
  }

  private Rows rows(
      final List<Json.Obj> items, final SortedMap<String, Integer> counts, final int nesting) {
    final List<String> names = mergedOrder(items).orElseGet(() -> byFrequency(counts));
    final List<List<Cell>> columns = new ArrayList<>();
    final List<Column> headers = new ArrayList<>();
    for (final String name : names) {
      final List<Cell> cells =
          items.stream().map(item -> cell(item.get(name), nesting)).collect(Collectors.toList());
      final boolean nested = cells.stream().anyMatch(Nested.class::isInstance);
      final boolean onlyNested =
          nested && cells.stream().allMatch(c -> c instanceof Nested || isNull(c) || isMissing(c));
      if (nested && !onlyNested) {
        for (int i = 0; i < cells.size(); i++) {
          if (cells.get(i) instanceof Nested) {
            cells.set(i, new Scalar(items.get(i).get(name)));
          }
        }
      }
      final List<Json> values =
          items.stream().map(item -> item.get(name)).filter(Objects::nonNull).toList();
      columns.add(cells);
      headers.add(
          new Column(
              name,
              onlyNested ? Table.TABLE : commonType(values),
              values.size() < items.size() || values.contains(Json.NULL)));
    }
    return flatten(headers, columns, items.size());
  }

  private Cell cell(final Json value, final int nesting) {
    return switch (value) {
      case null -> Table.MISSING;
      case Json.Str(final String text) -> {
        final CellContent content = leaveOut ? CellContent.of(text) : CellContent.PLAIN;
        if (content == CellContent.PLAIN) {
          yield new Scalar(value);
        }
        final String key = StrictJson.retrievalKey(text);
        originals.put(key, text);
        yield new LeftOut(content.marker(key, text));
      }
      case Json.Arr(final List<Json> items) -> {
        final List<Json.Obj> objects = objects(items);
        yield nesting < MAX_NESTING
                && items.size() >= SMALLEST
                && objects.size() == items.size()
                && mergedOrder(objects).isPresent()
            ? new Nested(build(objects, nesting + 1))
            : new Scalar(value);
      }
      default -> new Scalar(value);
    };
  }

  static List<Json.Obj> objects(final List<Json> items) {
    return items.stream().filter(Json.Obj.class::isInstance).map(Json.Obj.class::cast).toList();
  }

  private static boolean isNull(final Cell cell) {
    return cell instanceof Scalar(final Json value) && value.equals(Json.NULL);
  }

  private static boolean isMissing(final Cell cell) {
    return cell instanceof Missing;
  }

  private static List<String> byFrequency(final SortedMap<String, Integer> counts) {
    return counts.entrySet().stream()
        .sorted(Map.Entry.comparingByValue(Comparator.reverseOrder()))
        .map(Map.Entry::getKey)
        .toList();
  }

  /** One order of the names that every object follows, or nothing when two objects disagree. */
  private static Optional<List<String>> mergedOrder(final List<Json.Obj> items) {
    final Map<String, Integer> index = new LinkedHashMap<>();
    final List<Set<Integer>> followers = new ArrayList<>();
    for (final Json.Obj item : items) {
      int previous = -1;
      for (final String name : item.members().keySet()) {
        final int current = index.computeIfAbsent(name, key -> index.size());
        if (current == followers.size()) {
          followers.add(new HashSet<>());
        }
        if (previous >= 0) {
          followers.get(previous).add(current);
        }
        previous = current;
      }
    }
    final int[] waitingFor = new int[index.size()];
    followers.forEach(next -> next.forEach(follower -> waitingFor[follower]++));
    final PriorityQueue<Integer> ready = new PriorityQueue<>();
    IntStream.range(0, waitingFor.length).filter(i -> waitingFor[i] == 0).forEach(ready::add);
    final List<String> names = List.copyOf(index.keySet());
    final List<String> order = new ArrayList<>();
    while (!ready.isEmpty()) {
      final int current = ready.remove();
      order.add(names.get(current));
      for (final int follower : followers.get(current)) {
        if (--waitingFor[follower] == 0) {
          ready.add(follower);
        }
      }
    }
    return order.size() == names.size() ? Optional.of(order) : Optional.empty();
  }

  /** Replaces a column of small objects with the same members by one column per member. */
  private static Rows flatten(
      final List<Column> headers, final List<List<Cell>> columns, final int size) {
    final List<Column> flatHeaders = new ArrayList<>();
    final List<List<Cell>> flat = new ArrayList<>();
    for (int i = 0; i < columns.size(); i++) {
      final Column header = headers.get(i);
      final List<String> inner =
          header.name().contains(".") ? List.of() : sharedMembers(columns.get(i));
      if (inner.isEmpty() || inner.size() > MAX_INNER_COLUMNS) {
        flatHeaders.add(header);
        flat.add(columns.get(i));
        continue;
      }
      for (final String name : inner) {
        final List<Cell> cells = columns.get(i).stream().map(cell -> member(cell, name)).toList();
        final List<Json> values =
            cells.stream()
                .filter(Scalar.class::isInstance)
                .map(cell -> ((Scalar) cell).value())
                .toList();
        flat.add(cells);
        flatHeaders.add(
            new Column(
                header.name() + "." + name,
                commonType(values),
                values.size() < size || values.contains(Json.NULL)));
      }
    }
    return new Rows(
        flatHeaders,
        IntStream.range(0, size)
            .mapToObj(row -> flat.stream().map(column -> column.get(row)).toList())
            .toList());
  }

  private static Cell member(final Cell cell, final String name) {
    return cell instanceof Scalar(Json.Obj object) ? new Scalar(object.get(name)) : cell;
  }

  private static List<String> sharedMembers(final List<Cell> cells) {
    List<String> shared = null;
    for (final Cell cell : cells) {
      if (cell instanceof Scalar(Json.Obj object)) {
        final List<String> names = List.copyOf(object.members().keySet());
        if (shared != null && !shared.equals(names)) {
          return List.of();
        }
        shared = names;
      } else if (!isMissing(cell)) {
        return List.of();
      }
    }
    return shared == null ? List.of() : shared;
  }

  private static String commonType(final Collection<Json> values) {
    final Set<String> types =
        values.stream()
            .filter(value -> !value.equals(Json.NULL))
            .map(TableBuilder::type)
            .collect(Collectors.toSet());
    return switch (types.size()) {
      case 0 -> "string";
      case 1 -> types.iterator().next();
      default -> Table.JSON;
    };
  }

  private static String type(final Json value) {
    return switch (value) {
      case Json.Null() -> "null";
      case Json.Bool _ -> "bool";
      case Json.Str _ -> "string";
      case final Json.Num number -> fitsInteger(number) ? "int" : "float";
      case Json.Arr _, Json.Obj _ -> Table.JSON;
    };
  }

  private static boolean fitsInteger(final Json.Num number) {
    if (!number.isInteger()) {
      return false;
    }
    final BigInteger value = new BigInteger(number.source());
    return value.compareTo(SMALLEST_INTEGER) >= 0 && value.compareTo(LARGEST_INTEGER) < 0;
  }

  /** The member whose text tells the kinds of objects apart. */
  private static Optional<String> discriminator(
      final List<Json.Obj> items, final SortedMap<String, Integer> counts) {
    String best = null;
    int most = 0;
    for (final Map.Entry<String, Integer> member : counts.entrySet()) {
      final String name = member.getKey();
      if (member.getValue() < items.size()
          || !items.stream().allMatch(item -> item.get(name) instanceof Json.Str)) {
        continue;
      }
      final int distinct = (int) items.stream().map(item -> item.text(name)).distinct().count();
      if (distinct >= MIN_BUCKETS
          && distinct <= MAX_BUCKETS
          && (double) distinct / items.size() <= MAX_BUCKET_RATIO
          && distinct > most) {
        best = name;
        most = distinct;
      }
    }
    return Optional.ofNullable(best);
  }

  private Buckets buckets(
      final List<Json.Obj> items, final String discriminator, final int nesting) {
    final SortedMap<String, List<Json.Obj>> groups = new TreeMap<>(Text.BY_CODE_POINT);
    items.forEach(
        item ->
            groups.computeIfAbsent(item.text(discriminator), key -> new ArrayList<>()).add(item));
    final List<String> keys = List.copyOf(groups.keySet());
    return new Buckets(
        discriminator,
        groups.entrySet().stream()
            .map(
                group ->
                    new Bucket(
                        group.getKey(),
                        rows(group.getValue(), memberCounts(group.getValue()), nesting)))
            .toList(),
        items.stream()
            .map(
                item ->
                    Collections.binarySearch(keys, item.text(discriminator), Text.BY_CODE_POINT))
            .toList());
  }
}
