// Ported from Headroom 0.46.0: headroom/parser.py, headroom/transforms/content_router.py
// Copyright 2025 Headroom Contributors. Licensed under the Apache License, Version 2.0.
package io.github.ghiloufibg.svigrum.transforms;

import java.util.Set;
import java.util.regex.MatchResult;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/** The marks that compressors leave where they left something out. */
public final class Markers {
  private static final Pattern MARKER =
      Pattern.compile("Retrieve more: hash=|Retrieve original: hash=|<<ccr:[^>]+>>");
  private static final Pattern KEY =
      Pattern.compile(
          "(?:Retrieve (?:more|original): hash=|<<ccr:)([0-9a-fA-F]{12,64})(?![0-9a-fA-F])");

  private Markers() {}

  static boolean isPresent(final String text) {
    return MARKER.matcher(text).find();
  }

  /** Whether a text was compressed before. Less strict than {@link #isPresent}. */
  static boolean maybePresent(final String text) {
    return text.contains("Retrieve more: hash=")
        || text.contains("Retrieve original: hash=")
        || text.contains("<<ccr:");
  }

  public static Set<String> keys(final String text) {
    return KEY.matcher(text)
        .results()
        .map((final MatchResult match) -> match.group(1))
        .collect(Collectors.toSet());
  }
}
