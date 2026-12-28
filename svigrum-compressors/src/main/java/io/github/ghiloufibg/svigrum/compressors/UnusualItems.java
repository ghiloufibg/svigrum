// Ported from Headroom 0.46.0:
// crates/headroom-core/src/transforms/smart_crusher/{outliers,error_keywords}.rs
// Copyright 2025 Headroom Contributors. Licensed under the Apache License, Version 2.0.
package io.github.ghiloufibg.svigrum.compressors;

import io.github.ghiloufibg.svigrum.core.json.Json;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.SortedMap;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;

/** Finds the items that a sample must not leave out. */
final class UnusualItems {
  private static final List<String> ERROR_WORDS =
      List.of(
          "error",
          "exception",
          "failed",
          "failure",
          "critical",
          "fatal",
          "crash",
          "panic",
          "abort",
          "timeout",
          "denied",
          "rejected");
  private static final int SMALLEST = 5;
  private static final double COMMON = 0.8;
  private static final double RARE = 0.2;
  private static final int MAX_DISTINCT = 50;
  private static final int MAX_USUAL = 5;
  private static final String NULL = "__none__";

  private UnusualItems() {}

  static boolean mentionsError(final String text) {
    final String lowerCase = text.toLowerCase(Locale.ROOT);
    return ERROR_WORDS.stream().anyMatch(lowerCase::contains);
  }

  static SortedSet<Integer> errors(final List<String> texts) {
    final SortedSet<Integer> errors = new TreeSet<>();
    for (int i = 0; i < texts.size(); i++) {
      if (mentionsError(texts.get(i))) {
        errors.add(i);
      }
    }
    return errors;
  }

  /** The objects with a member that few others have, or with a rare value of a common member. */
  static SortedSet<Integer> outliers(final List<Json.Obj> items) {
    final SortedSet<Integer> outliers = new TreeSet<>();
    if (items.size() < SMALLEST) {
      return outliers;
    }
    final Map<String, Integer> counts = new HashMap<>();
    items.forEach(
        item -> item.members().keySet().forEach(name -> counts.merge(name, 1, Integer::sum)));
    for (int i = 0; i < items.size(); i++) {
      if (items.get(i).members().keySet().stream()
          .anyMatch(name -> counts.get(name) < items.size() * RARE)) {
        outliers.add(i);
      }
    }
    counts.forEach(
        (name, count) -> {
          if (count >= items.size() * COMMON) {
            addRareValues(items, name, count, outliers);
          }
        });
    return outliers;
  }

  private static void addRareValues(
      final List<Json.Obj> items,
      final String name,
      final int total,
      final SortedSet<Integer> outliers) {
    final SortedMap<String, Integer> counts = new TreeMap<>(Text.BY_CODE_POINT);
    final Set<String> distinct = new HashSet<>();
    for (final Json.Obj item : items) {
      final Json value = item.get(name);
      if (value != null) {
        counts.merge(text(value), 1, Integer::sum);
        if (!value.equals(Json.NULL)) {
          distinct.add(text(value));
        }
      }
    }
    if (distinct.size() < 2 || distinct.size() > MAX_DISTINCT) {
      return;
    }
    final int needed = (int) Math.ceil(total * COMMON);
    final Set<String> usual = new HashSet<>();
    int covered = 0;
    for (final Map.Entry<String, Integer> value :
        counts.entrySet().stream()
            .sorted(Map.Entry.comparingByValue(Comparator.reverseOrder()))
            .toList()) {
      if (covered >= needed) {
        break;
      }
      usual.add(value.getKey());
      covered += value.getValue();
    }
    if (usual.size() > MAX_USUAL) {
      return;
    }
    for (int i = 0; i < items.size(); i++) {
      final Json value = items.get(i).get(name);
      if (value != null && !usual.contains(text(value))) {
        outliers.add(i);
      }
    }
  }

  private static String text(final Json value) {
    return switch (value) {
      case Json.Null() -> NULL;
      case Json.Str(final String text) -> text;
      default -> StrictJson.write(value);
    };
  }
}
