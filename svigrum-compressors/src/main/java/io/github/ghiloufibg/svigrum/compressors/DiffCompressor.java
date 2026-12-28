// Ported from Headroom 0.46.0: crates/headroom-core/src/transforms/diff_compressor.rs
// Copyright 2025 Headroom Contributors. Licensed under the Apache License, Version 2.0.
package io.github.ghiloufibg.svigrum.compressors;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;

/** Trims the context of a diff, and drops the least relevant hunks of files with many. */
public final class DiffCompressor {
  private static final int MIN_LINES = 50;
  private static final int MAX_FILES = 20;
  private static final int MAX_HUNKS = 10;
  private static final double MAX_RATIO_FOR_MARKER = 0.8;
  private static final double CHANGE_SCORE = 0.03;
  private static final double MAX_CHANGE_SCORE = 0.3;
  private static final double CONTEXT_WORD_SCORE = 0.2;
  private static final double PRIORITY_SCORE = 0.3;
  private static final Pattern PRIORITY =
      Pattern.compile(
          "\\b(?:error|exception|fail(?:ed|ure)?|fatal|critical|crash|panic"
              + "|important|note|todo|fixme|hack|xxx|bug|fix"
              + "|security|auth|password|secret|token)\\b",
          Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE | Pattern.UNICODE_CHARACTER_CLASS);

  private final boolean withMarker;

  /** {@code withMarker} allows markers through which the model can retrieve the original. */
  public DiffCompressor(final boolean withMarker) {
    this.withMarker = withMarker;
  }

  /** {@code context} is what the user asked for: hunks that contain its words are preferred. */
  public Compressed compress(final String diff, final String context) {
    final List<String> lines = Text.lines(diff);
    if (lines.size() < MIN_LINES) {
      return Compressed.unchanged(diff);
    }
    final List<String> output = new ArrayList<>();
    final List<DiffFile> files = parse(lines, output);
    if (files.isEmpty()) {
      return Compressed.unchanged(diff);
    }
    if (files.size() > MAX_FILES) {
      files.sort(
          Comparator.comparingInt((final DiffFile file) -> file.additions() + file.deletions())
              .reversed());
      files.subList(MAX_FILES, files.size()).clear();
    }
    final List<String> words = contextWords(context);
    int omitted = 0;
    for (final DiffFile file : files) {
      final List<DiffHunk> kept = select(file.hunks(), words);
      omitted += file.hunks().size() - kept.size();
      file.render(kept.stream().flatMap(hunk -> hunk.withLessContext().stream()).toList(), output);
    }
    output.add(
        "[%d files changed, +%d -%d lines%s]"
            .formatted(
                files.size(),
                files.stream().mapToInt(DiffFile::additions).sum(),
                files.stream().mapToInt(DiffFile::deletions).sum(),
                omitted > 0 ? ", " + omitted + " hunks omitted" : ""));
    final String text = String.join("\n", output);
    if (!withMarker || output.size() >= lines.size() * MAX_RATIO_FOR_MARKER) {
      return Compressed.unchanged(text);
    }
    final String key = Text.retrievalKey(diff);
    final String marker =
        "\n[%d lines compressed to %d. Retrieve full diff: hash=%s]"
            .formatted(lines.size(), output.size(), key);
    return new Compressed(text + marker, Optional.of(key));
  }

  private static List<DiffFile> parse(final List<String> lines, final List<String> preamble) {
    final List<DiffFile> files = new ArrayList<>();
    for (final String line : lines) {
      if (DiffFile.isHeader(line)) {
        files.add(new DiffFile(line));
      } else if (files.isEmpty()) {
        preamble.add(line);
      } else {
        files.getLast().add(line);
      }
    }
    return files;
  }

  private static List<String> contextWords(final String context) {
    final String lower = context.toLowerCase(Locale.ROOT);
    final List<String> words = new ArrayList<>(Text.words(lower));
    words.removeIf(word -> Text.byteLength(word) <= 2);
    words.addAll(Text.cjkPairs(lower));
    return words;
  }

  /** Keeps the first and last hunks, and those with the best scores among the others. */
  private static List<DiffHunk> select(final List<DiffHunk> hunks, final List<String> words) {
    if (hunks.size() <= MAX_HUNKS) {
      return hunks;
    }
    final Map<DiffHunk, Double> scores = new IdentityHashMap<>();
    hunks.forEach(hunk -> scores.put(hunk, score(hunk, words)));
    final Collection<DiffHunk> best =
        hunks.subList(1, hunks.size() - 1).stream()
            .sorted(Comparator.comparing(scores::get, Comparator.reverseOrder()))
            .limit(MAX_HUNKS - 2)
            .toList();
    final List<DiffHunk> selected = new ArrayList<>();
    selected.add(hunks.getFirst());
    selected.addAll(best);
    selected.add(hunks.getLast());
    selected.sort(Comparator.comparingLong(DiffHunk::newStart));
    return selected;
  }

  private static double score(final DiffHunk hunk, final List<String> words) {
    final int changes = DiffFile.additions(hunk) + DiffFile.deletions(hunk);
    final String content = String.join("\n", hunk.lines()).toLowerCase(Locale.ROOT);
    double score = Math.min(changes * CHANGE_SCORE, MAX_CHANGE_SCORE);
    for (final String word : words) {
      if (content.contains(word)) {
        score += CONTEXT_WORD_SCORE;
      }
    }
    if (PRIORITY.matcher(content).find()) {
      score += PRIORITY_SCORE;
    }
    return Math.min(score, 1);
  }
}
