package io.github.ghiloufibg.svigrum.transforms;

import io.github.ghiloufibg.svigrum.compressors.Crushed;
import java.util.Optional;

/** Shortens prose with a model. */
public interface ProseCompressor extends AutoCloseable {
  /** Stands in for a model that is not available. */
  ProseCompressor NONE = (text, context, original) -> Optional.empty();

  /**
   * Returns nothing while the model is not ready.
   *
   * @param original what a retrieval must return, which is more than {@code text} when parts of it
   *     are protected
   */
  Optional<Crushed> compress(String text, String context, String original);

  /** The same model with a limit on the time that one request may spend on it. */
  default ProseCompressor forRequest() {
    return this;
  }

  @Override
  default void close() {}
}
