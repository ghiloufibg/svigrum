// Ported from Headroom 0.46.0: crates/headroom-core/src/transforms/smart_crusher/stats_math.rs
// Copyright 2025 Headroom Contributors. Licensed under the Apache License, Version 2.0.
package io.github.ghiloufibg.svigrum.compressors;

import io.github.ghiloufibg.svigrum.core.json.Json;
import java.util.List;
import java.util.OptionalDouble;

/** Sums run from first to last, because the order changes the last digits of the result. */
final class Statistics {
  /** How many standard deviations from the mean make a value unusual. */
  static final double UNUSUAL = 2;

  private Statistics() {}

  /** The number a JSON value holds, unless it is not a number or too large. */
  static OptionalDouble number(final Json value) {
    if (value instanceof final Json.Num number) {
      final double parsed = number.asDouble();
      return Double.isFinite(parsed) ? OptionalDouble.of(parsed) : OptionalDouble.empty();
    }
    return OptionalDouble.empty();
  }

  static List<Double> numbers(final List<Json> values) {
    return values.stream()
        .map(Statistics::number)
        .filter(OptionalDouble::isPresent)
        .map(OptionalDouble::getAsDouble)
        .toList();
  }

  /** The mean, or 0 without values. It is not finite when the sum is too large. */
  static double mean(final List<Double> values) {
    double sum = 0;
    for (final double value : values) {
      sum += value;
    }
    return values.isEmpty() ? 0 : sum / values.size();
  }

  /** The sample variance, or 0 with less than two values. */
  static double variance(final List<Double> values) {
    if (values.size() < 2) {
      return 0;
    }
    final double mean = mean(values);
    double sum = 0;
    for (final double value : values) {
      sum += (value - mean) * (value - mean);
    }
    return sum / (values.size() - 1);
  }

  static double deviation(final List<Double> values) {
    return Math.sqrt(variance(values));
  }
}
