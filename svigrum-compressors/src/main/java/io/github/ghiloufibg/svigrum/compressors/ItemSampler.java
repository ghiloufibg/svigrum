// Ported from Headroom 0.46.0:
// crates/headroom-core/src/transforms/smart_crusher/{analyzer,planning,orchestration}.rs
// Copyright 2025 Headroom Contributors. Licensed under the Apache License, Version 2.0.
package io.github.ghiloufibg.svigrum.compressors;

import io.github.ghiloufibg.svigrum.compressors.FieldStats.Kind;
import io.github.ghiloufibg.svigrum.core.json.Json;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.SortedSet;
import java.util.TreeSet;
import java.util.stream.IntStream;

/** Chooses the objects of an array that represent it best. */
final class ItemSampler {
  private static final double RELEVANT = 0.3;
  private static final double VERY_RELEVANT = 0.6;
  private static final int MAX_RELEVANT = 3;
  private static final double CLEAR_SCORE = 0.5;
  private static final int KEPT_AT_START = 3;
  private static final int KEPT_AT_END = 2;
  private static final int PER_CLUSTER = 2;
  private static final int CLUSTER_PREFIX = 50;

  private final List<Json.Obj> items;
  private final List<String> texts;
  private final String query;
  private final int limit;
  private final List<FieldStats> fields;
  private final SortedSet<Integer> errors;
  private final SortedSet<Integer> outliers;
  private final SortedSet<Integer> unusual = new TreeSet<>();

  /**
   * @param texts the JSON text of each item
   * @param limit how many items to keep, unless more are important
   */
  ItemSampler(
      final List<Json.Obj> items, final List<String> texts, final String query, final int limit) {
    this.items = items;
    this.texts = texts;
    this.query = query;
    this.limit = limit;
    final SortedSet<String> names = new TreeSet<>(Text.BY_CODE_POINT);
    items.forEach(item -> names.addAll(item.members().keySet()));
    this.fields = names.stream().map(name -> FieldStats.of(name, items)).toList();
    this.errors = UnusualItems.errors(texts);
    this.outliers = UnusualItems.outliers(items);
    fields.forEach(field -> unusual.addAll(field.unusual(items)));
  }

  /** The indexes of the chosen items, or nothing when every item seems to matter. */
  Optional<SortedSet<Integer>> sample() {
    if (!canLeaveOut()) {
      return Optional.empty();
    }
    final boolean time = fields.stream().anyMatch(field -> field.isTime(items));
    final boolean varies =
        fields.stream().anyMatch(f -> f.numbers().filter(n -> n.variance() > 0).isPresent());
    if (time && varies) {
      return Optional.of(
          fields.stream().anyMatch(FieldStats::hasChanges)
              ? sampleAroundChanges()
              : sampleEvenly());
    }
    if (isLog()) {
      return Optional.of(
          fields.stream()
                  .filter(field -> field.name().toLowerCase(Locale.ROOT).contains("message"))
                  .findFirst()
                  .filter(field -> field.uniqueness() < 0.5)
                  .isPresent()
              ? sampleClusters()
              : sampleEvenly());
    }
    return Optional.of(
        bestScore()
            .filter(field -> field.scoreConfidence(items) >= CLEAR_SCORE)
            .map(this::sampleHighest)
            .orElseGet(this::sampleEvenly));
  }

  /** Unique objects without any sign of what is important must all stay. */
  private boolean canLeaveOut() {
    FieldStats id = null;
    double confidence = 0;
    for (final FieldStats field : fields) {
      final double current = field.idConfidence(items);
      if (current > confidence) {
        id = field;
        confidence = current;
      }
    }
    final double strings = meanUniqueness(Kind.STRING, id);
    final double content = Math.max(strings, meanUniqueness(Kind.NUMBER, id));
    return (id != null && content < 0.1)
        || Math.max(strings, id == null ? 0 : id.uniqueness()) < 0.3
        || !errors.isEmpty()
        || !outliers.isEmpty()
        || !unusual.isEmpty()
        || fields.stream().anyMatch(FieldStats::hasChanges)
        || bestScore().isPresent();
  }

  private double meanUniqueness(final Kind kind, final FieldStats id) {
    return Statistics.mean(
        fields.stream()
            .filter(field -> field.kind() == kind && field != id)
            .map(FieldStats::uniqueness)
            .toList());
  }

  private boolean isLog() {
    boolean message = false;
    boolean level = false;
    for (final FieldStats field : fields) {
      if (field.kind() == Kind.STRING) {
        if (field.uniqueness() > 0.5 && field.length() > 20) {
          message = true;
        } else if (field.uniqueness() < 0.1 && field.distinct() >= 2 && field.distinct() <= 10) {
          level = true;
        }
      }
    }
    return message && level;
  }

  private Optional<FieldStats> bestScore() {
    FieldStats best = null;
    double confidence = 0;
    for (final FieldStats field : fields) {
      final double current = field.scoreConfidence(items);
      if (current > confidence) {
        best = field;
        confidence = current;
      }
    }
    return Optional.ofNullable(best);
  }

  private SortedSet<Integer> sampleEvenly() {
    final SortedSet<Integer> kept = AnchorSelector.select(items, false, query);
    kept.addAll(errors);
    kept.addAll(outliers);
    kept.addAll(unusual);
    addAroundChanges(kept, 1);
    return withinLimit(kept, addMatching(kept));
  }

