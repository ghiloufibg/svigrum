// Ported from Headroom 0.46.0: headroom/transforms/pipeline.py
// Copyright 2025 Headroom Contributors. Licensed under the Apache License, Version 2.0.
package io.github.ghiloufibg.svigrum.transforms;

import java.time.Duration;
import java.util.function.LongSupplier;

/** Stops trying for a while after repeated failures. */
final class CircuitBreaker {
  private final int threshold;
  private final long coolDown;
  private final LongSupplier clock;
  private int failures;
  private boolean isTripped;
  private long openUntil;

  /**
   * @param threshold how many failures in a row stop it; 0 means never
   * @param clock the time in nanoseconds
   */
  CircuitBreaker(final int threshold, final Duration coolDown, final LongSupplier clock) {
    this.threshold = threshold;
    this.coolDown = coolDown.toNanos();
    this.clock = clock;
  }

  synchronized boolean isOpen() {
    isTripped = isTripped && clock.getAsLong() - openUntil < 0;
    return isTripped;
  }

  synchronized void failed() {
    failures++;
    if (threshold > 0 && failures >= threshold) {
      isTripped = true;
      openUntil = clock.getAsLong() + coolDown;
      failures = 0;
    }
  }

  synchronized void succeeded() {
    failures = 0;
  }
}
