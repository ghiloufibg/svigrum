// Ported from Headroom 0.46.0: headroom/ccr/context_tracker.py
// Copyright 2025 Headroom Contributors. Licensed under the Apache License, Version 2.0.
package io.github.ghiloufibg.svigrum.transforms;

import io.github.ghiloufibg.svigrum.core.json.Json;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.MatchResult;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Adds originals to a request when the user's new question seems to be about them, which saves the
 * model from asking. The agent never sees them, so they are part of that one request only.
 */
final class Expansions {
  private static final int MAX_ADDED = 2;
  private static final int SAMPLE = 500;
  private static final double THRESHOLD = 0.3;
  private static final String START = "<headroom_proactive_expansion>";
  private static final String END = "</headroom_proactive_expansion>";
  private static final Set<String> SEARCHES = Set.of("find", "glob", "search", "grep", "ls");
  private static final Set<String> SEARCH_WORDS = Set.of("file", "where", "find", "show", "list");
  private static final Pattern WORD =
      PythonText.regex("\\b[a-z][a-z0-9_.-]*[a-z0-9]\\b|\\b[a-z]{2,}\\b");
  private static final Set<String> STOP_WORDS =
      Set.of(
          """
          the a an is are was were be been being have has had do does did will would
          could should may might must shall can need dare ought used to of in for on
          with at by from as into through during before after above below between under
          again further then once here there when where why how all each few more most
          other some such no nor not only own same so than too very just and but if or
          because until while this that these those what which who whom it its me my i
          you
          """
              .strip()
              .split("\\s+"));

  /** A shortened text: the tool it is from, what the user had asked, and how it starts. */
  private record Shortened(String key, String tool, String question, String sample) {}

  private record Match(Shortened text, double score) {}

  private Expansions() {}

  /**
   * @param messages the messages in Anthropic's format, as they will be sent
   * @param original finds what a marker stands for
   */
  static List<Json> add(
      final List<Json> messages, final Function<String, Optional<String>> original) {
    final String question = UserQuestion.inLastTurn(messages).toLowerCase(Locale.ROOT);
    if (question.isEmpty()) {
      return messages;
    }
    final String sections =
        shortened(messages).stream()
            .map(text -> new Match(text, score(question, text)))
            .filter(match -> match.score() >= THRESHOLD)
            .sorted(Comparator.comparingDouble(Match::score).reversed())
            .limit(MAX_ADDED)
            .flatMap(
                match ->
                    original.apply(match.text().key()).stream().map(text -> section(match, text)))
            .collect(Collectors.joining());
    return sections.isEmpty()
        ? messages
        : with(
            messages,
            START
                + "\n[Proactive Context Expansion - relevant to your query]"
                + sections.replace(END, "<\\/headroom_proactive_expansion>")
                + "\n[End Proactive Expansion]\n"
                + END);
  }

  private static String section(final Match match, final String original) {
    final String tool = match.text().tool();
    return "\n\n--- Expanded from earlier ("
        + (tool.isEmpty() ? "" : "from " + tool + ", ")
        + (match.score() > 0.5 ? "high" : "possible")
        + " relevance to current query) ---\n"
        + original;
  }

  private static List<Shortened> shortened(final List<Json> messages) {
    final ToolCalls calls = ToolCalls.inMessages(messages);
    final Map<String, Shortened> found = new LinkedHashMap<>();
    String question = "";
    for (int i = 0; i < messages.size(); i++) {
      final String asked = UserQuestion.inLastTurn(messages.subList(i, i + 1));
      question = asked.isEmpty() ? question : asked.toLowerCase(Locale.ROOT);
      if (!(messages.get(i) instanceof final Json.Obj message)) {
        continue;
      }
      for (final Json item : message.list("content")) {
        if (item instanceof final Json.Obj block && "tool_result".equals(block.text("type"))) {
          final String text = MessageRouter.resultText(block.get("content")).orElse("");
          final String tool = calls.get(block.text("tool_use_id")).name();
          final String sample = PythonText.head(text, SAMPLE).toLowerCase(Locale.ROOT);
          for (final String key : Markers.keys(text)) {
            found.put(key, new Shortened(key, tool, question, sample));
          }
        }
      }
    }
    return List.copyOf(found.values());
  }

  private static double score(final String question, final Shortened text) {
    final Set<String> wanted = words(question);
    if (wanted.isEmpty()) {
      return 0;
    }
    double score = share(wanted, words(text.sample())) * 0.5;
    score +=
        0.2
            * wanted.stream()
                .filter(word -> word.length() >= 4 && text.sample().contains(word))
                .count();
    score += share(wanted, words(text.question())) * 0.3;
    final String tool = text.tool().toLowerCase(Locale.ROOT);
    if (SEARCHES.stream().anyMatch(tool::contains)
        && SEARCH_WORDS.stream().anyMatch(question::contains)) {
      score += 0.1;
    }
    return Math.min(score, 1);
  }

  private static double share(final Set<String> wanted, final Set<String> present) {
    return (double) wanted.stream().filter(present::contains).count() / wanted.size();
  }

  private static Set<String> words(final String text) {
    return WORD.matcher(text)
        .results()
        .map(MatchResult::group)
        .filter(word -> !STOP_WORDS.contains(word))
        .collect(Collectors.toSet());
  }

  /** Adds a block behind the last cache mark, so that what the provider has cached stays valid. */
  private static List<Json> with(final List<Json> messages, final String expansion) {
    int target = messages.size() - 1;
    int position = -1;
    for (int i = messages.size() - 1; i >= 0 && position < 0; i--) {
      if (messages.get(i) instanceof final Json.Obj message) {
        final List<Json> blocks = message.list("content");
        for (int j = 0; j < blocks.size(); j++) {
          if (blocks.get(j) instanceof final Json.Obj block
              && block.members().containsKey("cache_control")) {
            target = i;
            position = j + 1;
          }
        }
      }
    }
    if (!(messages.get(target) instanceof final Json.Obj message)
        || !"user".equals(message.text("role"))) {
      return messages;
    }
    final List<Json> blocks =
        new ArrayList<>(
            message.get("content") instanceof final Json.Str text
                ? List.of(Json.object("type", Json.of("text"), "text", text))
                : message.list("content"));
    if (position < 0) {
      position = blocks.size();
    }
    while (position < blocks.size()
        && blocks.get(position) instanceof final Json.Obj block
        && "tool_result".equals(block.text("type"))) {
      position++;
    }
    blocks.add(position, Json.object("type", Json.of("text"), "text", Json.of(expansion)));
    final List<Json> longer = new ArrayList<>(messages);
    longer.set(target, message.with("content", new Json.Arr(blocks)));
    return List.copyOf(longer);
  }
}
