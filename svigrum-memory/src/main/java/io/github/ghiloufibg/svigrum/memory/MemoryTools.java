// Ported from Headroom 0.46.0: headroom/memory/tools.py, headroom/proxy/memory_handler.py
// Copyright 2025 Headroom Contributors. Licensed under the Apache License, Version 2.0.
package io.github.ghiloufibg.svigrum.memory;

import io.github.ghiloufibg.svigrum.core.SvigrumException;
import io.github.ghiloufibg.svigrum.core.json.Json;
import io.github.ghiloufibg.svigrum.core.json.JsonReader;
import io.github.ghiloufibg.svigrum.core.json.JsonWriter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/** The tools with which a model saves and finds memories. */
final class MemoryTools {
  /** More would not fit into what is added to a question. */
  private static final int MAX_TEXT = 2000;

  private static final int DEFAULT_RESULTS = 10;
  private static final int MAX_FOUND = 50;
  private static final int MAX_LISTED = 100;
  private static final int HINTS = 5;
  private static final double SIMILAR = 0.75;
  private static final int QUOTED = 120;

  record Tool(String name, String description, Json.Obj parameters) {}

  static final List<Tool> ALL =
      List.of(
          new Tool(
              "memory_save",
              """
              Save important information to long-term memory for future sessions in this project.

              DO save:
              - User preferences ("prefers TypeScript over JavaScript")
              - Project context and decisions with their reason ("chose PostgreSQL because ...")
              - Technical insights ("the auth module is in src/auth/")
              - Corrections to previous assumptions

              DO NOT save:
              - Information that only matters in the current conversation
              - Sensitive data like passwords, API keys or private credentials
              - What the user asks not to remember, or what is already stored""",
              parameters(
                  List.of("content"),
                  "content",
                  text(
                      "The information to remember. Be specific and self-contained: it should make"
                          + " sense without additional context."),
                  "entities",
                  texts("Names of the people, projects or systems that it is about."))),
          new Tool(
              "memory_search",
              """
              Search what was saved in earlier sessions in this project.

              Use it before answering questions about preferences, past decisions or earlier work, \
              and before saving, to avoid duplicates.""",
              parameters(
                  List.of("query"),
                  "query",
                  text("What you are looking for, in natural language."),
                  "entities",
                  texts("Only find memories about any of these names."),
                  "top_k",
                  number("Maximum number of memories (default 10).", MAX_FOUND))),
          new Tool(
              "memory_update",
              """
              Replace an existing memory when the user corrects it, when it has changed, or to add \
              detail. For new information, use memory_save.""",
              parameters(
                  List.of("memory_id", "new_content"),
                  "memory_id",
                  text("The ID, as shown in square brackets or returned by memory_search."),
                  "new_content",
                  text("The new content. Should be complete and self-contained."))),
          new Tool(
              "memory_delete",
              """
              Delete a memory for good when the user asks to forget it, when it is outdated, or when \
              it was saved in error. If it only changed, use memory_update.""",
              parameters(
                  List.of("memory_id"),
                  "memory_id",
                  text("The ID, as shown in square brackets or returned by memory_search."))),
          new Tool(
              "memory_list",
              """
              List the latest memories of this project with their IDs, newest first. To find \
              something specific, use memory_search.""",
              parameters(
                  List.of(),
                  "limit",
                  number("Maximum number of memories (default 10).", MAX_LISTED))));

  private static Json.Obj parameters(final List<String> required, final Object... properties) {
    return Json.object(
        "type",
        Json.of("object"),
        "properties",
        Json.object(properties),
        "required",
        new Json.Arr(required.stream().map(name -> (Json) Json.of(name)).toList()));
  }

  private static Json.Obj text(final String description) {
    return Json.object("type", Json.of("string"), "description", Json.of(description));
  }

  private static Json.Obj texts(final String description) {
    return Json.object(
        "type",
        Json.of("array"),
        "items",
        Json.object("type", Json.of("string")),
        "description",
        Json.of(description));
  }

  private static Json.Obj number(final String description, final int maximum) {
    return Json.object(
        "type",
        Json.of("integer"),
        "minimum",
        Json.of(1),
        "maximum",
        Json.of(maximum),
        "description",
        Json.of(description));
  }

  private final MemoryFile file;
  private final Search search;

  MemoryTools(final MemoryFile file, final Search search) {
    this.file = file;
    this.search = search;
  }

