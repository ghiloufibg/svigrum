package io.github.ghiloufibg.svigrum.transforms;

import io.github.ghiloufibg.svigrum.core.SvigrumConfigException;
import java.util.Locale;

/** What to do with a history that this proxy has not seen before. Neither changes what it sent. */
public enum CompressionMode {
  /** Leaves all but the last turn as it is, because the provider may have it in its cache. */
  CACHE,
  /** Compresses it, and lists search results by file. */
  TOKEN;

  public static CompressionMode of(final String name) {
    return switch (name.strip().toLowerCase(Locale.ROOT)) {
      case "cache" -> CACHE;
      case "token" -> TOKEN;
      default -> throw new SvigrumConfigException("The mode must be cache or token, not " + name);
    };
  }
}
