// Ported from Headroom 0.46.0: headroom/tokenizers/estimator.py
// Copyright 2025 Headroom Contributors. Licensed under the Apache License, Version 2.0.
package io.github.ghiloufibg.svigrum.transforms;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Estimates how many tokens a text has, without knowing the model's vocabulary. */
public final class TokenEstimator {
  private static final double PROSE = 4;
  private static final double CODE = 3.5;
  private static final double JSON = 3.2;
  private static final double CJK = 1.5;
  private static final int CHARACTERS_PER_CODE_SIGN = 500;
  private static final int MAX_REMEMBERED = 4096;
  private static final int MIN_REMEMBERED_LENGTH = 256;
  private static final long MAX_REMEMBERED_LENGTH = 8_000_000;
  private static final Pattern URL = PythonText.regex("https?://\\S+");
  private static final Pattern UUID =
      PythonText.regex(
          "[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}", Pattern.CASE_INSENSITIVE);
  private static final List<String> CODE_SIGNS =
      List.of(
          "def ",
          "class ",
          "function ",
          "const ",
          "let ",
          "var ",
          "import ",
          "from ",
          "if (",
          "for (",
          "while (",
          "switch (",
          "try {",
          "catch (",
          "=>",
          "->",
          "{{",
          "}}");

  private final Map<String, Integer> counts = new LinkedHashMap<>();
  private long remembered;

  public int count(final String text) {
    if (text.length() < MIN_REMEMBERED_LENGTH) {
      return estimate(text);
    }
    synchronized (counts) {
      final Integer known = counts.get(text);
      if (known != null) {
        return known;
      }
    }
    final int count = estimate(text);
    synchronized (counts) {
      if (counts.size() >= MAX_REMEMBERED || remembered >= MAX_REMEMBERED_LENGTH) {
        counts.clear();
        remembered = 0;
      }
      if (counts.put(text, count) == null) {
        remembered += text.length();
      }
    }
    return count;
  }

  /** Counts at least one token for any text, as the router does. */
  int countAtLeastOne(final String text) {
    return Math.max(1, count(text));
  }

  static int estimate(final String text) {
    if (text.isEmpty()) {
      return 0;
    }
    final int length = PythonText.length(text);
    final long cjk = text.codePoints().filter(TokenEstimator::isCjk).count();
    final int count = (int) ((length - cjk) / ratio(text, length) + cjk / CJK + 0.5);
    return Math.max(1, count + extraForLinks(text) + extraForIds(text));
  }

  private static boolean isCjk(final int c) {
    return c >= 0x3000
        && (c <= 0x303F
            || (c >= 0x3040 && c <= 0x30FF)
            || (c >= 0x3400 && c <= 0x4DBF)
            || (c >= 0x4E00 && c <= 0x9FFF)
            || (c >= 0xAC00 && c <= 0xD7AF)
            || (c >= 0xF900 && c <= 0xFAFF)
            || (c >= 0xFF00 && c <= 0xFFEF)
            || (c >= 0x20000 && c <= 0x2A6DF));
  }

  private static double ratio(final String text, final int length) {
    final String start = PythonText.stripStart(text);
    if ((start.startsWith("{") || start.startsWith("[")) && PythonJson.isValid(text)) {
      return JSON;
    }
    return codeSigns(text) > (double) length / CHARACTERS_PER_CODE_SIGN ? CODE : PROSE;
  }

  private static int codeSigns(final String text) {
    int count = 0;
    int i = 0;
    while (i < text.length()) {
      final int length = codeSign(text, i);
      count += length > 0 ? 1 : 0;
      i += Math.max(1, length);
    }
    return count;
  }

  private static int codeSign(final String text, final int start) {
    final char c = text.charAt(start);
    if (c == ';') {
      return start + 1 == text.length() || text.charAt(start + 1) == '\n' ? 1 : 0;
    }
    if ("dcflviwst=-{}".indexOf(c) < 0) {
      return 0;
    }
    for (final String sign : CODE_SIGNS) {
      if (sign.charAt(0) == c && text.startsWith(sign, start)) {
        return sign.length();
      }
    }
    return 0;
  }

  private static int extraForLinks(final String text) {
    int extra = 0;
    if (text.contains("://")) {
      final Matcher matcher = URL.matcher(text);
      while (matcher.find()) {
        final String url = matcher.group();
        extra +=
            PythonText.count(url, '/') + PythonText.count(url, '?') + PythonText.count(url, '&');
      }
    }
    return extra;
  }

  private static int extraForIds(final String text) {
    return text.indexOf('-') < 0 ? 0 : 2 * (int) UUID.matcher(text).results().count();
  }
}
