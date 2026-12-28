// Ported from Headroom 0.46.0: headroom/transforms/cross_turn_dedup.py
// Copyright 2025 Headroom Contributors. Licensed under the Apache License, Version 2.0.
package io.github.ghiloufibg.svigrum.transforms;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Replaces lines that an earlier message already shows by a reference to that message. */
final class RepeatedPassages {
  private static final int MIN_LINES = 3;
  private static final int MIN_CHARACTERS = 40;
  private static final int MAX_CANDIDATES = 16;
  private static final int MAX_DIGITS = 18;
  private static final int ANCHOR = 20;
  private static final Set<String> TRIVIAL =
      Set.of(
          "return",
          "pass",
          "else:",
          "try:",
          "except:",
          "finally:",
          "break",
          "continue",
          "});",
          "})",
          "],",
          "),",
          "\"\"\"",
          "'''",
          "...");

  private RepeatedPassages() {}

  /**
   * @param message the index of the message that holds this text
   * @param isFixed whether the text must not change; later texts may still refer to it
   */
  record Passage(String text, int message, boolean isFixed) {}

  record Result(List<String> texts, int replaced) {}

  /** A line, without the number that tools put before it. */
  private record Line(String source, long number, String key, String content) {
    static final long NONE = -1;

    static Line of(final String source) {
      int digits = 0;
      while (digits < source.length()
          && digits <= MAX_DIGITS
          && source.charAt(digits) >= (digits == 0 ? '1' : '0')
          && source.charAt(digits) <= '9') {
        digits++;
      }
      return digits == 0
              || digits > MAX_DIGITS
              || digits == source.length()
              || (source.charAt(digits) != ':' && source.charAt(digits) != '\t')
          ? new Line(source, NONE, source, source)
          : new Line(
              source,
              Long.parseLong(source.substring(0, digits)),
              source.substring(digits),
              source.substring(digits + 1));
    }

    boolean isTrivial() {
      final String text = PythonText.strip(content);
      return PythonText.length(text) < 4 || TRIVIAL.contains(text);
    }
  }

  private record Place(int passage, int line) {}

  private record Match(int length, int passage, long shift) {}

  static Result replace(final List<Passage> passages) {
    final List<List<Line>> all =
        passages.stream()
            .map(passage -> PythonText.lines(passage.text()).stream().map(Line::of).toList())
            .toList();
    // Lines that only old passages have need no place in the index.
    final Set<String> wanted = new HashSet<>();
    for (int i = 0; i < all.size(); i++) {
      if (!passages.get(i).isFixed()) {
        all.get(i).forEach(line -> wanted.add(line.key()));
      }
    }
    final Map<String, List<Place>> index = new HashMap<>();
    final List<List<Line>> shown = new ArrayList<>();
    final List<String> texts = new ArrayList<>();
    int replaced = 0;
    for (final Passage passage : passages) {
      final List<Line> lines = all.get(shown.size());
      if (passage.isFixed()) {
        addTo(index, shown.size(), lines, wanted);
        shown.add(lines);
        texts.add(passage.text());
        continue;
      }
      final List<Line> kept = new ArrayList<>();
      final List<String> out = new ArrayList<>();
      int i = 0;
      while (i < lines.size()) {
        final Match match = longestMatch(lines, i, index, shown);
        final String reference =
            match.length() < MIN_LINES
                ? null
                : reference(
                    lines.subList(i, i + match.length()),
                    passages.get(match.passage()).message(),
                    match.shift());
        if (reference == null) {
          out.add(lines.get(i).source());
          kept.add(lines.get(i));
          i++;
        } else {
          out.add(reference);
          for (final int end = i + match.length(); i < end; i++) {
            kept.add(null);
          }
          replaced++;
        }
      }
      addTo(index, shown.size(), kept, wanted);
      shown.add(kept);
      texts.add(String.join("\n", out));
    }
    return new Result(texts, replaced);
  }

  private static void addTo(
      final Map<String, List<Place>> index,
      final int passage,
      final List<Line> lines,
      final Set<String> wanted) {
    for (int i = 0; i < lines.size(); i++) {
      final Line line = lines.get(i);
      if (line != null && wanted.contains(line.key()) && !line.isTrivial()) {
        final List<Place> places = index.computeIfAbsent(line.key(), key -> new ArrayList<>());
        if (places.size() < MAX_CANDIDATES) {
          places.add(new Place(passage, i));
        }
      }
    }
  }

  private static Match longestMatch(
      final List<Line> lines,
      final int start,
      final Map<String, List<Place>> index,
      final List<List<Line>> shown) {
    Match best = new Match(0, 0, 0);
    for (final Place place : index.getOrDefault(lines.get(start).key(), List.of())) {
      final Match match = match(lines, start, shown.get(place.passage()), place);
      if (match.length() > best.length()) {
        best = match;
      }
    }
    return best;
  }

  private static Match match(
      final List<Line> lines, final int start, final List<Line> other, final Place place) {
    long shift = 0;
    boolean shifted = false;
    int length = 0;
    while (start + length < lines.size() && place.line() + length < other.size()) {
      final Line a = lines.get(start + length);
      final Line b = other.get(place.line() + length);
      if (b == null || !a.key().equals(b.key())) {
        break;
      }
      if (a.number() != Line.NONE && b.number() != Line.NONE) {
        if (shifted && shift != a.number() - b.number()) {
          break;
        }
        shift = a.number() - b.number();
        shifted = true;
      } else if (!a.source().equals(b.source())) {
        break;
      }
      length++;
    }
    return new Match(length, place.passage(), shift);
  }

  /** The text that stands for some lines, or {@code null} when it would not be shorter. */
  private static String reference(final List<Line> lines, final int message, final long shift) {
    final String anchor =
        lines.stream()
            .filter(line -> !PythonText.isBlank(line.source()))
            .findFirst()
            .map(line -> PythonText.strip(line.content()))
            .orElse("");
    final String reference =
        "[↑"
            + lines.size()
            + "L same as msg "
            + message
            + (shift == 0 ? "" : " " + (shift > 0 ? "+" : "") + shift + "L")
            + ": "
            + PythonText.quoted(
                PythonText.length(anchor) > ANCHOR
                    ? PythonText.head(anchor, ANCHOR - 3) + "..."
                    : anchor)
            + "]";
    final String original = String.join("\n", lines.stream().map(Line::source).toList());
    return PythonText.length(original) >= MIN_CHARACTERS && bytes(reference) < bytes(original)
        ? reference
        : null;
  }

  private static int bytes(final String text) {
    return text.getBytes(StandardCharsets.UTF_8).length;
  }
}
