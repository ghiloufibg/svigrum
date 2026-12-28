package io.github.ghiloufibg.svigrum.transforms;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.Arrays;
import java.util.PriorityQueue;

/**
 * The tokens of an OpenAI encoding, with their ranks. It only counts, and keeps everything in a few
 * arrays, which makes it much faster and smaller than a tokenizer that has to return tokens.
 */
final class Vocabulary {
  private static final int NONE = Integer.MAX_VALUE;
  private static final int SHORT_PIECE = 128;
  private static final int LINE_FEED = '\n';

  /** The bytes of all tokens in a row; {@code starts} says where each begins, by rank. */
  private byte[] bytes = new byte[1 << 21];

  private int[] starts = new int[1 << 18];
  private int[] ranks = new int[1 << 19];
  private int size;

  /** Reads the files that JTokkit brings along: a token in Base64 and its rank on each line. */
  static Vocabulary load(final String name) {
    try (InputStream source =
        Vocabulary.class.getResourceAsStream("/com/knuddels/jtokkit/" + name + ".tiktoken")) {
      if (source == null) {
        throw new IllegalStateException("The vocabulary " + name + " is missing");
      }
      final Vocabulary vocabulary = new Vocabulary();
      vocabulary.read(source.readAllBytes());
      return vocabulary;
    } catch (final IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  private void read(final byte[] file) {
    int end = 0;
    int i = 0;
    while (i < file.length) {
      starts[size] = end;
      int bits = 0;
      int count = 0;
      for (; file[i] != ' '; i++) {
        final int digit = digit(file[i]);
        if (digit >= 0) {
          bits = (bits << 6) | digit;
          count += 6;
          if (count >= 8) {
            count -= 8;
            bytes[end++] = (byte) (bits >> count);
          }
        }
      }
      int rank = 0;
      for (i++; i < file.length && file[i] != LINE_FEED; i++) {
        rank = file[i] == '\r' ? rank : rank * 10 + file[i] - '0';
      }
      i++;
      if (rank != size) {
        throw new IllegalStateException("The vocabulary has a gap before rank " + rank);
      }
      size++;
      starts[size] = end;
      ranks[slot(bytes, starts[rank], end)] = size;
    }
    bytes = Arrays.copyOf(bytes, end);
    starts = Arrays.copyOf(starts, size + 1);
  }

  private static int digit(final byte character) {
    if (character >= 'A' && character <= 'Z') {
      return character - 'A';
    }
    if (character >= 'a' && character <= 'z') {
      return character - 'a' + 26;
    }
    if (character >= '0' && character <= '9') {
      return character - '0' + 52;
    }
    return character == '+' ? 62 : character == '/' ? 63 : -1;
  }

  /** The place of a token in the hash table, or a free place if it is not a token. */
  private int slot(final byte[] text, final int start, final int end) {
    int hash = end - start;
    for (int i = start; i < end; i++) {
      hash = hash * 31 + text[i];
    }
    hash *= 0x9E3779B9;
    int slot = hash >>> 13;
    while (ranks[slot] != 0 && !isToken(ranks[slot] - 1, text, start, end)) {
      slot = (slot + 1) & (ranks.length - 1);
    }
    return slot;
  }

  private boolean isToken(final int rank, final byte[] text, final int start, final int end) {
    return Arrays.equals(bytes, starts[rank], starts[rank + 1], text, start, end);
  }

  private int rank(final byte[] text, final int start, final int end) {
    final int entry = ranks[slot(text, start, end)];
    return entry == 0 ? NONE : entry - 1;
  }

  /** Counts the tokens of a piece of text, by joining the neighbours with the lowest rank. */
  int count(final byte[] text, final int start, final int end) {
    final int length = end - start;
    if (length <= 1 || rank(text, start, end) != NONE) {
      return length == 0 ? 0 : 1;
    }
    return length <= SHORT_PIECE ? countShort(text, start, end) : countLong(text, start, end);
  }

  private int countShort(final byte[] text, final int start, final int end) {
    int parts = end - start;
    final int[] begins = new int[parts + 1];
    final int[] joined = new int[parts + 1];
    for (int i = 0; i <= parts; i++) {
      begins[i] = start + i;
      joined[i] = i + 2 <= parts ? rank(text, start + i, start + i + 2) : NONE;
    }
    while (parts > 1) {
      int best = 0;
      for (int i = 1; i < parts - 1; i++) {
        best = joined[i] < joined[best] ? i : best;
      }
      if (joined[best] == NONE) {
        break;
      }
      System.arraycopy(begins, best + 2, begins, best + 1, parts - best - 1);
      System.arraycopy(joined, best + 2, joined, best + 1, parts - best - 1);
      parts--;
      joined[best] = best + 2 <= parts ? rank(text, begins[best], begins[best + 2]) : NONE;
      if (best > 0) {
        joined[best - 1] = rank(text, begins[best - 1], begins[best + 1]);
      }
    }
    return parts;
  }

  private record Candidate(int rank, int begin, int end) implements Comparable<Candidate> {
    @Override
    public int compareTo(final Candidate other) {
      return rank == other.rank
          ? Integer.compare(begin, other.begin)
          : Integer.compare(rank, other.rank);
    }
  }

  /** Does the same with a queue, since long pieces would take too long otherwise. */
  private int countLong(final byte[] text, final int start, final int end) {
    final int length = end - start;
    final int[] next = new int[length + 1];
    final int[] previous = new int[length + 1];
    final PriorityQueue<Candidate> queue = new PriorityQueue<>();
    for (int i = 0; i < length; i++) {
      next[i] = i + 1;
      previous[i + 1] = i;
      offer(queue, text, start, i, i + 2, length);
    }
    int parts = length;
    for (Candidate best = queue.poll(); best != null; best = queue.poll()) {
      final int middle = next[best.begin()];
      final boolean isCurrent = middle > 0 && middle < length && next[middle] == best.end();
      if (isCurrent) {
        next[best.begin()] = best.end();
        next[middle] = 0;
        previous[best.end()] = best.begin();
        parts--;
        if (best.end() < length) {
          offer(queue, text, start, best.begin(), next[best.end()], length);
        }
        if (best.begin() > 0) {
          offer(queue, text, start, previous[best.begin()], best.end(), length);
        }
      }
    }
    return parts;
  }

  private void offer(
      final PriorityQueue<Candidate> queue,
      final byte[] text,
      final int start,
      final int begin,
      final int end,
      final int length) {
    if (end <= length) {
      final int rank = rank(text, start + begin, start + end);
      if (rank != NONE) {
        queue.add(new Candidate(rank, begin, end));
      }
    }
  }
}
