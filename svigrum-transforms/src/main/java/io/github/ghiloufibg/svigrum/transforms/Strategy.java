package io.github.ghiloufibg.svigrum.transforms;

import java.util.Locale;

/** What the router does with a text. */
public enum Strategy {
  CODE_AWARE,
  SMART_CRUSHER,
  JSON_MINIFIER,
  SEARCH,
  LOG,
  KOMPRESS,
  TEXT,
  DIFF,
  HTML,
  TABULAR,
  CONFIG,
  MIXED,
  LOSSLESS,
  PASSTHROUGH;

  /** The reference's name for this strategy. */
  public String id() {
    return name().toLowerCase(Locale.ROOT);
  }

  static Strategy of(final ContentType type) {
    return switch (type) {
      case SOURCE_CODE -> CODE_AWARE;
      case JSON_ARRAY -> SMART_CRUSHER;
      case SEARCH_RESULTS -> SEARCH;
      case BUILD_OUTPUT -> LOG;
      case GIT_DIFF -> DIFF;
      case HTML -> HTML;
      case TABULAR -> TABULAR;
      case STRUCTURED_CONFIG -> CONFIG;
      case PLAIN_TEXT -> TEXT;
    };
  }
}
