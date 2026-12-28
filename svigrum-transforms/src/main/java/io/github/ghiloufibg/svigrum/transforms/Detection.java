package io.github.ghiloufibg.svigrum.transforms;

/** What a text holds, and how sure that is. {@code format} is the kind of table or config file. */
public record Detection(ContentType type, double confidence, Format format, char delimiter) {
  public enum Format {
    NONE,
    GIT_STATUS,
    MARKDOWN,
    DELIMITED,
    FIXED_WIDTH,
    TOML,
    INI,
    YAML
  }

  private static final char NO_DELIMITER = 0;

  static Detection of(final ContentType type, final double confidence) {
    return of(type, confidence, Format.NONE);
  }

  static Detection of(final ContentType type, final double confidence, final Format format) {
    return new Detection(type, confidence, format, NO_DELIMITER);
  }

  boolean is(final ContentType wanted) {
    return type == wanted;
  }
}
