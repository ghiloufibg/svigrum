// Ported from Headroom 0.46.0:
// crates/headroom-core/src/transforms/smart_crusher/{analyzer,field_detect,statistics}.rs
// Copyright 2025 Headroom Contributors. Licensed under the Apache License, Version 2.0.
package io.github.ghiloufibg.svigrum.compressors;

import io.github.ghiloufibg.svigrum.core.json.Json;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.regex.Pattern;

/**
 * What the values of one member have in common over all objects of an array.
 *
 * @param numbers present when the member holds numbers
 * @param length the mean length of its strings, in characters
 */
record FieldStats(
    String name,
    Kind kind,
    int distinct,
    double uniqueness,
    Optional<Numbers> numbers,
    double length) {

  enum Kind {
    NUMBER,
    STRING,
    OTHER
  }

  /** The changes are indexes in the list of numbers where the level shifts. */
  record Numbers(double min, double max, double mean, double variance, List<Integer> changes) {}

  private static final int WINDOW = 5;
  private static final int UUID_LENGTH = 36;
  private static final Pattern UUID =
      Pattern.compile("[0-9a-fA-F]{8}-(?:[0-9a-fA-F]{4}-){3}[0-9a-fA-F]{12}");
  private static final Pattern DATE_TIME =
      Pattern.compile("\\d{4}-\\d\\d-\\d\\d(?:[T ]\\d\\d:\\d\\d:\\d\\d.*)?", Pattern.DOTALL);
  private static final double EARLIEST_SECOND = 1e9;
  private static final double LATEST_SECOND = 2e9;
  private static final double MILLIS = 1000;

  static FieldStats of(final String name, final List<Json.Obj> items) {
    final List<Json> values = items.stream().map(item -> item.get(name)).toList();
    final List<Json> present =
        values.stream().filter(v -> v != null && !v.equals(Json.NULL)).toList();
    if (present.isEmpty()) {
      return new FieldStats(name, Kind.OTHER, 0, 0, Optional.empty(), 0);
    }
    final int distinct = (int) values.stream().map(FieldStats::text).distinct().count();
    final Kind kind =
        switch (present.getFirst()) {
          case Json.Num _ -> Kind.NUMBER;
          case Json.Str _ -> Kind.STRING;
          default -> Kind.OTHER;
        };
    return new FieldStats(
        name,
        kind,
        distinct,
        (double) distinct / values.size(),
        kind == Kind.NUMBER ? numbers(present) : Optional.empty(),
        kind == Kind.STRING ? meanLength(present) : 0);
  }

  private static String text(final Json value) {
    return switch (value) {
      case null -> "None";
      case Json.Null() -> "None";
      case Json.Bool(final boolean flag) -> flag ? "True" : "False";
      case Json.Str(final String text) -> text;
      default -> StrictJson.write(value);
    };
  }

  private static double meanLength(final List<Json> values) {
    return Statistics.mean(
        values.stream()
            .filter(Json.Str.class::isInstance)
            .map(value -> ((Json.Str) value).value())
            .map(text -> (double) text.codePointCount(0, text.length()))
            .toList());
  }

  private static Optional<Numbers> numbers(final List<Json> values) {
    final List<Double> numbers = Statistics.numbers(values);
    if (numbers.isEmpty() || !Double.isFinite(Statistics.variance(numbers))) {
      return Optional.empty();
    }
    return Optional.of(
        new Numbers(
            numbers.stream().reduce(Math::min).orElseThrow(),
            numbers.stream().reduce(Math::max).orElseThrow(),
            Statistics.mean(numbers),
            Statistics.variance(numbers),
            changes(numbers)));
  }

  private static List<Integer> changes(final List<Double> numbers) {
    final double limit = Statistics.UNUSUAL * Statistics.deviation(numbers);
    final List<Integer> changes = new ArrayList<>();
    if (numbers.size() < WINDOW * 2 || !(limit > 0)) {
      return changes;
    }
    for (int i = WINDOW; i < numbers.size() - WINDOW; i++) {
      final double before = Statistics.mean(numbers.subList(i - WINDOW, i));
      final double after = Statistics.mean(numbers.subList(i, i + WINDOW));
      if (Math.abs(after - before) > limit
          && (changes.isEmpty() || i - changes.getLast() > WINDOW)) {
        changes.add(i);
      }
    }
    return changes;
  }

  boolean hasChanges() {
    return numbers.isPresent() && !numbers.get().changes().isEmpty();
  }

  /** The objects whose number is far from the mean. */
  List<Integer> unusual(final List<Json.Obj> items) {
    final List<Integer> unusual = new ArrayList<>();
    if (numbers.isPresent() && numbers.get().variance() > 0) {
      final double limit = Statistics.UNUSUAL * Math.sqrt(numbers.get().variance());
      for (int i = 0; i < items.size(); i++) {
        final OptionalDouble number = Statistics.number(items.get(i).get(name));
        if (number.isPresent() && Math.abs(number.getAsDouble() - numbers.get().mean()) > limit) {
          unusual.add(i);
        }
      }
    }
    return unusual;
  }

  boolean isTime(final List<Json.Obj> items) {
    if (kind == Kind.STRING) {
      final List<String> sample =
          items.stream().limit(10).map(item -> item.text(name)).filter(Objects::nonNull).toList();
      final long dates = sample.stream().filter(s -> DATE_TIME.matcher(s).matches()).count();
      return !sample.isEmpty() && (double) dates / sample.size() > 0.5;
    }
    return numbers.filter(n -> isTimestamp(n.min()) || isTimestamp(n.min() / MILLIS)).isPresent();
  }

  private static boolean isTimestamp(final double seconds) {
    return seconds >= EARLIEST_SECOND && seconds <= LATEST_SECOND;
  }

  /** How sure it is that the member identifies its object, or 0 when it does not. */
  double idConfidence(final List<Json.Obj> items) {
    if (uniqueness < 0.9) {
      return 0;
    }
    if (kind == Kind.STRING) {
      final List<String> sample =
          items.stream().limit(20).map(item -> item.text(name)).filter(Objects::nonNull).toList();
      if (!sample.isEmpty()) {
        final long uuids = sample.stream().filter(FieldStats::isUuid).count();
        if ((double) uuids / sample.size() > 0.8) {
          return 0.95;
        }
        if (uniqueness > 0.95
            && Statistics.mean(sample.stream().map(FieldStats::entropy).toList()) > 0.7) {
          return 0.8;
        }
      }
    }
    if (kind == Kind.NUMBER && uniqueness > 0.95) {
      if (isSequence(items.stream().map(item -> item.get(name)).toList())) {
        return 0.9;
      }
      if (numbers.isPresent() && numbers.get().max() - numbers.get().min() > 0) {
        return 0.85;
      }
    }
    return uniqueness > 0.98 ? 0.7 : 0;
  }

  private static boolean isUuid(final String text) {
    return text.length() == UUID_LENGTH && UUID.matcher(text).matches();
  }

  /** From 0 when all characters are the same to 1 when all are equally frequent. */
  private static double entropy(final String text) {
    final Map<Integer, Integer> counts = new HashMap<>();
    text.codePoints().forEach(c -> counts.merge(c, 1, Integer::sum));
    final int length = text.codePointCount(0, text.length());
    if (counts.size() < 2) {
      return 0;
    }
    double entropy = 0;
    for (final int count : counts.values()) {
      final double share = (double) count / length;
      entropy -= share * Math.log(share);
    }
    return entropy / Math.log(counts.size());
  }

  /** How sure it is that the member ranks its object, or 0 when it does not. */
  double scoreConfidence(final List<Json.Obj> items) {
    if (numbers.isEmpty()) {
      return 0;
    }
    final double bounds = boundsConfidence(numbers.get().min(), numbers.get().max());
    final List<Json> values =
        items.stream().map(item -> item.get(name)).filter(Objects::nonNull).toList();
    if (bounds == 0
        || isSequence(
            items.stream()
                .limit(50)
                .map(item -> item.get(name))
                .filter(Objects::nonNull)
                .toList())) {
      return 0;
    }
    final List<Double> ordered = Statistics.numbers(values);
    double confidence = bounds;
    if (ordered.size() >= 5) {
      final int pairs = ordered.size() - 1;
      int descending = 0;
      for (int i = 0; i < pairs; i++) {
        descending += ordered.get(i) >= ordered.get(i + 1) ? 1 : 0;
      }
      if ((double) descending / pairs > 0.7) {
        confidence += 0.3;
      }
    }
    final List<Double> first = ordered.stream().limit(20).toList();
    final long fractions = first.stream().filter(v -> v != Math.rint(v)).count();
    if (!first.isEmpty() && fractions > first.size() * 0.3) {
      confidence += 0.1;
    }
    return confidence >= 0.4 ? Math.min(confidence, 0.95) : 0;
  }

  private static double boundsConfidence(final double min, final double max) {
    if (min >= 0 && max <= 1) {
      return 0.4;
    } else if (min >= 0 && max <= 10) {
      return 0.3;
    } else if (min >= 0 && max <= 100) {
      return 0.25;
    }
    return min >= -1 && max <= 1 ? 0.35 : 0;
  }

  /** Whether the values are mostly consecutive numbers in ascending order. */
  private static boolean isSequence(final List<Json> values) {
    final List<Double> numbers = new ArrayList<>();
    boolean realNumber = false;
    for (final Json value : values) {
      if (value instanceof Json.Str(final String text)) {
        integer(text).ifPresent(numbers::add);
      } else if (Statistics.number(value).isPresent()) {
        numbers.add(Statistics.number(value).getAsDouble());
        realNumber = true;
      }
    }
    if (numbers.size() < 5 || !realNumber) {
      return false;
    }
    final List<Double> sorted = numbers.stream().sorted().toList();
    double sum = 0;
    int steps = 0;
    int ascending = 0;
    final int pairs = numbers.size() - 1;
    for (int i = 0; i < pairs; i++) {
      final double step = sorted.get(i + 1) - sorted.get(i);
      sum += step;
      steps += isStep(step) ? 1 : 0;
      ascending += numbers.get(i) <= numbers.get(i + 1) ? 1 : 0;
    }
    return isStep(sum / pairs) && (double) steps / pairs > 0.8 && (double) ascending / pairs > 0.7;
  }

  private static boolean isStep(final double difference) {
    return difference >= 0.5 && difference <= 2;
  }

  private static Optional<Double> integer(final String text) {
    final String digits = Text.trim(text);
    if (digits.startsWith("_")
        || digits.endsWith("_")
        || digits.contains("__")
        || !Text.isMadeOf(digits, "+-_")) {
      return Optional.empty();
    }
    try {
      return Optional.of((double) Long.parseLong(digits.replace("_", "")));
    } catch (final NumberFormatException e) {
      return Optional.empty();
    }
  }
}
