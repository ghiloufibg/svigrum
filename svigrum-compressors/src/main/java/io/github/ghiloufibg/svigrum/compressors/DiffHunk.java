// Ported from Headroom 0.46.0: crates/headroom-core/src/transforms/diff_compressor.rs
// Copyright 2025 Headroom Contributors. Licensed under the Apache License, Version 2.0.
package io.github.ghiloufibg.svigrum.compressors;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.NavigableSet;
import java.util.Optional;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** A hunk of a unified diff, or of a combined one, which has a column for each parent. */
record DiffHunk(String header, List<String> lines) {
  private static final int CONTEXT = 2;
  private static final String SIGNATURE = "-- ";
  private static final Pattern HEADER =
      Pattern.compile(
          "(?:@@(?: -N){1} \\+N @@|@@@(?: -N){2} \\+N @@@|@@@@(?: -N){3} \\+N @@@@).*"
              .replace("N", "[0-9]+(?:,[0-9]+)?"),
          Pattern.DOTALL);
  private static final Pattern NEW_START = Pattern.compile("\\+([0-9]+)");

  /** The line numbers reached in each parent and in the new file. */
  private record Position(long[] old, long current) {
    Position after(final String line) {
      if (line.startsWith("\\")) {
        return this;
      }
      final String columns = line.substring(0, Math.min(old.length, line.length()));
      final boolean deleted = columns.contains("-");
      final long[] next = old.clone();
      for (int i = 0; i < next.length; i++) {
        final char column = i < columns.length() ? columns.charAt(i) : ' ';
        if (deleted ? column == '-' : column != '+') {
          next[i]++;
        }
      }
      return new Position(next, deleted ? current : current + 1);
    }
  }

  private record Ranges(Position start, long[] oldLengths, long length, String heading) {
    boolean coveredAt(final Position position) {
      boolean covered = position.current() - start.current() >= length;
      for (int i = 0; i < oldLengths.length; i++) {
        covered &= position.old()[i] - start.old()[i] >= oldLengths[i];
      }
      return covered;
    }
  }

  static boolean isHeader(final String line) {
    return HEADER.matcher(line).matches();
  }

  int parents() {
    int marks = 0;
    while (header.charAt(marks) == '@') {
      marks++;
    }
    return Math.max(1, marks - 1);
  }

  long newStart() {
    final Matcher start = NEW_START.matcher(header);
    return start.find() ? number(start.group(1)).orElse(0L) : 0;
  }

  boolean isAddition(final String line) {
    return !isDeletion(line) && columns(line).contains("+");
  }

  boolean isDeletion(final String line) {
    return columns(line).contains("-");
  }

  private String columns(final String line) {
    return line.substring(0, Math.min(parents(), line.length()));
  }

  private boolean isChange(final String line) {
    return isAddition(line) || isDeletion(line);
  }

  /**
   * Keeps the changes and a little context around them. A hunk with distant changes becomes several
   * ones, so that every header stays true.
   */
  List<DiffHunk> withLessContext() {
    final Optional<Ranges> ranges = ranges();
    final int body = ranges.map(this::bodyLength).orElse(lines.size());
    int signature = body;
    while (signature < lines.size() && !lines.get(signature).equals(SIGNATURE)) {
      signature++;
    }
    if (lines.subList(body, signature).stream().anyMatch(this::isChange)) {
      return List.of(this);
    }
    final NavigableSet<Integer> kept = keptLines(body, signature);
    final boolean headerStaysTrue = kept.headSet(body).isEmpty() || kept.size() == lines.size();
    if (ranges.isEmpty() || headerStaysTrue) {
      return List.of(new DiffHunk(header, kept.stream().map(lines::get).toList()));
    }
    return split(kept, body, ranges.get());
  }

