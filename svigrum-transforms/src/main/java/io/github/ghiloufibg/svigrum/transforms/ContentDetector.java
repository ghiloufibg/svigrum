// Ported from Headroom 0.46.0: headroom/transforms/content_detector.py
// Copyright 2025 Headroom Contributors. Licensed under the Apache License, Version 2.0.
package io.github.ghiloufibg.svigrum.transforms;

import io.github.ghiloufibg.svigrum.core.json.Json;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Tells what kind of content a text is, from its first lines. */
public final class ContentDetector {
  private static final int DIFF_LINES = 500;
  private static final int SEARCH_LINES = 100;
  private static final int LOG_LINES = 200;
  private static final int CODE_LINES = 100;
  private static final int HTML_CHARACTERS = 3000;
  private static final double JSON_MIN_SHARE = 0.6;
  private static final Pattern ENVELOPE =
      PythonText.regex(
          "\\A\\s*(?:<returncode>\\s*-?\\d+\\s*</returncode>\\s*)?"
              + "<(?<tag>output|stdout|stderr|tool_result|result)>\\n?"
              + "(?<body>.*?)\\n?</\\k<tag>>\\s*\\z",
          Pattern.DOTALL);

  private static final Pattern DIFF_HEADER =
      PythonText.regex(
          "^(diff --git|diff --combined |diff --cc |--- a/"
              + "|@@\\s+-\\d+,\\d+\\s+\\+\\d+,\\d+\\s+@@"
              + "|@@@+\\s+-\\d+(?:,\\d+)?\\s+(?:-\\d+(?:,\\d+)?\\s+)+\\+\\d+(?:,\\d+)?\\s+@@@+)");

  private static final Pattern DOCTYPE = html("^\\s*<!doctype\\s+html");
  private static final Pattern HTML_TAG = html("<html[\\s>]");
  private static final Pattern HEAD_TAG = html("<head[\\s>]");
  private static final Pattern BODY_TAG = html("<body[\\s>]");
  private static final Pattern STRUCTURAL_TAG =
      html("<(div|span|script|style|link|meta|nav|header|footer|aside|article|section|main)[\\s>]");

  private static final Pattern SEARCH_ROW = PythonText.regex("^[^\\s:]+:\\d+[:-]");
  private static final Pattern CONTEXT_ROW = PythonText.regex("^([^\\s:]+?)-\\d+-");

  private static final List<Pattern> LOG_ROWS =
      List.of(
          log("\\b(ERROR|FAIL|FAILED|FATAL|CRITICAL)\\b", Pattern.CASE_INSENSITIVE),
          log("\\b(WARN|WARNING)\\b", Pattern.CASE_INSENSITIVE),
          log("\\b(INFO|DEBUG|TRACE)\\b", Pattern.CASE_INSENSITIVE),
          log("^\\s*\\d{4}-\\d{2}-\\d{2}", 0),
          log("^\\s*\\[\\d{2}:\\d{2}:\\d{2}\\]", 0),
          log("^={3,}|^-{3,}", 0),
          log("^\\s*PASSED|^\\s*FAILED|^\\s*SKIPPED", 0),
          log("^npm ERR!|^yarn error|^cargo error", 0),
          log("Traceback \\(most recent call last\\)", 0),
          log("^\\w*(Error|Exception):", 0),
          log("^\\s*at\\s+[\\w.$/]+\\(", 0),
          log("^\\s*at async \\S", 0),
          log("^(panic|fatal error): ", 0),
          log("^goroutine \\d+ \\[", 0),
          log("^\\t\\S+\\.go:\\d+ \\+0x", 0),
          log("^thread '[^']*' panicked at", 0),
          log("^stack backtrace:", 0),
          log("^\\s+\\d+: \\S", 0),
          log("^\\s+at \\S+:\\d+:\\d+$", 0),
          log("^Unhandled exception\\.", 0),
          log("^\\s*at .+\\) in .+:line \\d+", 0),
          log("^Caused by: ", 0),
          log("^\\s*\\.\\.\\. \\d+ more$", 0),
          log("^<!\\[LOG\\[", 0));

