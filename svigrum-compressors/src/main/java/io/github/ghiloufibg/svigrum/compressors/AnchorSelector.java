// Ported from Headroom 0.46.0: crates/headroom-core/src/transforms/anchor_selector.rs
// Copyright 2025 Headroom Contributors. Licensed under the Apache License, Version 2.0.
package io.github.ghiloufibg.svigrum.compressors;

import io.github.ghiloufibg.svigrum.core.json.Json;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.SortedSet;
import java.util.TreeSet;

/**
 * Picks three different items spread over a list. The reference computes the number of items per
 * region from weights; for lists of at most 15 kept items, these are the only results.
 */
final class AnchorSelector {
  private static final List<String> RECENT =
      List.of("latest", "recent", "last", "newest", "current", "now");
  private static final List<String> HISTORICAL =
      List.of("first", "oldest", "earliest", "original", "initial", "beginning");
  private static final int CANDIDATES = 3;
  private static final double COMMON = 0.8;
  private static final double RARE = 0.2;

  private final List<Json.Obj> items;
  private final Set<String> seen = new HashSet<>();

  private AnchorSelector(final List<Json.Obj> items) {
    this.items = items;
  }

  static SortedSet<Integer> select(
      final List<Json.Obj> items, final boolean logs, final String query) {
    final String asked = query.toLowerCase(Locale.ROOT);
    final boolean historical =
        HISTORICAL.stream().anyMatch(asked::contains) && RECENT.stream().noneMatch(asked::contains);
    return new AnchorSelector(items).select(logs && !historical);
  }

  private SortedSet<Integer> select(final boolean endMatters) {
    final int size = items.size();
    final int atEnd = endMatters ? 2 : 1;
    final Set<Integer> front = spread(0, Math.min(2, size / 3), 1);
    final Set<Integer> back = spread(Math.max(size - 2 * atEnd, 2 * size / 3), size, atEnd);
    final SortedSet<Integer> anchors = new TreeSet<>(front);
    anchors.addAll(back);
    if (!endMatters) {
      addMostInformative(front.size(), size - back.size(), anchors);
    }
    return anchors;
  }

  private Set<Integer> spread(final int start, final int end, final int count) {
    final Set<Integer> selected = new HashSet<>();
    final int size = end - start;
    if (count >= size) {
      for (int i = start; i < end; i++) {
        if (isNew(i)) {
          selected.add(i);
        }
      }
      return selected;
    }
    final double step = (double) size / (count + 1);
    for (int i = 1; i <= count; i++) {
      final int index = Math.min(start + (int) (i * step), end - 1);
      for (final int offset : new int[] {0, 1, -1, 2, -2}) {
        final int candidate = index + offset;
        if (candidate >= start && candidate < end && isNew(candidate)) {
          selected.add(candidate);
          break;
        }
      }
    }
    return selected;
  }

  private boolean isNew(final int index) {
    return seen.add(StrictJson.canonical(items.get(index)));
  }

  private void addMostInformative(
      final int start, final int end, final SortedSet<Integer> anchors) {
    if (end <= start) {
      return;
    }
    final int size = end - start;
    final int count = Math.min(CANDIDATES, size);
    final double step = (double) size / (count + 1);
    final List<Integer> candidates = new ArrayList<>();
    for (int i = 1; i <= count; i++) {
      final int index = Math.min(start + (int) (i * step), end - 1);
      if (!seen.contains(StrictJson.canonical(items.get(index)))) {
        candidates.add(index);
      }
    }
    final Region region = new Region(items.subList(start, end));
    record Scored(int index, double score) {}
    candidates.stream()
        .map(index -> new Scored(index, region.score(items.get(index))))
        .sorted(Comparator.comparingDouble(Scored::score).reversed())
        .limit(1)
        .forEach(best -> anchors.add(best.index()));
  }

  /** Scores how much an item differs from the others around it. */
  private static final class Region {
    private final int size;
    private final Map<String, Map<String, Integer>> values = new HashMap<>();
    private final Set<String> common = new HashSet<>();
    private final Set<String> rare = new HashSet<>();
    private final int shortest;
    private final int longest;

    Region(final List<Json.Obj> items) {
      size = items.size();
      int min = Integer.MAX_VALUE;
      int max = 0;
      for (final Json.Obj item : items) {
        final int length = length(item);
        min = Math.min(min, length);
        max = Math.max(max, length);
        item.members()
            .forEach(
                (name, value) ->
                    values
                        .computeIfAbsent(name, key -> new HashMap<>())
                        .merge(text(value), 1, Integer::sum));
      }
      shortest = min;
      longest = max;
      values.forEach(
          (name, counts) -> {
            final int count = counts.values().stream().mapToInt(Integer::intValue).sum();
            if (count >= size * COMMON) {
              common.add(name);
            }
            if (count < size * RARE) {
              rare.add(name);
            }
          });
    }

    double score(final Json.Obj item) {
      final double score =
          size < 2
              ? 0.5
              : rareness(item) * 0.4 + relativeLength(item) * 0.3 + structure(item) * 0.3;
      return Math.clamp(score, 0.0, 1.0);
    }

    private double rareness(final Json.Obj item) {
      if (item.members().isEmpty()) {
        return 0.5;
      }
      double sum = 0;
      for (final Map.Entry<String, Json> member : item.members().entrySet()) {
        final int count = values.get(member.getKey()).get(text(member.getValue()));
        sum += 1.0 - (double) count / size;
      }
      return sum / item.members().size();
    }

    private double relativeLength(final Json.Obj item) {
      return longest == shortest
          ? 0.5
          : ((double) length(item) - shortest) / ((double) longest - shortest);
    }

    private double structure(final Json.Obj item) {
      final Set<String> names = item.members().keySet();
      double score = 0;
      if (!rare.isEmpty()) {
        score += 0.5 * ((double) names.stream().filter(rare::contains).count() / rare.size());
      }
      if (!common.isEmpty()) {
        final long missing = common.stream().filter(name -> !names.contains(name)).count();
        score += 0.5 * ((double) missing / common.size());
      }
      return score;
    }

    private static int length(final Json.Obj item) {
      return Text.byteLength(StrictJson.write(item));
    }

    private static String text(final Json value) {
      return value instanceof Json.Str(final String text) ? text : StrictJson.canonical(value);
    }
  }
}
