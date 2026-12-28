// Ported from Headroom 0.46.0: crates/headroom-core/src/transforms/adaptive_sizer.rs
// Copyright 2025 Headroom Contributors. Licensed under the Apache License, Version 2.0.
package io.github.ghiloufibg.svigrum.compressors;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.OptionalInt;
import java.util.Set;

/** Estimates how many items of a list are enough to represent it. */
final class AdaptiveSizer {
  private static final int KEEP_ALL_BELOW = 8;
  private static final int FEW_DISTINCT = 3;
  private static final int SAME_ITEM_BITS = 3;
  private static final double DIVERSE = 0.7;
  private static final double KEPT_AT_LEAST = 0.3;
  private static final double FLAT_CURVE = 0.05;
  private static final double RATIO_TOLERANCE = 0.15;
  private static final double GROWTH = 1.2;
  private static final int SMALLEST_CHECKED = 200;
  private static final int GRAM = 4;

  private AdaptiveSizer() {}

  static int optimalCount(
      final List<String> items, final double bias, final int minimum, final int maximum) {
    final int total = items.size();
    if (total <= KEEP_ALL_BELOW) {
      return total;
    }
    final int distinct = countDistinct(items);
    if (distinct <= FEW_DISTINCT) {
      return Math.min(Math.max(minimum, distinct), maximum);
    }
    final double diversity = (double) distinct / total;
    final int diverseFloor =
        Math.max(minimum, (int) (total * (KEPT_AT_LEAST + DIVERSE * diversity)));
    final OptionalInt curveKnee = knee(distinctPairs(items));
    final int knee =
        curveKnee.isEmpty()
            ? diverseFloor
            : diversity > DIVERSE
                ? Math.max(curveKnee.getAsInt(), diverseFloor)
                : curveKnee.getAsInt();
    final int biased = Math.min(Math.max(minimum, (int) (knee * bias)), maximum);
    return Math.max(minimum, Math.min(checkWithCompression(items, biased, maximum), maximum));
  }

  /** The point after which new items add little, or nothing when the curve has no such point. */
  static OptionalInt knee(final List<Integer> curve) {
    final int size = curve.size();
    if (size < 3) {
      return OptionalInt.empty();
    }
    final double first = curve.getFirst();
    final double height = curve.getLast() - first;
    if (Math.abs(height) < Math.ulp(1.0)) {
      return OptionalInt.of(1);
    }
    double best = -1;
    int index = 0;
    for (int i = 0; i < size; i++) {
      final double gain = (curve.get(i) - first) / height - (double) i / (size - 1);
      if (gain > best) {
        best = gain;
        index = i;
      }
    }
    return best < FLAT_CURVE ? OptionalInt.empty() : OptionalInt.of(index + 1);
  }

  /** For each item, how many distinct word pairs were seen up to it. */
  private static List<Integer> distinctPairs(final List<String> items) {
    record Pair(String first, String second) {}
    final Set<Pair> seen = new HashSet<>();
    final List<Integer> curve = new ArrayList<>(items.size());
    for (final String item : items) {
      final List<String> words = Text.words(item.toLowerCase(Locale.ROOT));
      if (words.size() == 1 && isCjkWord(words.getFirst())) {
        final List<String> characters =
            words.getFirst().codePoints().mapToObj(Character::toString).toList();
        for (int i = 0; i + 1 < characters.size(); i++) {
          seen.add(new Pair(characters.get(i), characters.get(i + 1)));
        }
      } else if (words.size() < 2) {
        seen.add(new Pair(words.isEmpty() ? "" : words.getFirst(), ""));
      }
      for (int i = 0; i + 1 < words.size(); i++) {
        seen.add(new Pair(words.get(i), words.get(i + 1)));
      }
      curve.add(seen.size());
    }
    return curve;
  }

  private static boolean isCjkWord(final String word) {
    return word.codePointCount(0, word.length()) >= 2 && word.codePoints().anyMatch(Text::isCjk);
  }

  private static int countDistinct(final List<String> items) {
    final Map<String, Long> gramHashes = new HashMap<>();
    final List<Long> clusters = new ArrayList<>();
    for (final String item : items) {
      final long fingerprint = fingerprint(item, gramHashes);
      if (clusters.stream().noneMatch(c -> Long.bitCount(c ^ fingerprint) <= SAME_ITEM_BITS)) {
        clusters.add(fingerprint);
      }
    }
    return clusters.size();
  }

  /** A hash that differs in few bits for similar texts. */
  private static long fingerprint(final String text, final Map<String, Long> gramHashes) {
    final int[] characters = text.toLowerCase(Locale.ROOT).codePoints().toArray();
    final int grams = Math.max(1, characters.length - GRAM + 1);
    final int[] votes = new int[Long.SIZE];
    for (int i = 0; i < grams; i++) {
      final String gram = new String(characters, i, Math.min(GRAM, characters.length - i));
      final long hash =
          gramHashes.computeIfAbsent(gram, key -> ByteBuffer.wrap(Text.md5(key)).getLong());
      for (int bit = 0; bit < Long.SIZE; bit++) {
        votes[bit] += (hash >>> bit & 1) == 1 ? 1 : -1;
      }
    }
    long fingerprint = 0;
    for (int bit = 0; bit < Long.SIZE; bit++) {
      if (votes[bit] > 0) {
        fingerprint |= 1L << bit;
      }
    }
    return fingerprint;
  }

  /** Keeps a few more items when the chosen ones compress much better or worse than all of them. */
  private static int checkWithCompression(
      final List<String> items, final int count, final int maximum) {
    if (count >= items.size() || count >= maximum) {
      return count;
    }
    final byte[] all = String.join("\n", items).getBytes(StandardCharsets.UTF_8);
    if (all.length < SMALLEST_CHECKED) {
      return count;
    }
    final byte[] chosen =
        String.join("\n", items.subList(0, count)).getBytes(StandardCharsets.UTF_8);
    return Math.abs(compressionRatio(all) - compressionRatio(chosen)) > RATIO_TOLERANCE
        ? Math.min((int) (count * GROWTH), maximum)
        : count;
  }

  private static double compressionRatio(final byte[] bytes) {
    return bytes.length == 0 ? 1 : (double) DeflateSize.of(bytes) / bytes.length;
  }
}
