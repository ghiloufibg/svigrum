// Ported from Headroom 0.46.0: crates/headroom-core/src/relevance/{bm25,hybrid}.rs
// Copyright 2025 Headroom Contributors. Licensed under the Apache License, Version 2.0.
package io.github.ghiloufibg.svigrum.compressors;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Scores texts from 0 to 1 by the words they share with a query, following BM25. */
final class Relevance {
  private static final double SATURATION = 1.5;
  private static final double LENGTH_WEIGHT = 0.75;
  private static final double MAX_RAW_SCORE = 10;
  private static final double RARITY = Math.log(2);
  private static final int LONG_WORD = 8;
  private static final double LONG_WORD_SCORE = 0.3;
  private static final double ONE_WORD_SCORE = 0.3;
  private static final double MORE_WORDS_SCORE = 0.2;
  private static final Match NO_MATCH = new Match(0, 0);
  private static final Pattern WORD =
      Pattern.compile(
          "[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}"
              + "|\\b\\d{4,}\\b|[a-zA-Z0-9_]+",
          Pattern.UNICODE_CHARACTER_CLASS);

  private Relevance() {}

  /** Scores each text, taking into account how long it is compared to the others. */
  static List<Double> ofAll(final List<String> texts, final String query) {
    return matches(texts, query).stream().map(Match::score).toList();
  }

  /** Like {@link #ofAll}, but a single shared word is enough for a score that counts. */
  static List<Double> boosted(final List<String> texts, final String query) {
    return matches(texts, query).stream()
        .map(
            match ->
                switch (match.words()) {
                  case 0 -> match.score();
                  case 1 -> Math.max(match.score(), ONE_WORD_SCORE);
                  default ->
                      Math.min(Math.max(match.score(), ONE_WORD_SCORE) + MORE_WORDS_SCORE, 1);
                })
        .toList();
  }

  private record Match(double score, int words) {}

  private static List<Match> matches(final List<String> texts, final String query) {
    final SortedMap<String, Integer> queried = frequencies(words(query));
    if (queried.isEmpty()) {
      return Collections.nCopies(texts.size(), NO_MATCH);
    }
    final List<List<String>> documents = texts.stream().map(Relevance::words).toList();
    final long total = documents.stream().mapToLong(List::size).sum();
    final double average = (double) total / Math.max(1, texts.size());
    return documents.stream().map(document -> score(document, queried, average)).toList();
  }

  private static Match score(
      final List<String> document, final Map<String, Integer> queried, final double average) {
    if (document.isEmpty()) {
      return NO_MATCH;
    }
    final Map<String, Integer> found = frequencies(document);
    double raw = 0;
    boolean longWord = false;
    int matched = 0;
    for (final Map.Entry<String, Integer> word : queried.entrySet()) {
      final Integer count = found.get(word.getKey());
      if (count != null) {
        matched++;
        final double weight =
            count + SATURATION * (1 - LENGTH_WEIGHT + LENGTH_WEIGHT * document.size() / average);
        raw += RARITY * (count * (SATURATION + 1)) / weight * word.getValue();
        longWord |= Text.byteLength(word.getKey()) >= LONG_WORD;
      }
    }
    final double score = Math.min(raw / MAX_RAW_SCORE, 1);
    return new Match(longWord ? Math.min(score + LONG_WORD_SCORE, 1) : score, matched);
  }

  private static SortedMap<String, Integer> frequencies(final List<String> words) {
    final Map<String, Integer> counts = new HashMap<>();
    words.forEach(word -> counts.merge(word, 1, Integer::sum));
    return new TreeMap<>(counts);
  }

  private static List<String> words(final String text) {
    final List<String> words = new ArrayList<>();
    final Matcher matcher = WORD.matcher(text.toLowerCase(Locale.ROOT));
    while (matcher.find()) {
      words.add(matcher.group());
    }
    return words;
  }
}