  private static final List<List<Pattern>> CODE_ROWS =
      List.of(
          code(
              "^\\s*(def|class|import|from|async def)\\s+\\w+",
              "^\\s*@\\w+",
              "^\\s*\"\"\"",
              "^\\s*if __name__\\s*=="),
          code(
              "^\\s*(function|const|let|var|class|import|export)\\s+",
              "^\\s*(async\\s+function|=>\\s*\\{)",
              "^\\s*module\\.exports"),
          code(
              "^\\s*(interface|type|enum|namespace)\\s+\\w+",
              ":\\s*(string|number|boolean|any|void)\\b"),
          code("^\\s*(func|type|package|import)\\s+", "^\\s*func\\s+\\([^)]+\\)\\s+\\w+"),
          code("^\\s*(fn|struct|enum|impl|mod|use|pub)\\s+", "^\\s*#\\["),
          code(
              "^\\s*(public|private|protected)\\s+(class|interface|enum)",
              "^\\s*@\\w+",
              "^\\s*package\\s+[\\w.]+;"),
          code(
              "^\\s*using\\s+[\\w.]+\\s*;",
              "^\\s*namespace\\s+[\\w.]+",
              "^\\s*(public|private|protected|internal|sealed|static|abstract|partial)\\s+"
                  + "(class|struct|record|interface|enum)\\b",
              "^.*\\b(get|set|init);"),
          code(
              "<\\?php\\b",
              "^\\s*namespace\\s+[\\w\\\\]+\\s*;",
              "^\\s*use\\s+[\\w\\\\]+(\\s+as\\s+\\w+)?\\s*;",
              "^\\s*(public|private|protected|static|abstract|final)?\\s*function\\s+\\w+\\s*\\(",
              "\\$this->"));

  private static final List<String> GIT_STATUS_STARTS =
      List.of("On branch ", "HEAD detached at ", "HEAD detached from ");
  private static final String UNTRACKED = "Untracked files:";
  private static final List<String> GIT_STATUS_SECTIONS =
      List.of(
          "Changes to be committed:",
          "Changes not staged for commit:",
          UNTRACKED,
          "Unmerged paths:");
  private static final Pattern GIT_STATUS_ENTRY =
      PythonText.regex(
          "^\\s+(?:new file|modified|deleted|renamed|copied|typechange|both modified|both added"
              + "|both deleted|added by us|deleted by us|added by them|deleted by them):\\s+\\S");

  private ContentDetector() {}

  /** Looks through the tags in which an agent may have wrapped the output of a command. */
  public static Detection detectUnwrapped(final String content, final Models.KindModel model) {
    final String body = withoutEnvelope(content);
    return gitStatus(body)
        .or(() -> model.kind(body).map(kind -> checked(body, kind)))
        .orElseGet(() -> detect(body));
  }

  /** Corrects what the model is known to confuse. */
  private static Detection checked(final String body, final ContentType kind) {
    final Detection found =
        Detection.of(
            kind == ContentType.PLAIN_TEXT && UnifiedDiff.matches(body)
                ? ContentType.GIT_DIFF
                : kind,
            1);
    return switch (found.type()) {
      case HTML -> log(body).or(() -> search(body)).orElse(found);
      case SOURCE_CODE ->
          ConfigDetector.detect(body).filter(config -> config.confidence() >= 0.7).orElse(found);
      case PLAIN_TEXT -> {
        final Detection guess = detect(body);
        yield guess.is(ContentType.PLAIN_TEXT) ? found : guess;
      }
      default -> found;
    };
  }

  static String withoutEnvelope(final String content) {
    if (content.indexOf('<') < 0) {
      return content;
    }
    final Matcher matcher = ENVELOPE.matcher(content);
    return matcher.lookingAt() && !PythonText.isBlank(matcher.group("body"))
        ? matcher.group("body")
        : content;
  }

  public static Detection detect(final String content) {
    if (PythonText.isBlank(content)) {
      return Detection.of(ContentType.PLAIN_TEXT, 0);
    }
    return json(content)
        .or(() -> diff(content).filter(found -> found.confidence() >= 0.7))
        .or(() -> html(content, HTML_CHARACTERS).filter(found -> found.confidence() >= 0.7))
        .or(() -> gitStatus(content))
        .or(() -> search(content).filter(found -> found.confidence() >= 0.6))
        .or(() -> log(content).filter(found -> found.confidence() >= 0.5))
        .or(() -> TableDetector.detect(content).filter(found -> found.confidence() >= 0.6))
        .or(() -> ConfigDetector.detect(content).filter(found -> found.confidence() >= 0.6))
        .or(() -> code(content).filter(found -> found.confidence() >= 0.5))
        .or(() -> TableDetector.fixedWidth(content))
        .orElse(Detection.of(ContentType.PLAIN_TEXT, 0.5));
  }

