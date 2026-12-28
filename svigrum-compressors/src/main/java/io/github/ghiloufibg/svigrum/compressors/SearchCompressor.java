// Ported from Headroom 0.46.0: crates/headroom-core/src/transforms/search_compressor.rs
// Copyright 2025 Headroom Contributors. Licensed under the Apache License, Version 2.0.
package io.github.ghiloufibg.svigrum.compressors;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.NavigableSet;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.IntStream;

/** Keeps the most relevant matches of each file in grep-like output. */
public final class SearchCompressor {
  private static final int MAX_FILES = 15;
  private static final int MIN_KEPT = 5;
  private static final int MAX_KEPT = 30;
  private static final int MAX_KEPT_PER_FILE = 5;
  private static final int MIN_MATCHES_FOR_MARKER = 10;
  private static final double MAX_RATIO_FOR_MARKER = 0.8;
  private static final float CONTEXT_WORD_SCORE = 0.3f;
  private static final KeywordMatcher<Importance> IMPORTANT = important();
  private static final KeywordMatcher<Importance> WARNING =
      new KeywordMatcher<>(Map.of(Importance.WARNING, List.of("warn", "warning")), true);

  private final boolean grouped;
  private final boolean withMarker;

  private enum Importance {
    ERROR(0.5f),
    WARNING(0.4f),
    NOTE(0.3f);

    private final float score;

    Importance(final float score) {
      this.score = score;
    }
  }

  /** The matches of one file. {@code order} is the position of the file in the output. */
  private record FileMatches(int order, List<SearchMatch> matches, List<Float> scores) {
    float score() {
      float sum = 0;
      for (final float score : scores) {
        sum += score;
      }
      return sum;
    }
  }

  /**
   * {@code grouped} writes each file name once. {@code withMarker} allows markers through which the
   * model can retrieve the original.
   */
  public SearchCompressor(final boolean grouped, final boolean withMarker) {
    this.grouped = grouped;
    this.withMarker = withMarker;
  }

  private static KeywordMatcher<Importance> important() {
    final Map<Importance, List<String>> words = new EnumMap<>(Importance.class);
    words.put(
        Importance.ERROR,
        List.of(
            "error",
            "exception",
            "fail",
            "failed",
            "failure",
            "fatal",
            "critical",
            "crash",
            "panic",
            "abort",
            "timeout",
            "denied",
            "rejected"));
    words.put(
        Importance.NOTE,
        List.of("important", "note", "todo", "fixme", "hack", "xxx", "bug", "fix"));
    return new KeywordMatcher<>(words, true);
  }

  /** {@code context} is what the user asked for: matches that contain its words are preferred. */
  public Compressed compress(final String output, final String context, final double bias) {
    final Map<String, FileMatches> files = parse(output, contextWords(context));
    if (files.isEmpty()) {
      return Compressed.unchanged(output);
    }
    final Map<Integer, List<SearchMatch>> kept = select(files.values(), bias);
    final String text = render(files, kept);
    final int total = files.values().stream().mapToInt(file -> file.matches().size()).sum();
    final double ratio = (double) Text.byteLength(text) / Text.byteLength(output);
    if (!withMarker || total < MIN_MATCHES_FOR_MARKER || ratio >= MAX_RATIO_FOR_MARKER) {
      return Compressed.unchanged(text);
    }
    final String key = Text.retrievalKey(output);
    final String marker =
        "\n[%d matches compressed to %d. Retrieve more: hash=%s]"
            .formatted(total, kept.values().stream().mapToInt(List::size).sum(), key);
    return new Compressed(text + marker, Optional.of(key));
  }

  private static Set<String> contextWords(final String context) {
    final String lower = lowerAscii(context);
    final Set<String> words = new HashSet<>(Text.cjkPairs(lower));
    Text.words(lower).stream()
        .filter(word -> word.codePointCount(0, word.length()) > 2)
        .forEach(words::add);
    return words;
  }

