// Ported from Headroom 0.46.0: headroom/transforms/kompress_compressor.py
// Copyright 2025 Headroom Contributors. Licensed under the Apache License, Version 2.0.
package io.github.ghiloufibg.svigrum.kompress;

import io.github.ghiloufibg.svigrum.compressors.Crushed;
import io.github.ghiloufibg.svigrum.core.SvigrumCompressionException;
import io.github.ghiloufibg.svigrum.transforms.ModelTokens;
import io.github.ghiloufibg.svigrum.transforms.PythonText;
import io.github.ghiloufibg.svigrum.transforms.TokenCounter;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Collections;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/** Shortens prose by leaving out the words that a model finds unimportant. */
final class Kompress implements AutoCloseable {
  /** Rates each token of a text between 0 and 1. */
  @FunctionalInterface
  interface Scorer extends AutoCloseable {
    float[] scores(long... tokens);

    @Override
    default void close() {}
  }

  private static final int MIN_WORDS = 64;
  private static final int MAX_TOKENS = 512;
  private static final int CHUNK_WORDS = 350;
  private static final float THRESHOLD = 0.5f;
  private static final int MIN_COLUMNS = 3;
  private static final int MIN_ROWS = 3;
  private static final int KEY_LENGTH = 24;
  private static final Duration MAX_WAIT = Duration.ofSeconds(3);
  private static final Duration MAX_PROBE = Duration.ofSeconds(5);
  private static final String PROBE =
      "Headroom probes model latency at startup so a degraded runtime is detected before live"
          + " traffic depends on it.";
  private static final int PROBE_REPETITIONS = 7;

  private static final String WORD = "[\\p{L}\\p{N}_]";
  private static final String EDGE =
      "(?:(?<=" + WORD + ")(?!" + WORD + ")|(?<!" + WORD + ")(?=" + WORD + "))";

  /** Words that an agent cannot guess, or that turn the meaning of a sentence around. */
  private static final Pattern MUST_KEEP =
      Pattern.compile(
          EDGE
              + "0x[0-9A-Fa-f]+"
              + EDGE
              + "|(?<![\\p{L}\\p{N}_.])\\p{Nd}+(?:\\.\\p{Nd}+)?(?![\\p{L}\\p{N}_.])"
              + "|[A-Z_]{2,}"
              + "|[a-z_][a-z0-9_]*\\.[a-z0-9_]+"
              + "|/[a-z0-9/._-]{2,}"
              + "|\\.[a-z]{2,4}"
              + EDGE
              + "|--?[a-z][\\p{L}\\p{N}_-]*"
              + "|"
              + EDGE
              + "[A-Z][a-z]+[A-Z]"
              + "|(?iu:"
              + EDGE
              + "(?:not|never|none|cannot|can't|don't|doesn't|didn't|won't|shouldn't|mustn't|isn't"
              + "|aren't|avoid|refuse|prohibited|forbidden|disallow|unless|except|without|must"
              + "|should|shall|required|always|only|mandatory|and|or|nor|xor)"
              + EDGE
              + ")");

  private static final Pattern COLUMN_GAP = PythonText.regex("\\s{2,}");

  private final WordTokenizer tokenizer;
  private final Scorer scorer;
  private final TokenCounter tokens = ModelTokens.of("gpt-4");

  /** A second inference at the same time would only slow both down. */
  private final Semaphore slot = new Semaphore(1);

  Kompress(final WordTokenizer tokenizer, final Scorer scorer) {
    this.tokenizer = tokenizer;
    this.scorer = scorer;
  }

  /** Fails if this machine is so slow that agents would have to wait for the model. */
  Kompress probed() {
    final List<String> words =
        PythonText.words(String.join(" ", Collections.nCopies(PROBE_REPETITIONS, PROBE)));
    final long start = System.nanoTime();
    scorer.scores(tokenizer.encode(words, MAX_TOKENS).tokens());
    final Duration time = Duration.ofNanos(System.nanoTime() - start);
    if (time.compareTo(MAX_PROBE) > 0) {
      throw new SvigrumCompressionException(
          "it needs " + time.toSeconds() + " s for a short text on this machine");
    }
    return this;
  }

  private record Words(List<String> words, List<Integer> lines) {
    static Words of(final String text) {
      final List<String> words = new ArrayList<>();
      final List<Integer> lines = new ArrayList<>();
      int number = 0;
      for (final String line : PythonText.lines(text)) {
        final List<String> found = PythonText.words(line);
        words.addAll(found);
        lines.addAll(Collections.nCopies(found.size(), number));
        number++;
      }
      return new Words(words, lines);
    }

    /** The chosen words, with a line break wherever the text had one between them. */
    String join(final BitSet kept) {
      final StringBuilder text = new StringBuilder();
      int line = 0;
      for (int i = kept.nextSetBit(0); i >= 0; i = kept.nextSetBit(i + 1)) {
        if (!text.isEmpty()) {
          text.append(lines.get(i) == line ? ' ' : '\n');
        }
        text.append(words.get(i));
        line = lines.get(i);
      }
      return text.toString();
    }
  }

