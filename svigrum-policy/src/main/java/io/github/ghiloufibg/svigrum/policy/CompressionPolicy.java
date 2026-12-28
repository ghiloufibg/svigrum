// Ported from Headroom 0.46.0: crates/headroom-core/src/compression_policy.rs
// Copyright 2025 Headroom Contributors. Licensed under the Apache License, Version 2.0.
package io.github.ghiloufibg.svigrum.policy;

/**
 * What each auth mode allows. Headroom defines {@code maxLossyRatio} and {@code
 * volatileTokenThreshold} without reading them anywhere, so neither limits anything here either.
 */
public record CompressionPolicy(
    boolean liveZoneOnly,
    boolean cacheAlignerEnabled,
    int volatileTokenThreshold,
    double maxLossyRatio) {

  private static final CompressionPolicy AGGRESSIVE = new CompressionPolicy(false, true, 128, 0.45);
  private static final CompressionPolicy CONSERVATIVE =
      new CompressionPolicy(true, false, 32, 0.25);

  public static CompressionPolicy forMode(final AuthMode mode) {
    return switch (mode) {
      case PAYG, OAUTH -> AGGRESSIVE;
      case SUBSCRIPTION -> CONSERVATIVE;
    };
  }
}
