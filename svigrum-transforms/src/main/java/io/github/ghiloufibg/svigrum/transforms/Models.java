package io.github.ghiloufibg.svigrum.transforms;

import java.util.Optional;

/**
 * The trained models, each of which may be missing.
 *
 * @param prose shortens prose
 * @param kinds recognizes kinds of text
 */
public record Models(ProseCompressor prose, KindModel kinds) implements AutoCloseable {
  public static final Models NONE = new Models(ProseCompressor.NONE, text -> Optional.empty());

  /** Recognizes the kind of a text. */
  @FunctionalInterface
  public interface KindModel extends AutoCloseable {
    /** Returns nothing while the model is not ready. */
    Optional<ContentType> kind(String text);

    @Override
    default void close() {}
  }

  Models forRequest() {
    return new Models(prose.forRequest(), kinds);
  }

  Models withoutProse() {
    return new Models(ProseCompressor.NONE, kinds);
  }

  @Override
  public void close() {
    prose.close();
    kinds.close();
  }
}