  private static String lowerAscii(final String text) {
    final boolean ascii = text.chars().allMatch(c -> c < 0x80);
    if (ascii) {
      return text.toLowerCase(Locale.ROOT);
    }
    final StringBuilder lower = new StringBuilder(text.length());
    text.chars().forEach(c -> lower.append((char) (c >= 'A' && c <= 'Z' ? c + 32 : c)));
    return lower.toString();
  }

  private static Map<String, FileMatches> parse(final String output, final Set<String> context) {
    final Map<String, FileMatches> files = new LinkedHashMap<>();
    for (final String line : Text.lines(output)) {
      final Optional<SearchMatch> parsed = SearchMatch.parse(line);
      if (parsed.isPresent()) {
        final SearchMatch match = parsed.get();
        final int order = files.size();
        final FileMatches file =
            files.computeIfAbsent(
                match.file(), name -> new FileMatches(order, new ArrayList<>(), new ArrayList<>()));
        file.matches().add(match);
        file.scores().add(score(match.content(), context));
      }
    }
    return files;
  }

  private static float score(final String content, final Set<String> context) {
    final String lower = lowerAscii(content);
    float score = 0;
    for (final String word : context) {
      if (lower.contains(word)) {
        score += CONTEXT_WORD_SCORE;
      }
    }
    final Importance important = IMPORTANT.firstWord(content);
    final Importance importance = important == null ? WARNING.firstWord(content) : important;
    return Math.min(score + (importance == null ? 0 : importance.score), 1f);
  }

  /** The kept matches by the order of their file. */
  private static Map<Integer, List<SearchMatch>> select(
      final Iterable<FileMatches> files, final double bias) {
    final List<FileMatches> best = new ArrayList<>();
    files.forEach(best::add);
    best.sort(Comparator.comparing(FileMatches::score, Comparator.reverseOrder()));
    final List<FileMatches> considered = best.subList(0, Math.min(MAX_FILES, best.size()));
    final List<String> lines =
        considered.stream()
            .flatMap(file -> file.matches().stream())
            .map(SearchMatch::line)
            .toList();
    int available = AdaptiveSizer.optimalCount(lines, bias, MIN_KEPT, MAX_KEPT);
    final Map<Integer, List<SearchMatch>> kept = new TreeMap<>();
    for (final FileMatches file : considered) {
      if (available > 0) {
        final List<SearchMatch> chosen = choose(file, Math.min(MAX_KEPT_PER_FILE, available));
        kept.put(file.order(), chosen);
        available -= chosen.size();
      }
    }
    return kept;
  }

  /** The first and last matches, then those with the best scores, without duplicates. */
  private static List<SearchMatch> choose(final FileMatches file, final int limit) {
    record Identity(Object number, String content) {}
    final List<SearchMatch> matches = file.matches();
    final List<Integer> candidates = new ArrayList<>(List.of(0, matches.size() - 1));
    IntStream.range(0, matches.size())
        .boxed()
        .sorted(
            Comparator.comparing(file.scores()::get, Comparator.<Float>reverseOrder())
                .thenComparing(i -> matches.get(i).number()))
        .forEach(candidates::add);
    final Set<Identity> seen = new HashSet<>();
    final NavigableSet<Integer> chosen = new TreeSet<>();
    for (final int i : candidates) {
      final SearchMatch match = matches.get(i);
      if (chosen.size() < limit && seen.add(new Identity(match.number(), match.content()))) {
        chosen.add(i);
      }
    }
    return chosen.stream().map(matches::get).toList();
  }

  private String render(
      final Map<String, FileMatches> files, final Map<Integer, List<SearchMatch>> kept) {
    final List<String> output = new ArrayList<>();
    files.forEach(
        (name, file) -> {
          final List<SearchMatch> matches = kept.get(file.order());
          if (matches == null) {
            return;
          }
          if (grouped) {
            if (!output.isEmpty()) {
              output.add("");
            }
            output.add(name);
          }
          matches.forEach(match -> output.add(grouped ? match.withoutFile() : match.line()));
          final int omitted = file.matches().size() - matches.size();
          if (omitted > 0) {
            output.add(
                "[... and " + omitted + " more matches" + (grouped ? "]" : " in " + name + "]"));
          }
        });
    return String.join("\n", output);
  }
}
