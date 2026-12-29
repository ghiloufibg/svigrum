package io.github.ghiloufibg.svigrum.ccr;

import io.github.ghiloufibg.svigrum.core.ApiFormat;
import io.github.ghiloufibg.svigrum.core.json.Json;
import io.github.ghiloufibg.svigrum.core.json.JsonWriter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Answers that come in one piece. */
final class CompleteAnswers {
  private CompleteAnswers() {}

  static Turn read(final ApiFormat format, final Json.Obj answer, final OwnTools tools) {
    return switch (format) {
      case CHAT -> messageTurn(message(answer), tools);
      case RESPONSES -> itemTurn(answer.list("output"), tools);
      case ANTHROPIC -> blockTurn(answer.list("content"), tools);
    };
  }

  /** Some providers spread a message over several choices. */
  private static Json.Obj message(final Json.Obj answer) {
    final Map<String, Json> message = new LinkedHashMap<>();
    final List<Json> calls = new ArrayList<>();
    for (final Json item : answer.list("choices")) {
      if (item instanceof final Json.Obj choice
          && choice.get("message") instanceof final Json.Obj part) {
        calls.addAll(part.list("tool_calls"));
        part.members()
            .forEach(
                (name, value) -> {
                  if (!value.equals(Json.NULL) || !message.containsKey(name)) {
                    message.put(name, value);
                  }
                });
      }
    }
    if (!calls.isEmpty()) {
      message.put("tool_calls", new Json.Arr(calls));
    }
    return new Json.Obj(message);
  }

  static Turn messageTurn(final Json.Obj message, final OwnTools tools) {
    final List<Turn.Call> ownCalls = new ArrayList<>();
    final List<String> otherCalls = new ArrayList<>();
    for (final Json item : message.list("tool_calls")) {
      if (item instanceof final Json.Obj call) {
        if (call.get("function") instanceof final Json.Obj function && tools.has(function)) {
          ownCalls.add(
              new Turn.Call(
                  call.text("id"), function.text("name"), arguments(function.get("arguments"))));
        } else {
          otherCalls.add(call.text("id"));
        }
      }
    }
    return new Turn(List.of(message), ownCalls, otherCalls);
  }

  static Turn itemTurn(final List<Json> items, final OwnTools tools) {
    final List<Turn.Call> ownCalls = new ArrayList<>();
    final List<String> otherCalls = new ArrayList<>();
    for (final Json entry : items) {
      if (entry instanceof final Json.Obj item && item.text("call_id") != null) {
        if (tools.has(item)) {
          ownCalls.add(
              new Turn.Call(
                  item.text("call_id"), item.text("name"), arguments(item.get("arguments"))));
        } else {
          otherCalls.add(item.text("call_id"));
        }
      }
    }
    return new Turn(items, ownCalls, otherCalls);
  }

  private static Turn blockTurn(final List<Json> blocks, final OwnTools tools) {
    final List<Turn.Call> ownCalls = new ArrayList<>();
    final List<String> otherCalls = new ArrayList<>();
    for (final Json item : blocks) {
      if (item instanceof final Json.Obj block && "tool_use".equals(block.text("type"))) {
        if (tools.has(block)) {
          ownCalls.add(
              new Turn.Call(block.text("id"), block.text("name"), arguments(block.get("input"))));
        } else {
          otherCalls.add(block.text("id"));
        }
      }
    }
    return new Turn(
        List.of(Json.object("role", Json.of("assistant"), "content", new Json.Arr(blocks))),
        ownCalls,
        otherCalls);
  }

  private static String arguments(final Json arguments) {
    return switch (arguments) {
      case Json.Str(final String text) -> text;
      case null -> "{}";
      default -> JsonWriter.COMPACT.write(arguments);
    };
  }

  /**
   * Removes the calls for the proxy from an answer, and puts what the model said before in front.
   *
   * @param before what {@link #said} returned for the answers that this one continues
   */
  static Json.Obj clean(
      final ApiFormat format,
      final Json.Obj answer,
      final List<Json> before,
      final OwnTools tools) {
    return switch (format) {
      case CHAT -> cleanChat(answer, before, tools);
      case RESPONSES ->
          tools.hiddenIn(answer).with("output", joined(before, said(format, answer, tools)));
      case ANTHROPIC -> answer.with("content", joined(before, said(format, answer, tools)));
    };
  }

  private static Json.Arr joined(final List<Json> before, final List<Json> after) {
    final List<Json> all = new ArrayList<>(before);
    all.addAll(after);
    return new Json.Arr(all);
  }

  /** What the agent may see of an answer: texts, blocks or items. */
  static List<Json> said(final ApiFormat format, final Json.Obj answer, final OwnTools tools) {
    return switch (format) {
      case CHAT -> {
        final String text = message(answer).text("content");
        yield text == null || text.isEmpty() ? List.of() : List.of(Json.of(text));
      }
      case RESPONSES -> visibleItems(answer.list("output"), tools);
      case ANTHROPIC ->
          answer.list("content").stream()
              .filter(item -> !(item instanceof final Json.Obj block && tools.has(block)))
              .toList();
    };
  }

  /** Reasoning that led to a call for the proxy is left out, see {@link ItemStream}. */
  private static List<Json> visibleItems(final List<Json> items, final OwnTools tools) {
    final List<Json> visible = new ArrayList<>();
    final List<Json> reasoning = new ArrayList<>();
    boolean isForProxy = false;
    for (final Json entry : items) {
      if (entry instanceof final Json.Obj item && tools.has(item)) {
        isForProxy = true;
      } else if (entry instanceof final Json.Obj item && "reasoning".equals(item.text("type"))) {
        reasoning.add(entry);
        isForProxy = false;
      } else {
        visible.addAll(reasoning);
        reasoning.clear();
        visible.add(entry);
      }
    }
    if (!isForProxy) {
      visible.addAll(reasoning);
    }
    return visible;
  }

  private static Json.Obj cleanChat(
      final Json.Obj answer, final List<Json> before, final OwnTools tools) {
    final StringBuilder text = new StringBuilder();
    before.forEach(part -> text.append(((Json.Str) part).value()));
    final List<Json> choices = new ArrayList<>();
    for (final Json item : answer.list("choices")) {
      if (item instanceof final Json.Obj choice
          && choice.get("message") instanceof final Json.Obj message) {
        choices.add(choice.with("message", cleanMessage(message, text.toString(), tools)));
        text.setLength(0);
      } else {
        choices.add(item);
      }
    }
    return answer.with("choices", new Json.Arr(choices));
  }

  private static Json.Obj cleanMessage(
      final Json.Obj message, final String before, final OwnTools tools) {
    Json.Obj cleaned = message;
    if (!before.isEmpty()) {
      final String after = message.text("content") == null ? "" : message.text("content");
      cleaned = cleaned.with("content", Json.of(before + after));
    }
    final List<Json> calls = message.list("tool_calls");
    final List<Json> kept =
        calls.stream()
            .filter(
                item ->
                    !(item instanceof final Json.Obj call
                        && call.get("function") instanceof final Json.Obj function
                        && tools.has(function)))
            .toList();
    if (kept.size() == calls.size()) {
      return cleaned;
    }
    return kept.isEmpty()
        ? cleaned.without("tool_calls")
        : cleaned.with("tool_calls", new Json.Arr(kept));
  }
}