  private NavigableSet<Integer> keptLines(final int body, final int signature) {
    final NavigableSet<Integer> kept = new TreeSet<>();
    for (int i = 0; i < body; i++) {
      if (isChange(lines.get(i))) {
        addRange(kept, i - CONTEXT, i + CONTEXT);
      }
    }
    if (kept.isEmpty()) {
      addRange(kept, 0, CONTEXT - 1);
    } else {
      for (int i = 0; i < lines.size(); i++) {
        if (lines.get(i).startsWith("\\")) {
          kept.add(i);
        }
      }
    }
    int last = lines.size() - 1;
    while (last >= 0 && lines.get(last).isEmpty()) {
      last--;
    }
    if (signature < lines.size()) {
      addRange(kept, signature, last);
    }
    return kept;
  }

  private void addRange(final NavigableSet<Integer> numbers, final int first, final int last) {
    for (int i = Math.max(0, first); i <= Math.min(last, lines.size() - 1); i++) {
      numbers.add(i);
    }
  }

  private List<DiffHunk> split(
      final NavigableSet<Integer> kept, final int body, final Ranges ranges) {
    final List<List<Integer>> runs = new ArrayList<>();
    for (final int i : kept) {
      if (runs.isEmpty() || (i < body && runs.getLast().getLast() != i - 1)) {
        runs.add(new ArrayList<>());
      }
      runs.getLast().add(i);
    }
    final List<DiffHunk> hunks = new ArrayList<>();
    Position position = ranges.start();
    int next = 0;
    for (final List<Integer> run : runs) {
      while (next < run.getFirst()) {
        position = position.after(lines.get(next++));
      }
      final Position start = position;
      for (final int i : run) {
        position = i < body ? position.after(lines.get(i)) : position;
      }
      next = run.getLast() + 1;
      hunks.add(
          new DiffHunk(
              headerFor(start, position) + ranges.heading(),
              run.stream().map(lines::get).toList()));
    }
    return hunks;
  }

  private String headerFor(final Position start, final Position end) {
    final String marks = "@".repeat(parents() + 1);
    final StringBuilder text = new StringBuilder(marks);
    for (int i = 0; i < parents(); i++) {
      text.append(range('-', start.old()[i], end.old()[i] - start.old()[i]));
    }
    text.append(range('+', start.current(), end.current() - start.current()));
    return text.append(' ').append(marks).toString();
  }

  private String range(final char sign, final long start, final long length) {
    if (parents() > 1) {
      return " " + sign + start + "," + length;
    }
    // By convention, an empty range starts at the line before it.
    final long first = length == 0 ? Math.max(0, start - 1) : start;
    return " " + sign + first + (length == 1 ? "" : "," + length);
  }

  private int bodyLength(final Ranges ranges) {
    Position position = ranges.start();
    int length = 0;
    while (length < lines.size() && !ranges.coveredAt(position)) {
      position = position.after(lines.get(length));
      length++;
    }
    return length;
  }

  private Optional<Ranges> ranges() {
    final int parents = parents();
    final String marks = "@".repeat(parents + 1);
    final int end = header.indexOf(" " + marks, marks.length());
    final List<String> ranges = Text.words(header.substring(marks.length(), end));
    final long[] starts = new long[parents + 1];
    final long[] lengths = new long[parents + 1];
    for (int i = 0; i <= parents; i++) {
      final String[] range = ranges.get(i).substring(1).split(",", -1);
      final Optional<Long> start = number(range[0]);
      final Optional<Long> length = range.length == 1 ? Optional.of(1L) : number(range[1]);
      if (start.isEmpty() || length.isEmpty()) {
        return Optional.empty();
      }
      lengths[i] = length.get();
      starts[i] = start.get() + (lengths[i] == 0 && parents == 1 ? 1 : 0);
    }
    return Optional.of(
        new Ranges(
            new Position(Arrays.copyOf(starts, parents), starts[parents]),
            Arrays.copyOf(lengths, parents),
            lengths[parents],
            header.substring(end + 1 + marks.length())));
  }

  private static Optional<Long> number(final String digits) {
    return digits.length() > 18 ? Optional.empty() : Optional.of(Long.parseLong(digits));
  }
}
