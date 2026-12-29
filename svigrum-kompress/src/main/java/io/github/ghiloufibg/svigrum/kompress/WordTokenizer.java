package io.github.ghiloufibg.svigrum.kompress;

import io.github.ghiloufibg.svigrum.core.SvigrumCompressionException;
import io.github.ghiloufibg.svigrum.core.json.Json;
import io.github.ghiloufibg.svigrum.core.json.JsonReader;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.text.Normalizer;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/** The tokenizer of ModernBERT, for texts that are already split into words. */
final class WordTokenizer {
  static final int NO_WORD = -1;

  /** For bytes that UTF-8 never uses, and in place of a token that was joined to another one. */
  private static final int NO_TOKEN = -1;

  /** Cuts a word into the pieces that are encoded on their own. */
  private static final Pattern PIECE =
      Pattern.compile(
          "'(?:s|t|re|ve|m|ll|d)|\\p{L}+|\\p{N}+|[^\\p{L}\\p{N}\\p{IsWhite_Space}]+"
              + "|\\p{IsWhite_Space}+");

  private record Merge(int rank, int token) {}

  private record Candidate(int left, int right, int rank, int first, int second) {}

  private static final Comparator<Candidate> BEST_FIRST =
      Comparator.comparingInt(Candidate::rank).thenComparingInt(Candidate::left);

  /**
   * The beginning of some words as the model reads it.
   *
   * @param words the word that each token belongs to, or {@link #NO_WORD}
   */
  @SuppressWarnings("ArrayRecordComponent")
  record Encoded(long[] tokens, int[] words) {}

  private final Map<String, Integer> added;
  private final Pattern addedToRaw;
  private final Pattern addedToNormalized;
  private final int[] bytes = new int[256];
  private final Map<Long, Merge> merges = new HashMap<>();
  private final int start;
  private final int end;

  /**
   * @param file a {@code tokenizer.json}
   */
  static WordTokenizer read(final Path file) {
    try {
      return new WordTokenizer((Json.Obj) JsonReader.read(Files.readString(file)));
    } catch (final IOException e) {
      throw new SvigrumCompressionException("Cannot read " + file + ": " + e, e);
    }
  }

  private WordTokenizer(final Json.Obj file) {
    final List<Json.Obj> tokens =
        file.list("added_tokens").stream()
            .map(Json.Obj.class::cast)
            // Words hold no spaces.
            .filter(token -> token.text("content").chars().noneMatch(c -> c == ' '))
            .toList();
    added =
        tokens.stream()
            .collect(
                Collectors.toMap(token -> token.text("content"), token -> number(token, "id")));
    addedToRaw = anyOf(tokens, false);
    addedToNormalized = anyOf(tokens, true);
    start = added.get("[CLS]");
    end = added.get("[SEP]");
    final Json.Obj model = (Json.Obj) file.get("model");
    final Map<String, Integer> vocabulary = new HashMap<>();
    final Json.Obj ids = (Json.Obj) model.get("vocab");
    ids.members().keySet().forEach(token -> vocabulary.put(token, number(ids, token)));
    int unprintable = 256;
    for (int b = 0; b < bytes.length; b++) {
      bytes[b] =
          vocabulary.getOrDefault(
              String.valueOf((char) (isPrintable(b) ? b : unprintable++)), NO_TOKEN);
    }
    int rank = 0;
    for (final Json merge : model.list("merges")) {
      final String pair = ((Json.Str) merge).value();
      final int space = pair.indexOf(' ');
      final String left = pair.substring(0, space);
      final String right = pair.substring(space + 1);
      merges.put(
          pair(vocabulary.get(left), vocabulary.get(right)),
          new Merge(rank++, vocabulary.get(left + right)));
    }
  }

  private static int number(final Json.Obj object, final String name) {
    return (int) ((Json.Num) object.get(name)).asDouble();
  }

  private static Pattern anyOf(final List<Json.Obj> tokens, final boolean isNormalized) {
    return Pattern.compile(
        tokens.stream()
            .filter(token -> token.isTrue("normalized") == isNormalized)
            .map(token -> token.text("content"))
            .sorted(Comparator.comparingInt(String::length).reversed())
            .map(Pattern::quote)
            .collect(Collectors.joining("|")));
  }

