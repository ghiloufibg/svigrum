// Ported from Headroom 0.46.0: headroom/transforms/content_detector.py
// Copyright 2025 Headroom Contributors. Licensed under the Apache License, Version 2.0.
package io.github.ghiloufibg.svigrum.transforms;

import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;
import java.util.regex.Pattern;

/** Recognises TOML, INI and YAML files. */
final class ConfigDetector {
  private static final int LINES = 200;
  private static final int FRONT_MATTER_LINES = 60;
  private static final int MAX_PARSED_LENGTH = 1_000_000;
  private static final int MAX_WORDS = 8;
  private static final Pattern SECTION = PythonText.regex("^\\s*\\[\\[?[\\w.\\-\"' ]+\\]\\]?\\s*$");
  private static final Pattern TOML_ENTRY =
      PythonText.regex("^\\s*(?:[\\w.\\-]+|\"[^\"]+\"|'[^']+')\\s*=\\s*\\S");
  private static final Pattern INI_ENTRY =
      PythonText.regex("^\\s*[\\w.\\-@](?:[\\w.\\-@ ]*[\\w.\\-@])?\\s*[=:]");
  private static final Pattern YAML_KEY =
      PythonText.regex("^\\s*(?:-\\s+)?(?:[\\w.\\-/]+|\"[^\"]+\"|'[^']+')\\s*:(?:\\s|$)");
  private static final Pattern YAML_ITEM = PythonText.regex("^\\s*-\\s+\\S");
  private static final Pattern YAML_MARK = PythonText.regex("^---\\s*$|^\\.\\.\\.\\s*$");
  private static final Pattern COMMENT = PythonText.regex("^\\s*[#;]");

  private ConfigDetector() {}

  static Optional<Detection> detect(final String content) {
    final String start = PythonText.stripStart(content);
    if (start.isEmpty() || start.charAt(0) == '{' || start.charAt(0) == '<') {
      return Optional.empty();
    }
    final List<String> lines = PythonText.firstLines(content, LINES);
    final List<String> body =
        lines.stream()
            .filter(line -> !PythonText.isBlank(line) && !COMMENT.matcher(line).lookingAt())
            .toList();
    if (body.size() < 3) {
      return Optional.empty();
    }
    return sections(content, body)
        .or(() -> isFrontMatterOfProse(lines) ? Optional.empty() : yaml(body));
  }

  private static Optional<Detection> sections(final String content, final List<String> body) {
    final long sections = count(body, line -> SECTION.matcher(line).lookingAt());
    if (sections == 0) {
      return Optional.empty();
    }
    final long entries = count(body, ConfigDetector::isEntry);
    final double share = (double) (sections + entries) / body.size();
    if (entries < 2 || share < 0.6) {
      return Optional.empty();
    }
    final double confidence = Math.min(0.95, 0.7 + share * 0.25);
    return format(content)
        .map(format -> Detection.of(ContentType.STRUCTURED_CONFIG, confidence, format));
  }

  private static boolean isEntry(final String line) {
    return TOML_ENTRY.matcher(line).lookingAt()
        || INI_ENTRY.matcher(line).lookingAt()
        || isIndentedDelimiter(line);
  }

  /** A line with nothing but spaces, at least one a plain space, before its delimiter. */
  private static boolean isIndentedDelimiter(final String line) {
    final String start = PythonText.stripStart(line);
    return (start.startsWith("=") || start.startsWith(":"))
        && line.lastIndexOf(' ', line.length() - start.length()) >= 0;
  }

  private static Optional<Detection.Format> format(final String content) {
    if (PythonText.length(content) > MAX_PARSED_LENGTH) {
      return Optional.empty();
    }
    if (Toml.read(content).isPresent()) {
      return Optional.of(Detection.Format.TOML);
    }
    return isIni(content) ? Optional.of(Detection.Format.INI) : Optional.empty();
  }

  /** Whether every line is a section, an entry, a comment or a continued value. */
  static boolean isIni(final String content) {
    boolean inSection = false;
    boolean named = false;
    boolean inEntry = false;
    int entryIndent = 0;
    for (final String line : PythonText.lines(content)) {
      final String text = PythonText.strip(line);
      if (text.isEmpty() || text.startsWith("#") || text.startsWith(";")) {
        continue;
      }
      final int indent = line.length() - PythonText.stripStart(line).length();
      if (inEntry && indent > entryIndent) {
        continue;
      }
      entryIndent = indent;
      final int close = text.lastIndexOf(']');
      if (text.startsWith("[") && close > 1) {
        inSection = true;
        named |= !text.substring(1, close).equals("DEFAULT");
        inEntry = false;
      } else if (inSection && firstDelimiter(text) > 0) {
        inEntry = true;
      } else {
        return false;
      }
    }
    return named;
  }

  private static int firstDelimiter(final String text) {
    final int equals = text.indexOf('=');
    final int colon = text.indexOf(':');
    return equals < 0 ? colon : colon < 0 ? equals : Math.min(equals, colon);
  }

  private static boolean isFrontMatterOfProse(final List<String> lines) {
    if (!PythonText.strip(lines.getFirst()).equals("---")) {
      return false;
    }
    for (int i = 1; i < Math.min(lines.size(), FRONT_MATTER_LINES); i++) {
      final String mark = PythonText.strip(lines.get(i));
      if (mark.equals("---") || mark.equals("...")) {
        final List<String> tail =
            lines.subList(i + 1, lines.size()).stream()
                .filter(line -> !PythonText.isBlank(line))
                .toList();
        return !tail.isEmpty()
            && (double) count(tail, ConfigDetector::isYamlRow) / tail.size() < 0.3;
      }
    }
    return false;
  }

  private static boolean isYamlRow(final String line) {
    return YAML_KEY.matcher(line).lookingAt() || YAML_ITEM.matcher(line).lookingAt();
  }

  private static Optional<Detection> yaml(final List<String> body) {
    final long keys = count(body, line -> YAML_KEY.matcher(line).lookingAt());
    final long items = count(body, ConfigDetector::isYamlRow) - keys;
    final long marks = count(body, line -> YAML_MARK.matcher(PythonText.strip(line)).lookingAt());
    final double share = (double) (keys + items + marks) / body.size();
    if (keys < 3
        || share < 0.6
        || (double) TableDetector.sentenceEnds(body) / body.size() >= 0.5
        || averageWords(body) > MAX_WORDS) {
      return Optional.empty();
    }
    final Set<Integer> indents = new HashSet<>();
    body.stream()
        .filter(ConfigDetector::isYamlRow)
        .forEach(line -> indents.add(PythonText.leadingSpaces(line)));
    return indents.size() < 2 && marks == 0 && items < 3
        ? Optional.empty()
        : Optional.of(
            Detection.of(
                ContentType.STRUCTURED_CONFIG,
                Math.min(0.9, 0.55 + share * 0.35),
                Detection.Format.YAML));
  }

  private static double averageWords(final List<String> lines) {
    return (double) lines.stream().mapToInt(line -> PythonText.words(line).size()).sum()
        / lines.size();
  }

  private static long count(final List<String> lines, final Predicate<String> condition) {
    return lines.stream().filter(condition).count();
  }
}
