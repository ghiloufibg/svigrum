package io.github.ghiloufibg.svigrum.transforms;

public enum ContentType {
  JSON_ARRAY,
  SOURCE_CODE,
  SEARCH_RESULTS,
  BUILD_OUTPUT,
  GIT_DIFF,
  HTML,
  TABULAR,
  STRUCTURED_CONFIG,
  PLAIN_TEXT;

  /** The reference's name for this type. */
  public String id() {
    return switch (this) {
      case JSON_ARRAY -> "json_array";
      case SOURCE_CODE -> "source_code";
      case SEARCH_RESULTS -> "search";
      case BUILD_OUTPUT -> "build";
      case GIT_DIFF -> "diff";
      case HTML -> "html";
      case TABULAR -> "tabular";
      case STRUCTURED_CONFIG -> "structured_config";
      case PLAIN_TEXT -> "text";
    };
  }
}
