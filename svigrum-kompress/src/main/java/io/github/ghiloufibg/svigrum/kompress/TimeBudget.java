// Ported from Headroom 0.46.0: headroom/transforms/content_router.py
// Copyright 2025 Headroom Contributors. Licensed under the Apache License, Version 2.0.
package io.github.ghiloufibg.svigrum.kompress;

import java.time.Duration;
import java.util.Optional;
import java.util.function.Function;

/** The time that a model may take for one request. Used by one thread. */
final class TimeBudget {
  private final long limit;
  private long used;
  private double slowest;

  TimeBudget(final Duration limit) {
    this.limit = limit.toNanos();
  }

  /** Does the work unless it would probably take longer than what is left. */
  <T> Optional<T> spend(final int size, final Function<Duration, Optional<T>> work) {
    final long left = limit - used;
    if (left <= 0 || size * slowest > left) {
      return Optional.empty();
    }
    final long start = System.nanoTime();
    try {
      return work.apply(Duration.ofNanos(left));
    } finally {
      final long time = System.nanoTime() - start;
      used += time;
      slowest = Math.max(slowest, (double) time / Math.max(1, size));
    }
  }
}
