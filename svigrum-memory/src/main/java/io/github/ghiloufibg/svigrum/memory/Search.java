package io.github.ghiloufibg.svigrum.memory;

import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

/** Finds memories by their meaning, or by their words as long as there is no model for that. */
final class Search {
  private static final int REMEMBERED = 2000;
  private static final int MIN_WORD = 4;

  record Match(Memory memory, double score) {}

  private final Embedder embedder;

  /** Texts never change their meaning, and asking the model takes milliseconds. */
  private final Map<String, float[]> known =
      Collections.synchronizedMap(
          new LinkedHashMap<>(16, 0.75f, true) {
            private static final long serialVersionUID = 1L;

            @Override
            protected boolean removeEldestEntry(final Map.Entry<String, float[]> eldest) {
              return size() > REMEMBERED;
            }
          });

  Search(final Embedder embedder) {
    this.embedder = embedder;
  }

  /** The best match first. */
  List<Match> rank(final List<Memory> memories, final String query) {
    final Optional<float[]> wanted = meaning(query);
    return memories.stream()
        .map(
            memory ->
                new Match(
                    memory,
                    wanted
                        .flatMap(
                            vector -> meaning(memory.text()).map(other -> product(vector, other)))
                        .orElseGet(() -> commonWords(query, memory.text()))))
        .sorted(Comparator.comparingDouble(Match::score).reversed())
        .toList();
  }

  private Optional<float[]> meaning(final String text) {
    final float[] before = known.get(text);
    if (before != null) {
      return Optional.of(before);
    }
    final Optional<float[]> vector = embedder.embed(text);
    vector.ifPresent(value -> known.put(text, value));
    return vector;
  }

  private static double product(final float[] left, final float... right) {
    double sum = 0;
    for (int i = 0; i < left.length; i++) {
      sum += left[i] * right[i];
    }
    return sum;
  }

  /** The share of the words that the shorter text has in common with the longer one. */
  static double commonWords(final String left, final String right) {
    final Set<String> first = words(left);
    final Set<String> second = words(right);
    final int smaller = Math.min(first.size(), second.size());
    first.retainAll(second);
    return smaller == 0 ? 0 : (double) first.size() / smaller;
  }

  private static Set<String> words(final String text) {
    return Arrays.stream(text.toLowerCase(Locale.ROOT).split("[^\\p{L}\\p{N}_]+"))
        .filter(word -> word.length() >= MIN_WORD)
        .collect(Collectors.toCollection(HashSet::new));
  }
}
