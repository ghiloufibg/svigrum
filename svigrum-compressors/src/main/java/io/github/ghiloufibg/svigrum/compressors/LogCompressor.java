// Ported from Headroom 0.46.0: crates/headroom-core/src/transforms/log_compressor.rs
// Copyright 2025 Headroom Contributors. Licensed under the Apache License, Version 2.0.
package io.github.ghiloufibg.svigrum.compressors;

import io.github.ghiloufibg.svigrum.compressors.LogLine.Level;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.NavigableSet;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Pattern;

/** Keeps the errors, warnings, stack traces and summaries of a build or test log. */
public final class LogCompressor {
  private static final int MIN_LINES = 50;
  private static final int MIN_KEPT = 10;
  private static final int MAX_KEPT = 100;
  private static final int MAX_ERRORS = 10;
  private static final int MAX_WARNINGS = 5;
  private static final int MAX_TRACES = 3;
  private static final int MAX_TRACE_LINES = 20;
  private static final int CONTEXT_LINES = 3;
  private static final int TESTS_NAMED = 5;
  private static final double MAX_RATIO_FOR_MARKER = 0.5;

  private static final Pattern NUMBER = Pattern.compile("\\p{Nd}+");
  private static final Pattern ADDRESS = Pattern.compile("0x[0-9a-fA-F]+");
  private static final Pattern PATH = Pattern.compile("/[\\w/]+/", Pattern.UNICODE_CHARACTER_CLASS);
  private static final Pattern RESULT_COUNT =
      Pattern.compile("[0-9]+ (passed|failed|skipped|error|warning)");
  private static final List<String> TEST_COUNTS =
      List.of("Test ", "Tests ", "Tests:", "Test:", "Suite ", "Suites ", "Suites:", "Suite:");
  private static final KeywordMatcher<Level> LEVELS = new KeywordMatcher<>(levels(), false);

  private final boolean withMarker;

  /** {@code withMarker} allows markers through which the model can retrieve the original. */
  public LogCompressor(final boolean withMarker) {
    this.withMarker = withMarker;
  }

  private static Map<Level, List<String>> levels() {
    final Map<Level, List<String>> levels = new EnumMap<>(Level.class);
    levels.put(
        Level.ERROR,
        List.of("ERROR", "error", "Error", "FATAL", "fatal", "Fatal", "CRITICAL", "critical"));
    levels.put(Level.FAIL, List.of("FAIL", "FAILED", "fail", "failed", "Fail", "Failed"));
    levels.put(Level.WARN, List.of("WARN", "WARNING", "warn", "warning", "Warn", "Warning"));
    levels.put(Level.INFO, List.of("INFO", "info", "Info"));
    levels.put(Level.DEBUG, List.of("DEBUG", "debug", "Debug"));
    levels.put(Level.TRACE, List.of("TRACE", "trace", "Trace"));
    return levels;
  }

  /** {@code bias} above 1 keeps more lines, below 1 fewer. */
  public Compressed compress(final String log, final double bias) {
    final List<String> contents = Text.lines(log);
    if (contents.size() < MIN_LINES) {
      return Compressed.unchanged(log);
    }
    final PytestSummary pytest = PytestSummary.scan(contents);
    final List<LogLine> lines = parse(contents, pytest);
    final int limit = AdaptiveSizer.optimalCount(contents, bias, MIN_KEPT, MAX_KEPT);
    final List<LogLine> kept = applyLimit(select(lines), lines, pytest, limit);
    final Set<Integer> numbers = new HashSet<>();
    kept.forEach(line -> numbers.add(line.number()));
    final String text = render(lines, kept, numbers, pytest);
    final double ratio = (double) Text.byteLength(text) / Text.byteLength(log);
    if (!withMarker || ratio >= MAX_RATIO_FOR_MARKER) {
      return Compressed.unchanged(text);
    }
    final String key = Text.retrievalKey(log);
    final String marker =
        "\n[%d lines compressed to %d%s. Retrieve more: hash=%s]"
            .formatted(lines.size(), kept.size(), OmittedLogSummary.of(lines, kept, numbers), key);
    return new Compressed(text + marker, Optional.of(key));
  }