  static Optional<Detection> gitStatus(final String content) {
    if (GIT_STATUS_STARTS.stream().noneMatch(content::startsWith)) {
      return Optional.empty();
    }
    String section = "";
    boolean listsPath = false;
    final List<String> lines = PythonText.linesWithoutEnds(content);
    for (final String line : lines.subList(1, lines.size())) {
      if (GIT_STATUS_SECTIONS.contains(line)) {
        section = line;
      } else if (section.equals(UNTRACKED)) {
        listsPath |= line.startsWith("\t") && !PythonText.isBlank(line);
      } else if (!section.isEmpty()) {
        listsPath |= GIT_STATUS_ENTRY.matcher(line).lookingAt();
      }
    }
    return listsPath
        ? Optional.of(Detection.of(ContentType.TABULAR, 1, Detection.Format.GIT_STATUS))
        : Optional.empty();
  }

  private static Optional<Detection> json(final String content) {
    final String text = PythonText.strip(content);
    try {
      return bulkJson(text)
          .filter(value -> value instanceof Json.Arr || value instanceof Json.Obj)
          .map(value -> Detection.of(ContentType.JSON_ARRAY, jsonConfidence(value)));
    } catch (final PythonJson.TooDeepException e) {
      return Optional.empty();
    }
  }

  private static double jsonConfidence(final Json value) {
    return switch (value) {
      case Json.Arr(final List<Json> items) ->
          !items.isEmpty() && items.stream().allMatch(Json.Obj.class::isInstance) ? 1 : 0.8;
      default -> 0.9;
    };
  }

  private static Optional<Json> bulkJson(final String text) {
    final Optional<Json> whole = PythonJson.parse(text);
    if (whole.isPresent()) {
      return whole;
    }
    if (text.startsWith("{")) {
      final Optional<Json> objects = consecutiveObjects(text);
      if (objects.isPresent()) {
        return objects;
      }
    }
    int start = 0;
    while (start < text.length() && text.charAt(start) != '{' && text.charAt(start) != '[') {
      start++;
    }
    if (start == text.length()) {
      return Optional.empty();
    }
    final int from = start;
    return PythonJson.decode(text, from)
        .filter(
            found ->
                PythonText.length(text.substring(from, found.end()))
                    >= PythonText.length(text) * JSON_MIN_SHARE)
        .map(PythonJson.Decoded::value);
  }

  private static Optional<Json> consecutiveObjects(final String text) {
    final List<Json> objects = new ArrayList<>();
    int position = 0;
    while (position < text.length()) {
      if (PythonText.isSpace(text.charAt(position))) {
        position++;
        continue;
      }
      final Optional<PythonJson.Decoded> next = PythonJson.decode(text, position);
      if (next.isEmpty() || !(next.get().value() instanceof Json.Obj)) {
        return Optional.empty();
      }
      objects.add(next.get().value());
      position = next.get().end();
    }
    return objects.size() > 1 ? Optional.of(new Json.Arr(objects)) : Optional.empty();
  }

  static Optional<Detection> diff(final String content) {
    int headers = 0;
    int changes = 0;
    for (final String line : PythonText.firstLines(content, DIFF_LINES)) {
      if (DIFF_HEADER.matcher(line).lookingAt()) {
        headers++;
      }
      if (line.length() > 1 && isSign(line.charAt(0)) && !isSign(line.charAt(1))) {
        changes++;
      }
    }
    return headers == 0
        ? Optional.empty()
        : Optional.of(
            Detection.of(
                ContentType.GIT_DIFF, Math.min(1.0, 0.5 + headers * 0.2 + changes * 0.05)));
  }

  private static boolean isSign(final char c) {
    return c == '+' || c == '-';
  }

