// Ported from Headroom 0.46.0: crates/headroom-core/src/transforms/text_crusher/crusher.rs
// Copyright 2025 Headroom Contributors. Licensed under the Apache License, Version 2.0.
package io.github.ghiloufibg.svigrum.compressors;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.NavigableSet;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.IntStream;

/** Keeps the most relevant sentences of a prose text, word for word and in their order. */
public final class TextCrusher {
  private static final int MIN_SENTENCES = 6;
  private static final double RELEVANCE_WEIGHT = 2;
  private static final double SALIENCE_WEIGHT = 1.5;
  private static final int SHORT_SENTENCE = 12;
  private static final double SHORT_SENTENCE_FACTOR = 0.25;
  private static final double DUPLICATE_SHARE = 0.85;
  private static final int SHINGLE = 3;
  private static final Set<String> KEYWORDS =
      Set.of(
          "error",
          "exception",
          "failed",
          "failure",
          "fail",
          "warning",
          "traceback",
          "assert",
          "todo",
          "fixme");

  private TextCrusher() {}

  /**
   * Keeps about {@code ratio} of the text. {@code context} is what the user asked for. Chinese,
   * Japanese and Korean texts are not changed, because splitting them needs a dictionary.
   */
  public static String compress(final String text, final String context, final double ratio) {
    final List<String> sentences =
        text.codePoints().anyMatch(TextCrusher::needsDictionary) ? List.of() : sentences(text);
    if (sentences.size() < MIN_SENTENCES) {
      return text;
    }
    final int total = sentences.stream().mapToInt(Text::byteLength).sum();
    final int wanted = Math.max(1, (int) (total * Math.clamp(ratio, 0.05, 1.0)));
    final List<Double> scores = scores(sentences, context);
    final List<Integer> best =
        IntStream.range(0, sentences.size())
            .boxed()
            .sorted(Comparator.comparing(scores::get, Comparator.reverseOrder()))
            .toList();
    final NavigableSet<Integer> kept = new TreeSet<>();
    final Set<List<String>> seen = new HashSet<>();
    int length = 0;
    for (final int i : best) {
      if (length >= wanted) {
        break;
      }
      final Set<List<String>> shingles = shingles(words(sentences.get(i)));
      final long repeated = shingles.stream().filter(seen::contains).count();
      if (shingles.isEmpty() || (double) repeated / shingles.size() < DUPLICATE_SHARE) {
        kept.add(i);
        seen.addAll(shingles);
        length += Text.byteLength(sentences.get(i));
      }
    }
    return String.join("\n", kept.stream().map(sentences::get).toList());
  }

  private static boolean needsDictionary(final int c) {
    return Text.isCjk(c)
        || (c >= 0x3000 && c <= 0x303F)
        || (c >= 0xFF00 && c <= 0xFFEF)
        || (c >= 0x20000 && c <= 0x2FA1F);
  }

  private static List<String> sentences(final String text) {
    final List<String> sentences = new ArrayList<>();
    for (final String line : Text.lines(text)) {
      final String trimmed = Text.trim(line);
      int start = 0;
      for (int i = 1; i <= trimmed.length(); i++) {
        final boolean end =
            i == trimmed.length()
                || (Text.isSpace(trimmed.charAt(i)) && ".!?".indexOf(trimmed.charAt(i - 1)) >= 0);
        if (end) {
          sentences.add(Text.trim(trimmed.substring(start, i)));
          start = i;
        }
      }
    }
    return sentences;
  }

  private static List<Double> scores(final List<String> sentences, final String context) {
    final List<Double> relevance = Relevance.ofAll(sentences, context);
    final List<Double> scores = new ArrayList<>(sentences.size());
    for (int i = 0; i < sentences.size(); i++) {
      final String sentence = sentences.get(i);
      final List<String> words = Text.words(sentence);
      final long salient = words.stream().filter(TextCrusher::isSalient).count();
      final double score =
          (i + 1.0) / sentences.size()
              + RELEVANCE_WEIGHT * relevance.get(i)
              + SALIENCE_WEIGHT * (salient / (words.size() + 1.0));
      final boolean isShort = Text.byteLength(sentence) < SHORT_SENTENCE;
      scores.add(isShort ? score * SHORT_SENTENCE_FACTOR : score);
    }
    return scores;
  }

  /** Whether a word looks like a number, a keyword, an acronym or a qualified name. */
  private static boolean isSalient(final String word) {
    if (word.chars().anyMatch(Text::isDigit) || KEYWORDS.contains(bare(word))) {
      return true;
    }
    final int[] letters = word.codePoints().filter(Character::isAlphabetic).toArray();
    if (letters.length >= 2 && IntStream.of(letters).allMatch(Character::isUpperCase)) {
      return true;
    }
    final int dot = word.indexOf('.');
    return dot > 0
        && dot + 1 < word.length()
        && startsName(word.codePointAt(0))
        && startsName(word.codePointAt(dot + 1));
  }

  private static boolean startsName(final int c) {
    return Character.isAlphabetic(c) || c == '_';
  }

  private static String bare(final String word) {
    final int[] characters = word.codePoints().toArray();
    int start = 0;
    int end = characters.length;
    while (start < end && !isAlphanumeric(characters[start])) {
      start++;
    }
    while (end > start && !isAlphanumeric(characters[end - 1])) {
      end--;
    }
    return new String(characters, start, end - start).toLowerCase(Locale.ROOT);
  }

  private static boolean isAlphanumeric(final int c) {
    final int type = Character.getType(c);
    return Character.isAlphabetic(c)
        || type == Character.DECIMAL_DIGIT_NUMBER
        || type == Character.LETTER_NUMBER
        || type == Character.OTHER_NUMBER;
  }

  private static List<String> words(final String text) {
    final StringBuilder separated = new StringBuilder();
    text.codePoints()
        .forEach(
            c ->
                separated.append(
                    isAlphanumeric(c) || c == '_'
                        ? Character.toString(c).toLowerCase(Locale.ROOT)
                        : " "));
    return Text.words(separated.toString());
  }

  /** Every run of three words, or of any length when there are fewer. */
  private static Set<List<String>> shingles(final List<String> words) {
    final Set<List<String>> shingles = new HashSet<>();
    final int smallest = words.size() < SHINGLE ? 1 : SHINGLE;
    for (int size = smallest; size <= Math.min(SHINGLE, words.size()); size++) {
      for (int i = 0; i + size <= words.size(); i++) {
        shingles.add(List.copyOf(words.subList(i, i + size)));
      }
    }
    return shingles;
  }
}