  /** Short texts are often instructions, and the marker would take more than is saved. */
  static boolean isShort(final String text) {
    return PythonText.words(text).size() < MIN_WORDS;
  }

  /**
   * Returns nothing if the text stays as it is.
   *
   * @param original what a retrieval returns
   * @param budget how long this may take
   */
  Optional<Crushed> compress(final String text, final String original, final Duration budget) {
    final Words words = Words.of(text);
    final int count = words.words().size();
    final Optional<BitSet> chosen = choose(words.words(), System.nanoTime() + budget.toNanos());
    if (chosen.isEmpty()) {
      return Optional.empty();
    }
    final BitSet kept = chosen.get();
    final BitSet rows = tableRows(text);
    for (int i = 0; i < count; i++) {
      if (rows.get(words.lines().get(i))) {
        kept.set(i);
      }
    }
    if (kept.isEmpty()) {
      return Optional.empty();
    }
    final String key = key(original);
    final int lines = PythonText.lines(original).size();
    final String marked =
        "%s\n[%d words compressed to %d (from %d source %s). Original content preserved. Retrieve more: hash=%s]"
            .formatted(
                words.join(kept),
                count,
                kept.cardinality(),
                lines,
                lines == 1 ? "line" : "lines",
                key);
    return tokens.count(marked) < tokens.count(text)
        ? Optional.of(new Crushed(marked, Map.of(key, original)))
        : Optional.empty();
  }

  /** The words to keep, or nothing if there is not enough time to rate them all. */
  private Optional<BitSet> choose(final List<String> words, final long deadline) {
    final BitSet kept = new BitSet();
    int start = 0;
    while (start < words.size()) {
      if (System.nanoTime() >= deadline || Thread.currentThread().isInterrupted()) {
        return Optional.empty();
      }
      final List<String> chunk = words.subList(start, Math.min(start + CHUNK_WORDS, words.size()));
      final WordTokenizer.Encoded encoded = tokenizer.encode(chunk, MAX_TOKENS);
      final int complete = completeWords(encoded, chunk.size());
      if (complete == 0) {
        // The word alone is too long for the model.
        kept.set(start++);
        continue;
      }
      final Optional<float[]> scores = scores(encoded.tokens(), deadline);
      if (scores.isEmpty()) {
        return Optional.empty();
      }
      for (int i = 0; i < encoded.words().length; i++) {
        final int word = encoded.words()[i];
        if (word != WordTokenizer.NO_WORD && word < complete && scores.get()[i] > THRESHOLD) {
          kept.set(start + word);
        }
      }
      for (int i = 0; i < complete; i++) {
        if (MUST_KEEP.matcher(chunk.get(i)).find()) {
          kept.set(start + i);
        }
      }
      start += complete;
    }
    return Optional.of(kept);
  }

  private Optional<float[]> scores(final long[] encoded, final long deadline) {
    final long wait = Math.min(MAX_WAIT.toNanos(), deadline - System.nanoTime());
    try {
      if (!slot.tryAcquire(wait, TimeUnit.NANOSECONDS)) {
        return Optional.empty();
      }
    } catch (final InterruptedException e) {
      Thread.currentThread().interrupt();
      return Optional.empty();
    }
    try {
      return Optional.of(scorer.scores(encoded));
    } finally {
      slot.release();
    }
  }

  /** How many words the model sees completely: the last one may have been cut. */
  private static int completeWords(final WordTokenizer.Encoded encoded, final int count) {
    final int last = Arrays.stream(encoded.words()).max().orElse(WordTokenizer.NO_WORD);
    final boolean isCut = last + 1 < count || encoded.tokens().length >= MAX_TOKENS;
    return Math.max(0, isCut ? last : last + 1);
  }

  /** The lines of tables with aligned columns, which would be misread if fields were missing. */
  private static BitSet tableRows(final String text) {
    final List<Integer> columns =
        PythonText.lines(text).stream()
            .map(PythonText::strip)
            .map(line -> line.isEmpty() ? 0 : COLUMN_GAP.split(line, -1).length)
            .toList();
    final BitSet rows = new BitSet();
    int start = 0;
    for (int i = 1; i <= columns.size(); i++) {
      if (i == columns.size() || !columns.get(i).equals(columns.get(start))) {
        if (columns.get(start) >= MIN_COLUMNS && i - start >= MIN_ROWS) {
          rows.set(start, i);
        }
        start = i;
      }
    }
    return rows;
  }

  private static String key(final String original) {
    try {
      final byte[] hash =
          MessageDigest.getInstance("SHA-256").digest(original.getBytes(StandardCharsets.UTF_8));
      return HexFormat.of().formatHex(hash).substring(0, KEY_LENGTH);
    } catch (final NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  @Override
  public void close() {
    scorer.close();
  }
}