  private static Optional<Detection> html(final String content, final int limit) {
    final String sample = PythonText.head(content, limit);
    final boolean doctype = DOCTYPE.matcher(sample).find();
    final boolean document = HTML_TAG.matcher(sample).find();
    final int structure = (int) STRUCTURAL_TAG.matcher(sample).results().count();
    if (!doctype && !document && structure < 3) {
      return Optional.empty();
    }
    double confidence = 0;
    confidence += doctype ? 0.5 : 0;
    confidence += document ? 0.3 : 0;
    confidence += HEAD_TAG.matcher(sample).find() ? 0.1 : 0;
    confidence += BODY_TAG.matcher(sample).find() ? 0.1 : 0;
    confidence += Math.min(0.3, structure * 0.03);
    return confidence < 0.5
        ? Optional.empty()
        : Optional.of(Detection.of(ContentType.HTML, Math.min(1.0, confidence)));
  }

  static boolean isSearchRow(final String line) {
    if (line.indexOf('-') < 0 && line.indexOf(':') < 0) {
      return false;
    }
    if (Clocks.startsWithTime(line)) {
      return false;
    }
    if (SEARCH_ROW.matcher(line).lookingAt()) {
      return looksLikePath(line.substring(0, line.indexOf(':')));
    }
    final Matcher context = CONTEXT_ROW.matcher(line);
    if (!context.lookingAt()) {
      return false;
    }
    final String path = context.group(1);
    return looksLikePath(path) && (path.indexOf('/') >= 0 || path.indexOf('.') >= 0);
  }

  private static boolean looksLikePath(final String prefix) {
    return prefix.indexOf('<') < 0 && prefix.indexOf('>') < 0 && prefix.indexOf('=') < 0;
  }

  static Optional<Detection> search(final String content) {
    final List<String> lines =
        PythonText.firstLines(content, SEARCH_LINES).stream()
            .filter(line -> !PythonText.isBlank(line))
            .toList();
    final long rows = lines.stream().filter(ContentDetector::isSearchRow).count();
    final double share = (double) rows / Math.max(1, lines.size());
    return rows < 2 || share < 0.3
        ? Optional.empty()
        : Optional.of(Detection.of(ContentType.SEARCH_RESULTS, Math.min(1.0, 0.4 + share * 0.6)));
  }

  static Optional<Detection> log(final String content) {
    int rows = 0;
    int errors = 0;
    int filled = 0;
    for (final String line : PythonText.firstLines(content, LOG_LINES)) {
      if (PythonText.isBlank(line)) {
        continue;
      }
      filled++;
      for (int i = 0; i < LOG_ROWS.size(); i++) {
        if (LOG_ROWS.get(i).matcher(line).find()) {
          rows++;
          errors += i < 2 ? 1 : 0;
          break;
        }
      }
    }
    final double share = (double) rows / Math.max(1, filled);
    return rows == 0 || share < 0.1
        ? Optional.empty()
        : Optional.of(
            Detection.of(
                ContentType.BUILD_OUTPUT, Math.min(1.0, 0.3 + share * 0.5 + errors * 0.05)));
  }

  private static Optional<Detection> code(final String content) {
    final List<String> lines = PythonText.firstLines(content, CODE_LINES);
    int best = 0;
    for (final List<Pattern> language : CODE_ROWS) {
      int score = 0;
      for (final String line : lines) {
        if (language.stream().anyMatch(row -> row.matcher(line).lookingAt())) {
          score++;
        }
      }
      best = Math.max(best, score);
    }
    if (best < 3) {
      return Optional.empty();
    }
    final long filled = lines.stream().filter(line -> !PythonText.isBlank(line)).count();
    final double share = (double) best / Math.max(filled, 1);
    return Optional.of(
        Detection.of(ContentType.SOURCE_CODE, Math.min(1.0, 0.4 + share * 0.4 + best * 0.02)));
  }

  private static Pattern html(final String expression) {
    return PythonText.regex(expression, Pattern.CASE_INSENSITIVE);
  }

  private static Pattern log(final String expression, final int flags) {
    return PythonText.regex(expression, flags);
  }

  private static List<Pattern> code(final String... expressions) {
    return List.of(expressions).stream().map(PythonText::regex).toList();
  }
}
