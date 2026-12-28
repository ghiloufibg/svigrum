package io.github.ghiloufibg.svigrum.compressors;

import java.util.Map;

/**
 * The result of a compressor that may leave out several parts. The text contains a marker for each
 * key, and the caller must store every original under its key or discard the result.
 */
public record Crushed(String text, Map<String, String> originals) {
  public Crushed {
    originals = Map.copyOf(originals);
  }

  static Crushed unchanged(final String text) {
    return new Crushed(text, Map.of());
  }
}
