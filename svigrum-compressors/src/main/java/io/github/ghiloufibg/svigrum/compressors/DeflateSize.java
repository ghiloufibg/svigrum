// Ported from miniz_oxide 0.9.1: src/deflate/core.rs
// Copyright 2013-2014 RAD Game Tools and Valve Software, 2010-2014 Rich Geldreich and Tenacious
// Software LLC, 2017 Frommi, 2017-2024 oyvindln. Licensed under the MIT License.
package io.github.ghiloufibg.svigrum.compressors;

import java.util.Arrays;

/**
 * The size of a text compressed by miniz at its fastest level, without the compressed bytes. The
 * reference decides on this size, and the zlib of a JDK gives others that depend on its vendor.
 */
final class DeflateSize {
  private static final int LOOKAHEAD = 4096;
  private static final int WINDOW = 32768;
  private static final int HASH_MASK = 4095;
  private static final int POSITION_MASK = 0xFFFF;
  private static final int MIN_MATCH = 3;
  private static final int MAX_MATCH = 258;
  private static final int SHORT_MATCH_REACH = 8192;
  private static final int BLOCK_CODES = 65536 - 8;
  private static final int END_OF_BLOCK = 256;
  private static final int LITERALS = 288;
  private static final int DISTANCES = 32;
  private static final int LENGTH_CODES = 19;
  private static final int STREAM_HEADER_BITS = 16;
  private static final int STREAM_TRAILER_BYTES = 4;
  private static final int[] LENGTH_CODE_ORDER = {
    16, 17, 18, 0, 8, 7, 9, 6, 10, 5, 11, 4, 12, 3, 13, 2, 14, 1, 15
  };

  private final byte[] input;
  private final int[] lastSeen = new int[HASH_MASK + 1];
  private final int[] literals = new int[LITERALS];
  private final int[] distances = new int[DISTANCES];
  private long bits = STREAM_HEADER_BITS;
  private long extraBits;
  private int symbols;
  private int codes = 1;
  private int blockBytes;

  private DeflateSize(final byte[] input) {
    this.input = input;
  }

  static long of(final byte[] input) {
    final DeflateSize size = new DeflateSize(input);
    for (int start = 0; start < input.length; start += LOOKAHEAD) {
      size.addChunk(start, Math.min(start + LOOKAHEAD, input.length));
    }
    size.endBlock();
    return (size.bits + 7) / 8 + STREAM_TRAILER_BYTES;
  }

  private void addChunk(final int start, final int end) {
    int position = start;
    while (end - position > MIN_MATCH) {
      final int next = trigram(position);
      final int hash = (next ^ next >>> 17) & HASH_MASK;
      final int distance = position - lastSeen[hash] & POSITION_MASK;
      lastSeen[hash] = position & POSITION_MASK;
      final int window = Math.min(WINDOW - (end - position), position);
      int length = 1;
      if (distance > 0 && distance <= window && trigram(position - distance) == next) {
        length = matchLength(position, distance, end);
      }
      if (length < MIN_MATCH || (length == MIN_MATCH && distance >= SHORT_MATCH_REACH)) {
        addLiteral(position);
        position++;
      } else {
        addMatch(length, distance);
        position += length;
      }
    }
    while (position < end) {
      addLiteral(position++);
    }
  }

  private int trigram(final int position) {
    return input[position] & 0xFF
        | (input[position + 1] & 0xFF) << 8
        | (input[position + 2] & 0xFF) << 16;
  }

  private int matchLength(final int position, final int distance, final int end) {
    final int limit = Math.min(position + MAX_MATCH, end);
    int next = position + MIN_MATCH;
    while (next < limit && input[next] == input[next - distance]) {
      next++;
    }
    return next - position;
  }

  private void addLiteral(final int position) {
    literals[input[position] & 0xFF]++;
    addSymbol(1, 1);
  }

  private void addMatch(final int length, final int distance) {
    // Both tables double their steps after a while; lengths have one special last code.
    if (length == MAX_MATCH) {
      literals[285]++;
    } else {
      final int extra = Math.max(0, bitLength(length - MIN_MATCH) - 3);
      literals[257 + 4 * extra + (length - MIN_MATCH >>> extra)]++;
      extraBits += extra;
    }
    final int extra = Math.max(0, bitLength(distance - 1) - 2);
    distances[2 * extra + (distance - 1 >>> extra)]++;
    extraBits += extra;
    addSymbol(3, length);
  }

  private static int bitLength(final int number) {
    return Integer.SIZE - Integer.numberOfLeadingZeros(number);
  }

  private void addSymbol(final int size, final int bytes) {
    symbols++;
    codes += size + (symbols % 8 == 0 ? 1 : 0);
    blockBytes += bytes;
    if (codes > BLOCK_CODES) {
      endBlock();
    }
  }

  private void endBlock() {
    literals[END_OF_BLOCK] = 1;
    final long before = bits + 1;
    final long compressed = 2 + (blockBytes < 48 ? staticBits() : dynamicBits()) + extraBits;
    final boolean expanded = (before + compressed) / 8 - before / 8 + 1 >= blockBytes;
    if (expanded && blockBytes > 32 && blockBytes <= WINDOW) {
      bits = ((before + 2 + 7) / 8 + 4 + blockBytes) * 8;
    } else {
      bits = before + compressed;
    }
    Arrays.fill(literals, 0);
    Arrays.fill(distances, 0);
    extraBits = 0;
    symbols = 0;
    codes = 1;
    blockBytes = 0;
  }