  private static List<LogLine> parse(final List<String> contents, final PytestSummary pytest) {
    final List<LogLine> lines = new ArrayList<>(contents.size());
    Optional<TraceFlavor> trace = Optional.empty();
    int traceLength = 0;
    for (int number = 0; number < contents.size(); number++) {
      final String content = contents.get(number);
      final int length = traceLength;
      final boolean full = length >= MAX_TRACE_LINES;
      if (trace.isPresent() && !full && trace.get().includes(content, length)) {
        traceLength++;
      } else {
        // A full trace restarts, so that a long one is parsed as several in a row.
        final Optional<TraceFlavor> ended = trace.filter(flavor -> full);
        trace =
            TraceFlavor.openedBy(content)
                .or(() -> ended.filter(flavor -> flavor.includes(content, 2)));
        traceLength = trace.isPresent() ? 1 : 0;
      }
      final Level level = LEVELS.firstWord(content);
      lines.add(
          new LogLine(
              number,
              content,
              level == null ? Level.UNKNOWN : level,
              trace.isPresent(),
              pytest.tests().containsKey(number) || isSummary(content)));
    }
    return lines;
  }

  private static boolean isSummary(final String line) {
    if (line.startsWith("===")
        || line.startsWith("---")
        || RESULT_COUNT.matcher(line).lookingAt()) {
      return true;
    }
    for (final String prefix : TEST_COUNTS) {
      if (line.startsWith(prefix)) {
        return Text.leadingDigits(Text.trimStart(line.substring(prefix.length()))) > 0;
      }
    }
    final boolean outcome =
        line.contains("succeeded") || line.contains("failed") || line.contains("complete");
    return line.startsWith("TOTAL")
        || line.startsWith("Total")
        || line.startsWith("Summary")
        || (outcome
            && (line.startsWith("Build") || line.startsWith("Compile") || line.startsWith("Test")));
  }

  private static NavigableMap<Integer, LogLine> select(final List<LogLine> lines) {
    final NavigableMap<Integer, LogLine> selected = new TreeMap<>();
    addAll(selected, mostImportant(withLevel(lines, Level.ERROR)));
    addAll(selected, mostImportant(withLevel(lines, Level.FAIL)));
    addAll(selected, distinct(withLevel(lines, Level.WARN)).stream().limit(MAX_WARNINGS).toList());
    final Set<Integer> folded = new HashSet<>();
    for (final List<LogLine> trace : traces(lines).stream().limit(MAX_TRACES).toList()) {
      if (trace.size() > MAX_TRACE_LINES) {
        final TraceFolder.Folded shorter = TraceFolder.fold(trace);
        folded.addAll(shorter.dropped());
        addAll(selected, shorter.kept().stream().limit(MAX_TRACE_LINES).toList());
      } else {
        addAll(selected, trace);
      }
    }
    addAll(selected, lines.stream().filter(LogLine::summary).toList());
    addContext(selected, lines, folded);
    return selected;
  }

  private static void addAll(
      final Map<Integer, LogLine> selected, final Collection<LogLine> lines) {
    lines.forEach(line -> selected.putIfAbsent(line.number(), line));
  }

  private static List<LogLine> withLevel(final List<LogLine> lines, final Level level) {
    return lines.stream().filter(line -> line.level() == level).toList();
  }

  private static List<List<LogLine>> traces(final List<LogLine> lines) {
    final List<List<LogLine>> traces = new ArrayList<>();
    boolean open = false;
    for (final LogLine line : lines) {
      if (line.inTrace()) {
        if (!open) {
          traces.add(new ArrayList<>());
        }
        traces.getLast().add(line);
      }
      open = line.inTrace();
    }
    return traces;
  }