  /** Whether the vocabulary writes a byte as the Latin-1 character with the same number. */
  private static boolean isPrintable(final int b) {
    return b >= '!' && b <= '~' || b >= 0xA1 && b <= 0xAC || b >= 0xAE;
  }

  private static long pair(final int left, final int right) {
    return (long) left << 32 | right;
  }

  /** Encodes as many words as fit into {@code limit} tokens. The last one may be cut. */
  Encoded encode(final List<String> words, final int limit) {
    final Output out = new Output(limit);
    out.add(start, NO_WORD);
    for (int i = 0; i < words.size() && !out.isFull(); i++) {
      encode(words.get(i), i, out);
    }
    return out.finish();
  }

  private void encode(final String word, final int index, final Output out) {
    int from = 0;
    final Matcher raw = addedToRaw.matcher(word);
    while (raw.find()) {
      encodeText(word.substring(from, raw.start()), index, out);
      out.add(added.get(raw.group()), index);
      from = raw.end();
    }
    encodeText(word.substring(from), index, out);
  }

  private void encodeText(final String text, final int index, final Output out) {
    final String normalized = Normalizer.normalize(text, Normalizer.Form.NFC);
    int from = 0;
    final Matcher special = addedToNormalized.matcher(normalized);
    while (special.find()) {
      encodePieces(normalized.substring(from, special.start()), index, out);
      out.add(added.get(special.group()), index);
      from = special.end();
    }
    encodePieces(normalized.substring(from), index, out);
  }

  private void encodePieces(final String text, final int index, final Output out) {
    final Matcher piece = PIECE.matcher(text);
    while (!out.isFull() && piece.find()) {
      for (final int token : merged(piece.group().getBytes(StandardCharsets.UTF_8))) {
        out.add(token, index);
      }
    }
  }

  /** Joins neighbours, the pair that comes first in the list of merges first. */
  private int[] merged(final byte... piece) {
    final int[] tokens = new int[piece.length];
    final int[] next = new int[piece.length];
    final int[] previous = new int[piece.length];
    for (int i = 0; i < piece.length; i++) {
      tokens[i] = bytes[Byte.toUnsignedInt(piece[i])];
      next[i] = i + 1;
      previous[i] = i - 1;
    }
    final PriorityQueue<Candidate> candidates = new PriorityQueue<>(BEST_FIRST);
    for (int i = 0; i + 1 < piece.length; i++) {
      offer(candidates, tokens, i, i + 1);
    }
    for (Candidate best = candidates.poll(); best != null; best = candidates.poll()) {
      final int left = best.left();
      final int right = best.right();
      if (tokens[left] != best.first() || next[left] != right || tokens[right] != best.second()) {
        continue;
      }
      tokens[left] = merges.get(pair(best.first(), best.second())).token();
      tokens[right] = NO_TOKEN;
      next[left] = next[right];
      if (next[left] < piece.length) {
        previous[next[left]] = left;
        offer(candidates, tokens, left, next[left]);
      }
      if (previous[left] >= 0) {
        offer(candidates, tokens, previous[left], left);
      }
    }
    return Arrays.stream(tokens).filter(token -> token != NO_TOKEN).toArray();
  }

  private void offer(
      final PriorityQueue<Candidate> candidates,
      final int[] tokens,
      final int left,
      final int right) {
    final Merge merge = merges.get(pair(tokens[left], tokens[right]));
    if (merge != null) {
      candidates.add(new Candidate(left, right, merge.rank(), tokens[left], tokens[right]));
    }
  }

  private final class Output {
    private final long[] tokens;
    private final int[] words;
    private int size;

    Output(final int limit) {
      tokens = new long[limit];
      words = new int[limit];
    }

    /** One place is left for the token that ends each text. */
    boolean isFull() {
      return size == tokens.length - 1;
    }

    void add(final int token, final int word) {
      if (!isFull()) {
        tokens[size] = token;
        words[size++] = word;
      }
    }

    Encoded finish() {
      tokens[size] = end;
      words[size++] = NO_WORD;
      return new Encoded(Arrays.copyOf(tokens, size), Arrays.copyOf(words, size));
    }
  }
}
