// Ported from Headroom 0.46.0:
// crates/headroom-core/src/transforms/smart_crusher/compaction/classifier.rs
// Copyright 2025 Headroom Contributors. Licensed under the Apache License, Version 2.0.
package io.github.ghiloufibg.svigrum.compressors;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Locale;

/** What a string inside a JSON document holds. */
enum CellContent {
  PLAIN,
  BASE64,
  HTML,
  STRING;

  static final String MARKER = "<<ccr:";
  private static final int LONGEST_PLAIN = 256;
  private static final double BASE64_RATIO = 0.95;
  private static final int BASE64_DISTINCT = 16;
  private static final int HTML_TAGS = 3;
  private static final double UNIT = 1024;

  /** Short strings, JSON and existing markers are plain. The others can be left out. */
  static CellContent of(final String text) {
    final int length = Text.byteLength(text);
    if (length <= LONGEST_PLAIN
        || text.contains(MARKER)
        || StrictJson.parseContainer(text).isPresent()) {
      return PLAIN;
    }
    return isBase64(text, length) ? BASE64 : isHtml(text) ? HTML : STRING;
  }

  String marker(final String key, final String original) {
    return MARKER
        + key
        + ","
        + name().toLowerCase(Locale.ROOT)
        + ","
        + size(Text.byteLength(original))
        + ">>";
  }

  private static boolean isBase64(final String text, final int length) {
    if (text.indexOf('<') >= 0 || text.indexOf('>') >= 0 || text.chars().anyMatch(Text::isSpace)) {
      return false;
    }
    final long matching =
        text.chars().filter(c -> Text.isAlphanumeric(c) || "+/=_-".indexOf(c) >= 0).count();
    return (double) matching / length >= BASE64_RATIO
        && text.codePoints().distinct().limit(BASE64_DISTINCT).count() == BASE64_DISTINCT;
  }

  private static boolean isHtml(final String text) {
    int tags = 0;
    for (int i = text.indexOf('<'); i >= 0 && i + 1 < text.length(); i = text.indexOf('<', i + 1)) {
      final char next = text.charAt(i + 1);
      if (next == '/' || next == '!' || Text.isLetter(next)) {
        tags++;
      }
    }
    return tags >= HTML_TAGS;
  }

  private static String size(final int bytes) {
    if (bytes < UNIT) {
      return bytes + "B";
    }
    final double kilobytes = bytes / UNIT;
    return kilobytes < UNIT ? oneDecimal(kilobytes) + "KB" : oneDecimal(kilobytes / UNIT) + "MB";
  }

  private static String oneDecimal(final double value) {
    return new BigDecimal(value).setScale(1, RoundingMode.HALF_EVEN).toPlainString();
  }
}
