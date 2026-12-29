package io.github.ghiloufibg.svigrum.memory;

import java.util.Optional;

/** Turns a text into a direction that similar texts share. */
@FunctionalInterface
public interface Embedder extends AutoCloseable {
  Embedder NONE = text -> Optional.empty();

  /** Returns a vector of length 1, or nothing while the model is not ready. */
  @SuppressWarnings("ArrayRecordComponent")
  Optional<float[]> embed(String text);

  @Override
  default void close() {}
}
