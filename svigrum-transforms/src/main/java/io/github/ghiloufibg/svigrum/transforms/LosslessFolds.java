// Ported from Headroom 0.46.0: headroom/transforms/lossless_compaction.py
// Copyright 2025 Headroom Contributors. Licensed under the Apache License, Version 2.0.
package io.github.ghiloufibg.svigrum.transforms;

import java.util.List;
import java.util.Locale;
import java.util.function.UnaryOperator;
import java.util.regex.Pattern;

/**
 * Shortens a text without losing any of it: whatever repeats from line to line is written once.
 * Every result is unfolded again and compared before it is used.
 */
public final class LosslessFolds {
  public enum Kind {
    SEARCH,
    PATHS,
    LOG,
    DIFF,
    TEXT,
    CONFIG;

    public String id() {
      return name().toLowerCase(Locale.ROOT);
    }
  }

  private static final Pattern COLOR = Pattern.compile("\u001B\\[[0-9;]*m");
  private static final Pattern INDEX_ROW =
      Pattern.compile("index [0-9a-fA-F]+\\.\\.[0-9a-fA-F]+( [0-7]+)?");

  private LosslessFolds() {}

  /** The shortest form of a text, or the text itself when no fold makes it shorter. */
  public static String fold(final String content, final Kind kind) {
    return switch (kind) {
      case SEARCH -> search(content);
      case PATHS -> paths(content, false);
      case LOG -> log(content);
      case DIFF -> shorter(withoutIndexRows(content), content);
      case TEXT -> {
        final String folded = RepeatedLines.foldRuns(content);
        yield content.equals(RepeatedLines.unfoldRuns(folded, content.length()))
            ? shorter(folded, content)
            : content;
      }
      case CONFIG -> config(content);
    };
  }

  /** Folds the output of a command that lists files, on Windows too. */
  static String foldListing(final String content) {
    return paths(content, content.indexOf('\\') >= 0);
  }

  private static String shorter(final String candidate, final String other) {
    return candidate.length() < other.length() ? candidate : other;
  }

  private static String log(final String content) {
    final String plain = COLOR.matcher(content).replaceAll("");
    final String folded = RepeatedLines.foldRuns(plain);
    return plain.equals(RepeatedLines.unfoldRuns(folded, plain.length()))
        ? shorter(folded, content)
        : content;
  }

  private static String config(final String content) {
    final String runs = RepeatedLines.foldRuns(content);
    final String folded = RepeatedLines.foldBlocks(runs);
    final String unfolded = RepeatedLines.unfoldBlocks(folded, runs.length());
    return unfolded != null && content.equals(RepeatedLines.unfoldRuns(unfolded, content.length()))
        ? shorter(folded, content)
        : content;
  }

  private static String search(final String content) {
    String best = SearchFolds.byFile(content, true);
    if (best.length() >= content.length()
        || !SearchFolds.unfoldByFile(best, true).equals(content)) {
      best = content;
      if (Clocks.CLOCK.matcher(content).find()) {
        best =
            better(
                best,
                content,
                SearchFolds.byFile(content, false),
                folded -> SearchFolds.unfoldByFile(folded, false));
      }
    }
    best =
        better(
            best,
            content,
            SearchFolds.byFolder(content, false),
            folded -> SearchFolds.unfoldByFolder(folded, false));
    return content.indexOf('\\') < 0
        ? best
        : better(
            best,
            content,
            SearchFolds.byFolder(content, true),
            folded -> SearchFolds.unfoldByFolder(folded, true));
  }

  private static String paths(final String content, final boolean windows) {
    final String best =
        better(
            content,
            content,
            PathFolds.fold(content, false),
            folded -> PathFolds.unfold(folded, false));
    return windows
        ? better(
            best, content, PathFolds.fold(content, true), folded -> PathFolds.unfold(folded, true))
        : best;
  }

  private static String better(
      final String best,
      final String content,
      final String candidate,
      final UnaryOperator<String> unfold) {
    return candidate.length() < best.length() && unfold.apply(candidate).equals(content)
        ? candidate
        : best;
  }

  private static String withoutIndexRows(final String content) {
    return Rows.of(content).map(LosslessFolds::keepOthers).join();
  }

  private static List<String> keepOthers(final List<String> rows) {
    return rows.stream().filter(row -> !INDEX_ROW.matcher(row).matches()).toList();
  }
}
