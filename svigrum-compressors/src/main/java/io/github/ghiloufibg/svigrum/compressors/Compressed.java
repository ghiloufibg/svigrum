package io.github.ghiloufibg.svigrum.compressors;

import java.util.Optional;

/**
 * The result of a compressor. When a retrieval key is present, the text contains a marker with that
 * key, and the caller must store the original under it or discard the result.
 */
public record Compressed(String text, Optional<String> retrievalKey) {
  static Compressed unchanged(final String text) {
    return new Compressed(text, Optional.empty());
  }
}
