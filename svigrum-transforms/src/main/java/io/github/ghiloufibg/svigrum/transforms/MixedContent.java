// Ported from Headroom 0.46.0: headroom/transforms/mixed_content.py
// Copyright 2025 Headroom Contributors. Licensed under the Apache License, Version 2.0.
package io.github.ghiloufibg.svigrum.transforms;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Recognises texts that hold several kinds of content, and splits them into sections. */
final class MixedContent {
  private static final int MANY_SENTENCES = 5;
  private static final Pattern FENCE = PythonText.regex("^```([^\\n`]*)$", Pattern.MULTILINE);
  private static final Pattern JSON_START =
      PythonText.regex(
          "^[\\t\\x0b-\\r\\x1c-\\x20\\x85\\xa0\\u1680\\u2000-\\u200a\\u2028\\u2029\\u202f"
              + "\\u205f\\u3000]*[\\[{]",
          Pattern.MULTILINE);
  private static final Pattern NUMBERED_ROW = PythonText.regex("^\\S+:\\d+:", Pattern.MULTILINE);
  private static final Pattern SENTENCE = PythonText.regex("[A-Z][a-z]+\\s+\\w+\\s+\\w+");

  private MixedContent() {}

  /**
   * @param language the language named after the opening fence of a code block
   * @param lines the lines of the source that this section replaces
   * @param isAlone whether the section must not be joined with the next one
   */
  record Section(
      String content,
      ContentType type,
      String language,
      int firstLine,
      int lastLine,
      boolean isAlone,
      List<String> lines) {
    boolean isCodeBlock() {
      return language != null;
    }

    /** The section with the fences around a code block, if it is one. */
    String source() {
      return isCodeBlock()
          ? String.join("\n", lines.subList(firstLine, Math.min(lastLine + 1, lines.size())))
          : content;
    }

    private Section plus(final Section next) {
      return new Section(
          content + "\n" + next.content, type, null, firstLine, next.lastLine, false, lines);
    }
  }

  static boolean isMixed(final String content) {
    int kinds = FENCE.matcher(content).find() ? 1 : 0;
    kinds += JSON_START.matcher(content).find() ? 1 : 0;
    kinds += SENTENCE.matcher(content).results().limit(MANY_SENTENCES + 1L).count() > 5 ? 1 : 0;
    final List<String> lines = PythonText.lines(content);
    kinds +=
        NUMBERED_ROW.matcher(content).find()
                || lines.stream().anyMatch(ContentDetector::isSearchRow)
            ? 1
            : 0;
    return kinds > 1 || (kinds == 1 && holdsJsonAndText(lines));
  }

  private static boolean holdsJsonAndText(final List<String> lines) {
    final JsonBlocks blocks = new JsonBlocks(lines);
    for (int i = 0; i < lines.size(); i++) {
      final int end = blocks.end(i);
      if (end >= 0
          && PythonJson.isValid(String.join("\n", lines.subList(i, end + 1)))
          && (hasText(lines.subList(0, i)) || hasText(lines.subList(end + 1, lines.size())))) {
        return true;
      }
    }
    return false;
  }

  private static boolean hasText(final List<String> lines) {
    return lines.stream().anyMatch(line -> !PythonText.isBlank(line));
  }

  /** Splits a text. Lines with one of the {@code isolated} strings become sections of their own. */
  static List<Section> split(final String content, final Collection<String> isolated) {
    final List<String> lines = PythonText.lines(content);
    final JsonBlocks blocks = new JsonBlocks(lines);
    final List<Section> sections = new ArrayList<>();
    int i = 0;
    while (i < lines.size()) {
      final Section section = next(lines, i, blocks, isolated);
      if (section.type() != ContentType.PLAIN_TEXT
          || section.isAlone()
          || !PythonText.isBlank(section.content())) {
        add(sections, section);
      }
      i = section.lastLine() + 1;
    }
    return sections;
  }

  private static void add(final List<Section> sections, final Section section) {
    final Section last = sections.isEmpty() ? null : sections.getLast();
    if (last != null
        && isPlain(last)
        && isPlain(section)
        && section.firstLine() == last.lastLine() + 1) {
      sections.set(sections.size() - 1, last.plus(section));
    } else {
      sections.add(section);
    }
  }

  private static boolean isPlain(final Section section) {
    return section.type() == ContentType.PLAIN_TEXT && !section.isAlone();
  }

