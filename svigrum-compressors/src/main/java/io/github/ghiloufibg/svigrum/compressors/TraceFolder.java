// Ported from Headroom 0.46.0: crates/headroom-core/src/transforms/log_compressor.rs
// Copyright 2025 Headroom Contributors. Licensed under the Apache License, Version 2.0.
package io.github.ghiloufibg.svigrum.compressors;

import java.util.ArrayList;
import java.util.List;

/** Shortens a long stack trace: its first frames and the application's own frames stay. */
final class TraceFolder {
  private static final int HEAD_FRAMES = 3;
  private static final int APPLICATION_FRAMES = 5;
  private static final List<String> CHAIN_STARTS =
      List.of(
          "Caused by:",
          "Suppressed:",
          "... ",
          "--->",
          "--- End of",
          "During handling",
          "The above exception");
  private static final List<String> RUNTIME_STARTS =
      List.of(
          "at java.",
          "at jdk.",
          "at sun.",
          "at javax.",
          "at scala.",
          "at System.",
          "at Microsoft.",
          "runtime.",
          "created by runtime.");
  private static final List<String> RUNTIME_PARTS =
      List.of(
          "site-packages/",
          "/usr/lib/python",
          "lib/python3.",
          "node:internal/",
          "node_modules/",
          "(internal/",
          "core::",
          "std::",
          "alloc::",
          "rust_begin_unwind",
          "__rust_",
          "/rustc/",
          "/usr/local/go/src/",
          "/libexec/src/runtime/");

  private final List<LogLine> kept = new ArrayList<>();
  private final List<Integer> dropped = new ArrayList<>();
  private int foldStart = -1;
  private int foldLength;

  private TraceFolder() {}

  /** The lines that stay, with one marker per folded run, and the numbers of the others. */
  record Folded(List<LogLine> kept, List<Integer> dropped) {}

  static Folded fold(final List<LogLine> trace) {
    final TraceFolder folder = new TraceFolder();
    int frames = 0;
    int applicationFrames = 0;
    boolean previousDropped = false;
    for (final LogLine line : trace) {
      final boolean chain = startsWithAny(Text.trimStart(line.content()), CHAIN_STARTS);
      if (!chain && TraceFlavor.isFrame(line.content())) {
        frames++;
        final boolean runtime = isRuntime(line.content());
        previousDropped =
            frames > HEAD_FRAMES && (runtime || applicationFrames >= APPLICATION_FRAMES);
        if (!previousDropped && !runtime) {
          applicationFrames++;
        }
      } else {
        previousDropped = previousDropped && !chain && line.isIndented();
      }
      if (previousDropped) {
        folder.drop(line);
      } else {
        folder.keep(line);
      }
    }
    folder.endFold();
    return new Folded(folder.kept, folder.dropped);
  }

  private void drop(final LogLine line) {
    foldStart = foldStart < 0 ? line.number() : foldStart;
    foldLength++;
    dropped.add(line.number());
  }

  private void keep(final LogLine line) {
    endFold();
    kept.add(line);
  }

  private void endFold() {
    if (foldStart >= 0) {
      kept.add(LogLine.fold(foldStart, foldLength));
      foldStart = -1;
      foldLength = 0;
    }
  }

  private static boolean isRuntime(final String line) {
    return startsWithAny(Text.trimStart(line), RUNTIME_STARTS)
        || RUNTIME_PARTS.stream().anyMatch(line::contains);
  }

  private static boolean startsWithAny(final String text, final List<String> prefixes) {
    return prefixes.stream().anyMatch(text::startsWith);
  }
}