  /** What a tool returns for arguments, which are JSON text. */
  String call(final String name, final String arguments) {
    try {
      final Json.Obj input =
          JsonReader.read(arguments) instanceof final Json.Obj given ? given : Json.object();
      return JsonWriter.COMPACT.write(
          switch (name) {
            case "memory_save" -> save(input);
            case "memory_search" -> find(input);
            case "memory_update" -> update(input);
            case "memory_delete" -> delete(input);
            default -> list(input);
          });
    } catch (final SvigrumException e) {
      return JsonWriter.COMPACT.write(error(e.getMessage()));
    }
  }

  private static Json.Obj error(final String message) {
    return Json.object("status", Json.of("error"), "error", Json.of(message));
  }

  /** What is wrong with a text to save, if anything. */
  private static Optional<Json> problem(final String name, final String text) {
    if (text.isEmpty()) {
      return Optional.of(error(name + " is required"));
    }
    return text.length() > MAX_TEXT
        ? Optional.of(error(name + " is longer than " + MAX_TEXT + " characters"))
        : Optional.empty();
  }

  private static String given(final Json.Obj input, final String name) {
    return input.text(name) == null ? "" : input.text(name).strip();
  }

  private static int limit(final Json.Obj input, final String name, final int maximum) {
    return input.get(name) instanceof final Json.Num number
        ? (int) Math.clamp(number.asDouble(), 1, maximum)
        : DEFAULT_RESULTS;
  }

  private Json save(final Json.Obj input) {
    final String text = given(input, "content");
    final Optional<Json> problem = problem("content", text);
    if (problem.isPresent()) {
      return problem.get();
    }
    final List<Memory> before = file.all();
    final Optional<Memory> same =
        before.stream().filter(memory -> memory.text().equals(text)).findFirst();
    if (same.isPresent()) {
      return Json.object("status", Json.of("already_saved"), "memory_id", Json.of(same.get().id()));
    }
    final Memory added = file.add(text, Memory.texts(input.list("entities")));
    final Json.Obj result =
        Json.object("status", Json.of("saved"), "memory_id", Json.of(added.id()));
    return search.rank(before, text).stream()
        .limit(HINTS)
        .filter(match -> match.score() >= SIMILAR)
        .findFirst()
        .map(match -> result.with("note", Json.of(hint(match))))
        .orElse(result);
  }

  private static String hint(final Search.Match match) {
    final Memory memory = match.memory();
    final String quoted = memory.text().substring(0, Math.min(memory.text().length(), QUOTED));
    return String.format(
        Locale.ROOT,
        "Similar memory exists (id: %s, %.0f%% match): '%s'. To consolidate, call memory_update"
            + " with the merged content and delete the other one, or ignore this if these are"
            + " distinct facts.",
        memory.id(),
        100 * match.score(),
        quoted);
  }

  private Json find(final Json.Obj input) {
    final String query = given(input, "query");
    if (query.isEmpty()) {
      return error("query is required");
    }
    final List<String> topics = Memory.texts(input.list("entities"));
    final List<Memory> candidates =
        file.all().stream().filter(memory -> topics.isEmpty() || isAbout(memory, topics)).toList();
    final List<Json> found =
        search.rank(candidates, query).stream()
            .limit(limit(input, "top_k", MAX_FOUND))
            .map(
                match ->
                    (Json)
                        match
                            .memory()
                            .toJson()
                            .with(
                                "score",
                                new Json.Num(String.format(Locale.ROOT, "%.3f", match.score()))))
            .toList();
    return result("found", found);
  }

  private static boolean isAbout(final Memory memory, final List<String> topics) {
    return memory.topics().stream()
        .anyMatch(own -> topics.stream().anyMatch(own::equalsIgnoreCase));
  }

  private static Json result(final String status, final List<Json> memories) {
    return Json.object(
        "status",
        Json.of(status),
        "count",
        Json.of(memories.size()),
        "memories",
        new Json.Arr(memories));
  }

  private Json update(final Json.Obj input) {
    final String id = given(input, "memory_id");
    final String text = given(input, "new_content");
    return problem("new_content", text)
        .orElseGet(
            () ->
                Json.object(
                    "status",
                    Json.of(file.replace(id, text) ? "updated" : "not_found"),
                    "memory_id",
                    Json.of(id)));
  }

  private Json delete(final Json.Obj input) {
    final String id = given(input, "memory_id");
    return Json.object(
        "status", Json.of(file.delete(id) ? "deleted" : "not_found"), "memory_id", Json.of(id));
  }

  private Json list(final Json.Obj input) {
    final List<Json> newest = new ArrayList<>();
    file.all().reversed().stream()
        .limit(limit(input, "limit", MAX_LISTED))
        .forEach(memory -> newest.add(memory.toJson()));
    return result("ok", newest);
  }
}