  private static Section next(
      final List<String> lines,
      final int start,
      final JsonBlocks blocks,
      final Collection<String> isolated) {
    final String line = lines.get(start);
    if (contains(line, isolated)) {
      return section(lines, ContentType.PLAIN_TEXT, start, start, true);
    }
    final Matcher fence = FENCE.matcher(line);
    if (fence.lookingAt()) {
      return codeBlock(lines, start, fence.group(1));
    }
    final int jsonEnd = blocks.end(start);
    if (jsonEnd >= 0) {
      final boolean valid =
          PythonJson.isValid(String.join("\n", lines.subList(start, jsonEnd + 1)));
      return section(
          lines, valid ? ContentType.JSON_ARRAY : ContentType.PLAIN_TEXT, start, jsonEnd, !valid);
    }
    int end = start + 1;
    if (isSearchRow(line)) {
      while (end < lines.size() && isSearchRow(lines.get(end))) {
        end++;
      }
      return section(lines, ContentType.SEARCH_RESULTS, start, end - 1, false);
    }
    while (end < lines.size()
        && !FENCE.matcher(lines.get(end)).lookingAt()
        && !JsonBlocks.startsBlock(lines.get(end))
        && !isSearchRow(lines.get(end))
        && !contains(lines.get(end), isolated)) {
      end++;
    }
    return section(lines, ContentType.PLAIN_TEXT, start, end - 1, false);
  }

  private static Section codeBlock(
      final List<String> lines, final int start, final String description) {
    int end = start + 1;
    while (end < lines.size() && !lines.get(end).startsWith("```")) {
      end++;
    }
    final List<String> words = PythonText.words(description);
    return new Section(
        String.join("\n", lines.subList(start + 1, end)),
        ContentType.SOURCE_CODE,
        words.isEmpty() ? "unknown" : words.getFirst(),
        start,
        end,
        true,
        lines);
  }

  private static Section section(
      final List<String> lines,
      final ContentType type,
      final int first,
      final int last,
      final boolean isAlone) {
    return new Section(
        String.join("\n", lines.subList(first, last + 1)), type, null, first, last, isAlone, lines);
  }

  private static boolean contains(final String line, final Collection<String> isolated) {
    return isolated.stream().anyMatch(line::contains);
  }

  private static boolean isSearchRow(final String line) {
    return ContentDetector.isSearchRow(line)
        || (line.indexOf(':') > 0
            && !Clocks.startsWithTime(line)
            && NUMBERED_ROW.matcher(line).lookingAt());
  }

  /** Finds where a JSON document that starts on some line ends, by counting its brackets. */
  private static final class JsonBlocks {
    private final List<String> lines;
    private final Balance[] outsideString;
    private final Balance[] insideString;

    JsonBlocks(final List<String> lines) {
      this.lines = lines;
      outsideString = new Balance[lines.size()];
      insideString = new Balance[lines.size()];
    }

    private record Balance(int brackets, int braces, boolean inString) {}

    static boolean startsBlock(final String line) {
      final String text = PythonText.stripStart(line);
      return text.startsWith("[") || text.startsWith("{");
    }

    int end(final int start) {
      if (!startsBlock(lines.get(start))) {
        return -1;
      }
      int brackets = 0;
      int braces = 0;
      boolean inString = false;
      for (int i = start; i < lines.size(); i++) {
        final Balance[] known = inString ? insideString : outsideString;
        if (known[i] == null) {
          known[i] = balance(lines.get(i), inString);
        }
        brackets += known[i].brackets();
        braces += known[i].braces();
        inString = known[i].inString();
        if (brackets <= 0 && braces <= 0) {
          return i;
        }
      }
      return -1;
    }

    private static Balance balance(final String line, final boolean startsInString) {
      int brackets = 0;
      int braces = 0;
      boolean inString = startsInString;
      for (int i = 0; i < line.length(); i++) {
        final char c = line.charAt(i);
        if (c == '"') {
          inString = !inString;
        } else if (inString) {
          i += c == '\\' ? 1 : 0;
        } else {
          brackets += c == '[' ? 1 : c == ']' ? -1 : 0;
          braces += c == '{' ? 1 : c == '}' ? -1 : 0;
        }
      }
      return new Balance(brackets, braces, inString);
    }
  }
}