  private SortedSet<Integer> sampleAroundChanges() {
    final SortedSet<Integer> kept = AnchorSelector.select(items, false, query);
    addAroundChanges(kept, 2);
    kept.addAll(errors);
    kept.addAll(outliers);
    return withinLimit(kept, addMatching(kept));
  }

  private SortedSet<Integer> sampleClusters() {
    final SortedSet<Integer> kept = AnchorSelector.select(items, true, query);
    kept.addAll(errors);
    kept.addAll(outliers);
    FieldStats message = null;
    for (final FieldStats field : fields) {
      if (field.kind() == Kind.STRING
          && field.uniqueness() > (message == null ? 0.3 : message.uniqueness())) {
        message = field;
      }
    }
    if (message != null) {
      final Map<String, Integer> clusters = new HashMap<>();
      for (int i = 0; i < items.size(); i++) {
        final String text = items.get(i).text(message.name());
        if (clusters.merge(start(text == null ? "" : text), 1, Integer::sum) <= PER_CLUSTER) {
          kept.add(i);
        }
      }
    }
    return withinLimit(kept, addMatching(kept));
  }

  private static String start(final String text) {
    return text.codePointCount(0, text.length()) <= CLUSTER_PREFIX
        ? text
        : text.substring(0, text.offsetByCodePoints(0, CLUSTER_PREFIX));
  }

  private SortedSet<Integer> sampleHighest(final FieldStats score) {
    final SortedSet<Integer> kept = new TreeSet<>();
    IntStream.range(0, items.size())
        .boxed()
        .sorted(Comparator.comparingDouble(i -> -score(items.get(i), score.name())))
        .limit(Math.max(0, limit - MAX_RELEVANT))
        .forEach(kept::add);
    kept.addAll(errors);
    kept.addAll(outliers);
    if (query.isEmpty()) {
      return kept;
    }
    final QueryTerms terms = new QueryTerms(query);
    final List<Double> relevance = Relevance.boosted(texts, query);
    for (int i = 0; i < items.size(); i++) {
      if (terms.isIn(items.get(i))) {
        kept.add(i);
      }
    }
    int added = 0;
    for (int i = 0; i < items.size() && added < MAX_RELEVANT; i++) {
      if (relevance.get(i) >= VERY_RELEVANT && kept.add(i)) {
        added++;
      }
    }
    return kept;
  }

  // Adding 0 turns -0 into 0, which sorts them as equal.
  private static double score(final Json.Obj item, final String name) {
    return Statistics.number(item.get(name)).orElse(0) + 0.0;
  }

  private void addAroundChanges(final SortedSet<Integer> kept, final int distance) {
    for (final FieldStats field : fields) {
      for (final int change : field.numbers().map(n -> n.changes()).orElse(List.of())) {
        for (int i = change - distance; i <= change + distance; i++) {
          if (i >= 0 && i < items.size()) {
            kept.add(i);
          }
        }
      }
    }
  }

  /** Adds the items that relate to the question and returns those that contain one of its terms. */
  private Set<Integer> addMatching(final SortedSet<Integer> kept) {
    final Set<Integer> matching = new HashSet<>();
    if (query.isEmpty()) {
      return matching;
    }
    final QueryTerms terms = new QueryTerms(query);
    final List<Double> relevance = Relevance.boosted(texts, query);
    for (int i = 0; i < items.size(); i++) {
      if (terms.isIn(items.get(i))) {
        matching.add(i);
        kept.add(i);
      } else if (relevance.get(i) >= RELEVANT) {
        kept.add(i);
      }
    }
    return matching;
  }

  private SortedSet<Integer> withinLimit(
      final SortedSet<Integer> kept, final Set<Integer> matching) {
    final List<String> contents = items.stream().map(StrictJson::canonical).toList();
    final Set<String> seen = new HashSet<>();
    final SortedSet<Integer> current = new TreeSet<>();
    kept.stream().filter(i -> seen.add(contents.get(i))).forEach(current::add);
    if (current.size() < limit) {
      fill(current, contents, seen);
    }
    if (current.size() <= limit) {
      return current;
    }
    final SortedSet<Integer> chosen = new TreeSet<>(errors);
    chosen.addAll(outliers);
    chosen.addAll(unusual);
    if (matching.size() <= limit) {
      matching.stream().filter(current::contains).forEach(chosen::add);
    }
    final int size = items.size();
    addUpToLimit(chosen, IntStream.range(0, Math.min(KEPT_AT_START, size)).boxed().toList());
    addUpToLimit(chosen, IntStream.range(Math.max(0, size - KEPT_AT_END), size).boxed().toList());
    addUpToLimit(chosen, current);
    return chosen;
  }

  private void addUpToLimit(final Set<Integer> chosen, final Collection<Integer> candidates) {
    for (final int candidate : candidates) {
      if (chosen.size() >= limit) {
        return;
      }
      chosen.add(candidate);
    }
  }

  /** Adds different items, evenly spread, until the limit is reached. */
  private void fill(
      final SortedSet<Integer> kept, final List<String> contents, final Set<String> seen) {
    final List<Integer> candidates = new ArrayList<>();
    IntStream.range(0, items.size()).filter(i -> !kept.contains(i)).forEach(candidates::add);
    final int step = Math.max(1, candidates.size() / (limit - kept.size() + 1));
    for (int offset = 0; offset < step; offset++) {
      for (int i = offset; i < candidates.size(); i += step) {
        if (kept.size() >= limit) {
          return;
        }
        if (seen.add(contents.get(candidates.get(i)))) {
          kept.add(candidates.get(i));
        }
      }
    }
  }
}