  private long staticBits() {
    long total = 0;
    for (int i = 0; i < LITERALS; i++) {
      total += (long) literals[i] * (i < 144 ? 8 : i < 256 ? 9 : i < 280 ? 7 : 8);
    }
    for (final int count : distances) {
      total += 5L * count;
    }
    return total;
  }

  private long dynamicBits() {
    final int[] literalLengths = codeLengths(literals, 15);
    final int[] distanceLengths = codeLengths(distances, 15);
    int usedLiterals = 286;
    while (usedLiterals > 257 && literalLengths[usedLiterals - 1] == 0) {
      usedLiterals--;
    }
    int usedDistances = 30;
    while (usedDistances > 1 && distanceLengths[usedDistances - 1] == 0) {
      usedDistances--;
    }
    final int[] lengths = Arrays.copyOf(literalLengths, usedLiterals + usedDistances);
    System.arraycopy(distanceLengths, 0, lengths, usedLiterals, usedDistances);
    return cost(literals, literalLengths) + cost(distances, distanceLengths) + tableBits(lengths);
  }

  private static long cost(final int[] counts, final int[] lengths) {
    long total = 0;
    for (int i = 0; i < counts.length; i++) {
      total += (long) counts[i] * lengths[i];
    }
    return total;
  }

  /** The bits needed to describe the code lengths themselves, which are run-length encoded. */
  private static long tableBits(final int[] lengths) {
    final int[] counts = new int[LENGTH_CODES];
    long extra = 0;
    int i = 0;
    while (i < lengths.length) {
      final int length = lengths[i];
      int end = i + 1;
      while (end < lengths.length && lengths[end] == length) {
        end++;
      }
      int run = end - i;
      if (length != 0) {
        counts[length]++;
        run--;
      }
      while (run > 0) {
        final int part = Math.min(run, length == 0 ? 138 : 6);
        if (part < 3) {
          counts[length] += part;
        } else if (length != 0) {
          counts[16]++;
          extra += 2;
        } else {
          counts[part <= 10 ? 17 : 18]++;
          extra += part <= 10 ? 3 : 7;
        }
        run -= part;
      }
      i = end;
    }
    final int[] codeLengths = codeLengths(counts, 7);
    int used = LENGTH_CODES;
    while (used > 4 && codeLengths[LENGTH_CODE_ORDER[used - 1]] == 0) {
      used--;
    }
    return 14 + 3L * used + cost(counts, codeLengths) + extra;
  }

  /** The length of the Huffman code of each symbol. */
  private static int[] codeLengths(final int[] counts, final int limit) {
    final long[] sorted = new long[counts.length];
    int used = 0;
    for (int i = 0; i < counts.length; i++) {
      if (counts[i] > 0) {
        sorted[used++] = (long) counts[i] << 16 | i;
      }
    }
    Arrays.sort(sorted, 0, used);
    final int[] perLength = new int[DISTANCES + 1];
    for (final int depth : depths(sorted, used)) {
      perLength[depth]++;
    }
    if (used > 1) {
      shorten(perLength, limit);
    }
    final int[] lengths = new int[counts.length];
    int last = used;
    for (int length = 1; length <= limit; length++) {
      for (int i = 0; i < perLength[length]; i++) {
        lengths[(int) sorted[--last] & POSITION_MASK] = length;
      }
    }
    return lengths;
  }

  private static int[] depths(final long[] sorted, final int size) {
    if (size <= 1) {
      return size == 0 ? new int[0] : new int[] {1};
    }
    // Every node is a leaf from the sorted counts, or the sum of the two smallest nodes before it.
    final long[] sums = new long[size - 1];
    final int[] leafParents = new int[size];
    final int[] parents = new int[size - 1];
    int leaf = 0;
    int node = 0;
    for (int next = 0; next < size - 1; next++) {
      for (int child = 0; child < 2; child++) {
        if (leaf >= size || (node < next && sums[node] < sorted[leaf] >>> 16)) {
          sums[next] += sums[node];
          parents[node++] = next;
        } else {
          sums[next] += sorted[leaf] >>> 16;
          leafParents[leaf++] = next;
        }
      }
    }
    final int[] nodeDepths = new int[size - 1];
    for (int i = size - 3; i >= 0; i--) {
      nodeDepths[i] = nodeDepths[parents[i]] + 1;
    }
    final int[] depths = new int[size];
    for (int i = 0; i < size; i++) {
      depths[i] = nodeDepths[leafParents[i]] + 1;
    }
    return depths;
  }

  /** Brings the codes that are longer than the limit under it, and keeps the table valid. */
  private static void shorten(final int[] perLength, final int limit) {
    for (int length = limit + 1; length < perLength.length; length++) {
      perLength[limit] += perLength[length];
    }
    long total = 0;
    for (int length = 1; length <= limit; length++) {
      total += (long) perLength[length] << limit - length;
    }
    for (; total > 1L << limit; total--) {
      perLength[limit]--;
      int length = limit - 1;
      while (length > 0 && perLength[length] == 0) {
        length--;
      }
      if (length > 0) {
        perLength[length]--;
        perLength[length + 1] += 2;
      }
    }
  }
}
