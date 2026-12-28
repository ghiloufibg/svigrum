// Ported from Headroom 0.46.0: crates/headroom-core/src/transforms/log_compressor.rs
// Copyright 2025 Headroom Contributors. Licensed under the Apache License, Version 2.0.
package io.github.ghiloufibg.svigrum.compressors;

record LogLine(int number, String content, Level level, boolean inTrace, boolean summary) {
  private static final float FOLD_SCORE = 0.8f;

  enum Level {
    ERROR(1.0f),
    FAIL(1.0f),
    WARN(0.5f),
    INFO(0.1f),
    DEBUG(0.05f),
    TRACE(0.02f),
    UNKNOWN(0.1f),
    FOLD(FOLD_SCORE);

    private final float score;

    Level(final float score) {
      this.score = score;
    }
  }

  /** Stands for the stack frames that were folded from the given line on. */
  static LogLine fold(final int number, final int frames) {
    return new LogLine(
        number, "      [... " + frames + " frames collapsed]", Level.FOLD, true, false);
  }

  float score() {
    if (level == Level.FOLD) {
      return FOLD_SCORE;
    }
    final float inContext = level.score + (inTrace ? 0.3f : 0f) + (summary ? 0.4f : 0f);
    return Math.min(inContext, 1f);
  }

  boolean isIndented() {
    return isIndented(content);
  }

  static boolean isIndented(final String line) {
    return line.startsWith(" ") || line.startsWith("\t");
  }
}
