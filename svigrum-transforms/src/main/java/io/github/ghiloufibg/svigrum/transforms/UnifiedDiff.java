// Ported from Headroom 0.46.0: crates/headroom-core/src/transforms/unidiff_detector.rs
// Copyright 2025 Headroom Contributors. Licensed under the Apache License, Version 2.0.
package io.github.ghiloufibg.svigrum.transforms;

import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Tells whether a whole text can be read as a unified diff. */
final class UnifiedDiff {
  private static final Pattern SOURCE = Pattern.compile("--- [^\t]");
  private static final Pattern TARGET = Pattern.compile("\\+\\+\\+ [^\t]");
  private static final Pattern HUNK =
      Pattern.compile("@@ -([0-9]+)(?:,([0-9]+))? \\+([0-9]+)(?:,([0-9]+))? @@");
  private static final Pattern STRICT_HUNK = Pattern.compile(HUNK.pattern() + "(?: .*)?");

  private UnifiedDiff() {}

  static boolean matches(final String content) {
    final List<String> lines = content.lines().toList();
    return hasHunk(lines) && isWellFormed(lines);
  }

  private static boolean hasHunk(final List<String> lines) {
    boolean hasSource = false;
    boolean hasTarget = false;
    for (final String line : lines) {
      if (line.startsWith("--- ")) {
        hasSource = true;
        hasTarget = false;
      } else if (hasSource && line.startsWith("+++ ")) {
        hasTarget = true;
      } else if (hasTarget && STRICT_HUNK.matcher(line).matches()) {
        return true;
      }
    }
    return false;
  }

  private static boolean isWellFormed(final List<String> lines) {
    boolean hasSource = false;
    boolean isInFile = false;
    int hunks = 0;
    int i = 0;
    while (i < lines.size()) {
      final String line = lines.get(i);
      final Matcher hunk = HUNK.matcher(line);
      if (SOURCE.matcher(line).lookingAt()) {
        hasSource = true;
        isInFile = false;
      } else if (TARGET.matcher(line).lookingAt()) {
        if (isInFile || !hasSource) {
          return false;
        }
        isInFile = true;
      } else if (hunk.lookingAt()) {
        if (!isInFile) {
          return false;
        }
        i = endOfHunk(lines, i + 1, length(hunk.group(2)), length(hunk.group(4))) - 1;
        hunks++;
      }
      i++;
    }
    return hunks > 0;
  }

  private static double length(final String digits) {
    return digits == null ? 1 : Double.parseDouble(digits);
  }

  private static int endOfHunk(
      final List<String> lines, final int start, final double source, final double target) {
    int removed = 0;
    int added = 0;
    int i = start;
    while (i < lines.size()) {
      final char type = lines.get(i).isEmpty() ? ' ' : lines.get(i).charAt(0);
      i++;
      removed += type == '+' || type == '\\' ? 0 : 1;
      added += type == '-' || type == '\\' ? 0 : 1;
      if (removed >= source && added >= target) {
        break;
      }
    }
    return i;
  }
}
