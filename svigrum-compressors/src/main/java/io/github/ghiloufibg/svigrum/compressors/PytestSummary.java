// Ported from Headroom 0.46.0: crates/headroom-core/src/transforms/log_compressor.rs
// Copyright 2025 Headroom Contributors. Licensed under the Apache License, Version 2.0.
package io.github.ghiloufibg.svigrum.compressors;

import java.util.List;
import java.util.NavigableMap;
import java.util.NavigableSet;
import java.util.OptionalInt;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * The "short test summary info" sections of pytest: the failed tests by line number, the lines with
 * the totals, and the line of the first header.
 */
record PytestSummary(
    NavigableMap<Integer, String> tests, NavigableSet<Integer> totals, OptionalInt firstHeader) {

  static PytestSummary scan(final List<String> lines) {
    final NavigableMap<Integer, String> tests = new TreeMap<>();
    final NavigableSet<Integer> totals = new TreeSet<>();
    OptionalInt firstHeader = OptionalInt.empty();
    boolean inside = false;
    for (int number = 0; number < lines.size(); number++) {
      final String line = lines.get(number);
      final String withoutReturn =
          line.endsWith("\r") ? line.substring(0, line.length() - 1) : line;
      if (withoutReturn.startsWith("===")) {
        final boolean header =
            withoutReturn.endsWith("===") && withoutReturn.contains("short test summary info");
        if (header && firstHeader.isEmpty()) {
          firstHeader = OptionalInt.of(number);
        } else if (!header && inside) {
          totals.add(number);
        }
        inside = header;
      } else if (inside) {
        final String test = failedTest(line);
        if (!test.isEmpty()) {
          tests.put(number, test);
        }
      }
    }
    return new PytestSummary(tests, totals, firstHeader);
  }

  private static String failedTest(final String line) {
    for (final String prefix : List.of("FAILED ", "ERROR ")) {
      if (line.startsWith(prefix)) {
        final String rest = line.substring(prefix.length());
        final int reason = rest.indexOf(" - ");
        return Text.trim(reason < 0 ? rest : rest.substring(0, reason));
      }
    }
    return "";
  }

  /** The lines that stay even when the output is full: totals and the first error detail. */
  NavigableSet<Integer> reserved(final List<LogLine> lines) {
    final NavigableSet<Integer> reserved = new TreeSet<>(totals);
    lines.stream()
        .takeWhile(line -> line.number() < firstHeader.orElse(Integer.MAX_VALUE))
        .filter(line -> line.content().startsWith("E "))
        .findFirst()
        .ifPresent(line -> reserved.add(line.number()));
    return reserved;
  }
}
