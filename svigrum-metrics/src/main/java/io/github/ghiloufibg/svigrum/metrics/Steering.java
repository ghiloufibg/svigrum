// Ported from Headroom 0.46.0: headroom/proxy/output_steering.py, output_verbosity_policy.py
// Copyright 2025 Headroom Contributors. Licensed under the Apache License, Version 2.0.
package io.github.ghiloufibg.svigrum.metrics;

import io.github.ghiloufibg.svigrum.core.ApiFormat;
import io.github.ghiloufibg.svigrum.core.json.Json;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;

/** Asks the model for shorter answers, at the end of the system prompt. */
public final class Steering {
  public static final int DEFAULT_LEVEL = 3;
  public static final int MAX_LEVEL = 4;
  static final String START = "<headroom_output_shaping>";
  static final String END = "</headroom_output_shaping>";
  private static final List<String> TEXTS =
      List.of(
          "Skip preamble and postamble. Do not announce what you are about to do or"
              + " recap what you just did; start with the substance.",
          "Skip preamble and postamble; start with the substance. Never restate "
              + "code, file contents, diffs, or tool output that already appear in this "
              + "conversation — reference them by path and line instead. After a tool "
              + "call succeeds, continue without narrating the result.",
          "Skip preamble and postamble. Never restate code, file contents, diffs, "
              + "or tool output already in this conversation — cite the exact file path "
              + "and line or symbol instead, always; a reference that omits the location "
              + "is not a reference. Give conclusions only; omit rationale unless the "
              + "user asks why. Prefer the smallest edit over rewriting whole files. Keep"
              + " prose to the minimum needed to be unambiguous. Never drop anything the "
              + "turn or task needs to be correct, including negations (not, never, no, "
              + "only, except) — shorten how you say it, not what you say. Use full prose"
              + " for destructive or irreversible actions, security warnings, and any "
              + "multi-step sequence where brevity would create ambiguity.",
          "Minimum tokens. Fragments fine. No preamble, no postamble, no restating "
              + "context, no rationale. Answer, smallest-possible edits, nothing else. "
              + "Never drop anything the turn or task needs to be correct, including "
              + "negations (not, never, no, only, except). Use full prose for destructive"
              + " or irreversible actions, security warnings, and any multi-step sequence"
              + " where brevity would create ambiguity.");

  private Steering() {}

  /** Returns the request with the instruction, or the request itself if it cannot take one. */
  public static Json.Obj apply(final ApiFormat format, final Json.Obj request, final int level) {
    if (level < 1 || level > MAX_LEVEL) {
      return request;
    }
    final String text = START + "\n" + TEXTS.get(level - 1) + "\n" + END;
    return switch (format) {
      case CHAT -> chat(request, text);
      case RESPONSES -> responses(request, text);
      case ANTHROPIC -> anthropic(request, text);
    };
  }

  private static Json.Obj block(final String text) {
    return Json.object("type", Json.of("text"), "text", Json.of(text));
  }

  private static Json.Obj anthropic(final Json.Obj request, final String text) {
    return switch (request.get("system")) {
      case null -> request.with("system", Json.array(block(text)));
      case Json.Null() -> request.with("system", Json.array(block(text)));
      case Json.Str(final String prompt) ->
          request.with("system", Json.array(block(prompt), block(text)));
      case Json.Arr(final List<Json> blocks) -> request.with("system", blocks(blocks, text, false));
      default -> request;
    };
  }

  private static Json.Arr blocks(
      final List<Json> blocks, final String text, final boolean onlyTextBlocks) {
    final List<Json> changed = new ArrayList<>(blocks);
    for (int i = 0; i < changed.size(); i++) {
      if (changed.get(i) instanceof final Json.Obj block
          && block.text("text") != null
          && block.text("text").startsWith(START)
          && (!onlyTextBlocks || "text".equals(block.text("type")))) {
        changed.set(i, block.with("text", Json.of(text)));
        return new Json.Arr(changed);
      }
    }
    changed.add(block(text));
    return new Json.Arr(changed);
  }

  private static Json.Obj chat(final Json.Obj request, final String text) {
    if (!(request.get("messages") instanceof Json.Arr(final List<Json> messages))) {
      return request;
    }
    final List<Json> changed = new ArrayList<>(messages);
    int target = messages.size() - 1;
    while (target >= 0 && !isPrompt(messages.get(target))) {
      target--;
    }
    if (target < 0) {
      changed.addFirst(Json.object("role", Json.of("system"), "content", Json.of(text)));
      return request.with("messages", new Json.Arr(changed));
    }
    final Json.Obj prompt = (Json.Obj) messages.get(target);
    final Json content =
        switch (prompt.get("content")) {
          case null -> Json.of(text);
          case Json.Null() -> Json.of(text);
          case Json.Str(final String existing) -> Json.of(appended(existing, text));
          case Json.Arr(final List<Json> blocks) -> blocks(blocks, text, true);
          default -> prompt.get("content");
        };
    changed.set(target, prompt.with("content", content));
    return request.with("messages", new Json.Arr(changed));
  }

  private static boolean isPrompt(final Json item) {
    return item instanceof final Json.Obj message
        && ("system".equals(message.text("role")) || "developer".equals(message.text("role")))
        && message.get("tools") == null;
  }

  private static Json.Obj responses(final Json.Obj request, final String text) {
    if (texts(request.get("input")).anyMatch(Steering::isSteered)) {
      return request;
    }
    return switch (request.get("instructions")) {
      case null -> request.with("instructions", Json.of(text));
      case Json.Null() -> request.with("instructions", Json.of(text));
      case Json.Str(final String existing) ->
          request.with("instructions", Json.of(appended(existing, text)));
      default -> request;
    };
  }

  private static boolean isSteered(final String text) {
    return text.stripTrailing().endsWith(END) && text.contains(START);
  }

  /** The texts that the user wrote. */
  private static Stream<String> texts(final Json input) {
    return switch (input) {
      case Json.Str(final String text) -> Stream.of(text);
      case Json.Arr(final List<Json> items) ->
          items.stream()
              .filter(Json.Obj.class::isInstance)
              .map(Json.Obj.class::cast)
              .filter(item -> "user".equals(item.text("role")))
              .filter(item -> item.get("type") == null || "message".equals(item.text("type")))
              .flatMap(
                  item ->
                      item.text("content") != null
                          ? Stream.of(item.text("content"))
                          : item.list("content").stream()
                              .filter(Json.Obj.class::isInstance)
                              .map(part -> ((Json.Obj) part).text("text")))
              .flatMap(text -> Optional.ofNullable(text).stream());
      case null, default -> Stream.empty();
    };
  }

  private static String appended(final String existing, final String block) {
    final int start = existing.indexOf(START);
    if (start < 0) {
      return existing.isBlank() ? block : existing.stripTrailing() + "\n\n" + block;
    }
    final int end = existing.indexOf(END, start);
    final String before = existing.substring(0, start).stripTrailing();
    final String after =
        end < 0 ? "" : existing.substring(end + END.length()).replaceFirst("^\n+", "");
    return String.join(
        "\n\n", Stream.of(before, block, after).filter(part -> !part.isEmpty()).toList());
  }
}
