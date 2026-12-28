// Ported from Headroom 0.46.0:
// headroom/transforms/relevance_split.py, headroom/relevance/bm25.py
// Copyright 2025 Headroom Contributors. Licensed under the Apache License, Version 2.0.
package io.github.ghiloufibg.svigrum.transforms;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Splits an output into the parts that matter for a question and those that do not. */
final class RelevantParts {
  private static final int WINDOW = 8;
  private static final int MAX_CHARACTERS = 1200;
  private static final double MIN_SCORE = 0.25;
  private static final double SATURATION = 1.5;
  private static final double LENGTH_WEIGHT = 0.75;
  private static final double MAX_RAW_SCORE = 10;
  private static final int LONG_WORD = 8;
  private static final double LONG_WORD_SCORE = 0.3;
  private static final double SAME = 5e-10;
  private static final Pattern WORD =
      PythonText.regex(
          "[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}"
              + "|\\b\\d{4,}\\b|[a-z0-9_]+");

  private RelevantParts() {}

  record Part(boolean isRelevant, String text) {}

  /** Returns a single relevant part when there is nothing to tell apart. */
  static List<Part> split(final String content, final String question) {
    final List<String> segments = segments(content);
    if (PythonText.isBlank(question) || segments.size() < 2) {
      return List.of(new Part(true, content));
    }
    final List<Double> scores = scores(segments, question);
    final double limit = limit(scores);
    final List<Part> parts = new ArrayList<>();
    for (int i = 0; i < segments.size(); i++) {
      final boolean relevant = scores.get(i) >= limit;
      if (!parts.isEmpty() && parts.getLast().isRelevant() == relevant) {
        parts.add(new Part(relevant, parts.removeLast().text() + segments.get(i)));
      } else {
        parts.add(new Part(relevant, segments.get(i)));
      }
    }
    return parts;
  }

  /** Groups lines; lines that are indented stay with the ones before them. */
  static List<String> segments(final String content) {
    final List<String> lines = PythonText.linesWithEnds(content);
    if (lines.size() <= 1) {
      return content.isEmpty() ? List.of() : List.of(content);
    }
    final List<String> segments = new ArrayList<>();
    final StringBuilder segment = new StringBuilder();
    int characters = 0;
    int count = 0;
    for (final String line : lines) {
      final int length = PythonText.length(line);
      final boolean fits =
          (count < WINDOW || line.startsWith(" ") || line.startsWith("\t"))
              && characters + length <= MAX_CHARACTERS;
      if (count > 0 && !fits) {
        segments.add(segment.toString());
        segment.setLength(0);
        count = 0;
        characters = 0;
      }
      segment.append(line);
      count++;
      characters += length;
      if (PythonText.isBlank(line)) {
        segments.add(segment.toString());
        segment.setLength(0);
        count = 0;
        characters = 0;
      }
    }
    if (count > 0) {
      segments.add(segment.toString());
    }
    return segments;
  }

  /** The score that separates the two groups best, but never less than a fixed minimum. */
  private static double limit(final List<Double> scores) {
    final List<Double> sorted = scores.stream().sorted().toList();
    if (sorted.getLast() - sorted.getFirst() < SAME) {
      return MIN_SCORE;
    }
    final double total = sorted.stream().mapToDouble(Double::doubleValue).reduce(0, Double::sum);
    double best = sorted.getFirst();
    double bestVariance = -1;
    double sum = 0;
    for (int i = 1; i < sorted.size(); i++) {
      sum += sorted.get(i - 1);
      final double left = i;
      final double right = sorted.size() - i;
      final double distance = sum / left - (total - sum) / right;
      final double variance = left * right * (distance * distance);
      if (variance > bestVariance) {
        bestVariance = variance;
        best = (sorted.get(i - 1) + sorted.get(i)) / 2;
      }
    }
    return Math.max(best, MIN_SCORE);
  }

  private static List<Double> scores(final List<String> texts, final String question) {
    final Map<String, Integer> asked = frequencies(words(question));
    if (asked.isEmpty()) {
      return texts.stream().map(text -> 0.0).toList();
    }
    final Map<String, Integer> usedBy = new LinkedHashMap<>();
    final List<List<String>> documents = texts.stream().map(RelevantParts::words).toList();
    for (final List<String> document : documents) {
      final Set<String> found = new HashSet<>(document);
      found.retainAll(asked.keySet());
      found.forEach(word -> usedBy.merge(word, 1, Integer::sum));
    }
    final double average =
        (double) documents.stream().mapToLong(List::size).sum() / Math.max(texts.size(), 1);
    return documents.stream()
        .map(document -> score(document, asked, usedBy, texts.size(), average))
        .toList();
  }

  private static double score(
      final List<String> document,
      final Map<String, Integer> asked,
      final Map<String, Integer> usedBy,
      final int documents,
      final double average) {
    final Map<String, Integer> found = frequencies(document);
    double score = 0;
    boolean longWord = false;
    for (final Map.Entry<String, Integer> word : asked.entrySet()) {
      final Integer count = found.get(word.getKey());
      if (count == null) {
        continue;
      }
      final int users = usedBy.get(word.getKey());
      final double rarity = Math.log((documents - users + 0.5) / (users + 0.5) + 1.0);
      final double weight =
          count + SATURATION * (1 - LENGTH_WEIGHT + LENGTH_WEIGHT * document.size() / average);
      score += rarity * (count * (SATURATION + 1)) / weight * word.getValue();
      longWord |= PythonText.length(word.getKey()) >= LONG_WORD;
    }
    final double normalized = Math.min(1.0, score / MAX_RAW_SCORE);
    return longWord ? Math.min(1.0, normalized + LONG_WORD_SCORE) : normalized;
  }

  private static Map<String, Integer> frequencies(final List<String> words) {
    final Map<String, Integer> counts = new LinkedHashMap<>();
    words.forEach(word -> counts.merge(word, 1, Integer::sum));
    return counts;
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