  /** The first and last lines, then those with the best scores. */
  private static List<LogLine> mostImportant(final List<LogLine> lines) {
    if (lines.size() <= MAX_ERRORS) {
      return lines;
    }
    final Map<Integer, LogLine> chosen = new LinkedHashMap<>();
    addAll(chosen, List.of(lines.getFirst(), lines.getLast()));
    lines.stream()
        .sorted(Comparator.comparing(LogLine::score, Comparator.reverseOrder()))
        .takeWhile(line -> chosen.size() < MAX_ERRORS)
        .forEach(line -> chosen.putIfAbsent(line.number(), line));
    return List.copyOf(chosen.values());
  }

  private static Collection<LogLine> distinct(final List<LogLine> warnings) {
    final Map<String, LogLine> distinct = new LinkedHashMap<>();
    warnings.forEach(line -> distinct.putIfAbsent(withoutVariables(line.content()), line));
    return distinct.values();
  }

  private static String withoutVariables(final String warning) {
    int split = 0;
    while (split < warning.length() && ":=".indexOf(warning.charAt(split)) < 0) {
      split++;
    }
    final String numbers = NUMBER.matcher(warning.substring(split)).replaceAll("N");
    final String addresses = ADDRESS.matcher(numbers).replaceAll("ADDR");
    return warning.substring(0, split) + PATH.matcher(addresses).replaceAll("/PATH/");
  }

  private static void addContext(
      final Map<Integer, LogLine> selected, final List<LogLine> lines, final Set<Integer> folded) {
    for (final int number : List.copyOf(selected.keySet())) {
      final int first = Math.max(0, number - CONTEXT_LINES);
      final int last = Math.min(lines.size() - 1, number + CONTEXT_LINES);
      for (int i = first; i <= last; i++) {
        if (!folded.contains(i)) {
          selected.putIfAbsent(i, lines.get(i));
        }
      }
    }
  }

  private static List<LogLine> applyLimit(
      final NavigableMap<Integer, LogLine> selected,
      final List<LogLine> lines,
      final PytestSummary pytest,
      final int limit) {
    if (selected.size() <= limit) {
      return List.copyOf(selected.values());
    }
    final NavigableSet<Integer> reserved =
        pytest.tests().isEmpty() ? new TreeSet<>() : pytest.reserved(lines);
    reserved.forEach(number -> selected.putIfAbsent(number, lines.get(number)));
    final Comparator<LogLine> order =
        Comparator.comparing((final LogLine line) -> !reserved.contains(line.number()))
            .thenComparing(LogLine::score, Comparator.reverseOrder())
            .thenComparing(line -> !pytest.tests().containsKey(line.number()))
            .thenComparing(LogLine::number);
    return selected.values().stream()
        .sorted(order)
        .limit(limit)
        .sorted(Comparator.comparing(LogLine::number))
        .toList();
  }

  private static String render(
      final List<LogLine> lines,
      final List<LogLine> kept,
      final Set<Integer> numbers,
      final PytestSummary pytest) {
    final List<String> output = new ArrayList<>(kept.stream().map(LogLine::content).toList());
    final int omitted = lines.size() - kept.size();
    if (omitted > 0) {
      final List<LogLine> others =
          lines.stream().filter(line -> !numbers.contains(line.number())).toList();
      final List<String> counts = new ArrayList<>();
      for (final Level level : List.of(Level.ERROR, Level.FAIL, Level.WARN, Level.INFO)) {
        final int count = withLevel(others, level).size();
        if (count > 0) {
          counts.add(count + " " + level);
        }
      }
      output.add(
          "["
              + omitted
              + " lines omitted"
              + (counts.isEmpty() ? "" : ": " + String.join(", ", counts))
              + omittedTests(numbers, pytest)
              + "]");
    }
    return String.join("\n", output);
  }

  private static String omittedTests(final Set<Integer> numbers, final PytestSummary pytest) {
    final List<String> tests =
        pytest.tests().entrySet().stream()
            .filter(test -> !numbers.contains(test.getKey()))
            .map(Map.Entry::getValue)
            .toList();
    if (tests.isEmpty()) {
      return "";
    }
    final int more = tests.size() - TESTS_NAMED;
    return "; omitted: "
        + String.join(", ", tests.stream().limit(TESTS_NAMED).toList())
        + (more > 0 ? ", +" + more + " more" : "");
  }
}
