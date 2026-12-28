// Ported from Headroom 0.46.0: headroom/transforms/recursive_json.py
// Copyright 2025 Headroom Contributors. Licensed under the Apache License, Version 2.0.
package io.github.ghiloufibg.svigrum.transforms;

import io.github.ghiloufibg.svigrum.core.json.Json;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Deque;
import java.util.List;
import java.util.Optional;
import java.util.function.Function;
import java.util.function.ToIntFunction;

/** Finds the JSON documents inside a text. */
final class EmbeddedJson {
  private static final int BUDGET_PER_CHARACTER = 4;
  private static final int SMALLEST_BUDGET = 4096;
  private static final double RECORD_SHARE = 0.8;
  private static final int UNKNOWN = -2;
  private static final int UNBALANCED = -1;

  private EmbeddedJson() {}

  record Span(int start, int end) {
    String of(final String text) {
      return text.substring(start, end);
    }
  }

  /** {@code complete} is false when the search was given up, so documents may be missing. */
  record Found(List<Span> spans, boolean complete) {}

  record Replacement(String text, boolean isReversible) {}

  private static final class Scan {
    private final String text;
    private final int[] ends;
    private final List<Span> outermost = new ArrayList<>();
    private boolean complete = true;
    private long steps;

    Scan(final String text) {
      this.text = text;
      ends = new int[text.length()];
      Arrays.fill(ends, UNKNOWN);
      final long budget = budget(text);
      int i = 0;
      while (i < text.length()) {
        if (isOpening(text.charAt(i))) {
          if (ends[i] == UNKNOWN) {
            if (steps >= budget) {
              complete = false;
              return;
            }
            scanFrom(i);
          }
          if (ends[i] >= 0) {
            outermost.add(new Span(i, ends[i]));
            i = ends[i];
            continue;
          }
        }
        i++;
      }
    }

    private void scanFrom(final int start) {
      final Deque<Integer> open = new ArrayDeque<>();
      boolean inString = false;
      for (int i = start; i < text.length(); i++) {
        steps++;
        final char c = text.charAt(i);
        if (c == '"') {
          inString = !inString;
        } else if (inString) {
          if (c == '\\') {
            i++;
            steps++;
          }
        } else if (isOpening(c)) {
          open.push(i);
        } else if (c == ']' || c == '}') {
          if (text.charAt(open.element()) != (c == ']' ? '[' : '{')) {
            break;
          }
          ends[open.pop()] = i + 1;
          if (open.isEmpty()) {
            return;
          }
        }
      }
      open.forEach(position -> ends[position] = UNBALANCED);
    }

    private static boolean isOpening(final char c) {
      return c == '[' || c == '{';
    }
  }

  private static long budget(final String text) {
    return (long) BUDGET_PER_CHARACTER * text.length() + SMALLEST_BUDGET;
  }

  /** The objects and arrays in a text that are valid JSON and not part of another one. */
  static Found documents(final String text) {
    final Scan scan = new Scan(text);
    final List<Span> documents = new ArrayList<>();
    final long budget = budget(text);
    long parsed = 0;
    int covered = 0;
    if (!scan.complete) {
      return new Found(documents, false);
    }
    for (int i = 0; i < text.length(); i++) {
      if (scan.ends[i] < 0 || i < covered) {
        continue;
      }
      final Span span = new Span(i, scan.ends[i]);
      parsed += span.end() - span.start();
      if (parsed > budget) {
        return new Found(documents, false);
      }
      try {
        if (PythonJson.parse(span.of(text)).isPresent()) {
          documents.add(span);
          covered = span.end();
        }
      } catch (final PythonJson.TooDeepException e) {
        return new Found(documents, false);
      }
    }
    return new Found(documents, true);
  }

  /** The documents that prose compression must not touch. */
  static List<Span> protectedSpans(final String text) {
    final Found found = documents(text);
    if (!found.complete()) {
      return List.of(new Span(0, text.length()));
    }
    if (found.spans().size() == 1) {
      final Span only = found.spans().getFirst();
      if (PythonText.isBlank(text.substring(0, only.start()))
          && PythonText.isBlank(text.substring(only.end()))) {
        return found.spans();
      }
    }
    return found.spans().stream().filter(span -> holdsRecords(span.of(text))).toList();
  }

  static boolean holdsRecords(final String text) {
    try {
      return PythonJson.parse(text).filter(EmbeddedJson::holdsRecords).isPresent();
    } catch (final PythonJson.TooDeepException e) {
      return false;
    }
  }

  private static boolean holdsRecords(final Json value) {
    return switch (value) {
      case Json.Arr(final List<Json> items) ->
          (items.size() > 1
                  && items.stream().filter(Json.Obj.class::isInstance).count()
                      >= RECORD_SHARE * items.size())
              || items.stream().anyMatch(EmbeddedJson::holdsRecords);
      case final Json.Obj object ->
          object.members().values().stream().anyMatch(EmbeddedJson::holdsRecords);
      default -> false;
    };
  }

  /** Replaces the lists of records inside a text, if that makes it shorter. */
  static Optional<Replacement> replace(
      final String content,
      final Function<String, Optional<Replacement>> compress,
      final ToIntFunction<String> tokens) {
    final List<Span> spans = new Scan(content).outermost;
    if (spans.isEmpty()
        || (spans.size() == 1
            && spans.getFirst().start() == 0
            && spans.getFirst().end() == PythonText.strip(content).length())) {
      return Optional.empty();
    }
    final StringBuilder out = new StringBuilder();
    boolean reversible = true;
    int copied = 0;
    for (final Span span : spans) {
      final String original = span.of(content);
      if (original.contains("<<ccr:") || !holdsRecords(original)) {
        continue;
      }
      final Optional<Replacement> shorter =
          compress
              .apply(original)
              .filter(found -> tokens.applyAsInt(found.text()) < tokens.applyAsInt(original));
      if (shorter.isPresent()) {
        out.append(content, copied, span.start()).append(shorter.get().text());
        reversible &= shorter.get().isReversible();
        copied = span.end();
      }
    }
    if (copied == 0) {
      return Optional.empty();
    }
    final String text = out.append(content.substring(copied)).toString();
    return tokens.applyAsInt(text) < tokens.applyAsInt(content)
        ? Optional.of(new Replacement(text, reversible))
        : Optional.empty();
  }
}
