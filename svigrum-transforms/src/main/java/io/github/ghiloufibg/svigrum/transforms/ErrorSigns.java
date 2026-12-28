// Ported from Headroom 0.46.0: headroom/transforms/error_detection.py
// Copyright 2025 Headroom Contributors. Licensed under the Apache License, Version 2.0.
package io.github.ghiloufibg.svigrum.transforms;

import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/** Tells whether the output of a command reports a failure. */
final class ErrorSigns {
  private static final List<String> SIGNS =
      List.of("error", "fail", "exception", "traceback", "fatal", "panic", "crash");
  private static final Pattern NO_FAILURE =
      PythonText.regex(
          "\\b(?:0|no)\\s+(?:errors?|fail(?:ed|ing|ures?)?)\\b"
              + "|\\b(?:errors?|fail(?:ed|ing|ures?)?)\\s*[:=]\\s*0\\b",
          Pattern.CASE_INSENSITIVE);

  private ErrorSigns() {}

  static boolean areStrong(final String text) {
    final String reported = NO_FAILURE.matcher(text.toLowerCase(Locale.ROOT)).replaceAll(" ");
    return SIGNS.stream().filter(reported::contains).limit(2).count() > 1;
  }
}
