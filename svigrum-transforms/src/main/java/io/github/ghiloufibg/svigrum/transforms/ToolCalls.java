// Ported from Headroom 0.46.0: headroom/transforms/content_router.py
// Copyright 2025 Headroom Contributors. Licensed under the Apache License, Version 2.0.
package io.github.ghiloufibg.svigrum.transforms;

import io.github.ghiloufibg.svigrum.core.json.Json;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

/** The tool calls of a conversation, by the id that their results refer to. */
final class ToolCalls {
  private static final int MAX_ARGUMENTS = 300;
  private static final Call UNKNOWN = new Call("", "", "", false);

  /**
   * @param arguments the start of the arguments, as words to look for
   * @param command the shell command, or an empty text
   */
  record Call(String name, String arguments, String command, boolean isMalformed) {
    boolean isKept() {
      return isMalformed || ToolNames.isKept(name);
    }

    boolean isVerbatim() {
      return isMalformed || ToolNames.isVerbatim(name);
    }

    boolean readsFile() {
      return ShellCommands.readsFile(command);
    }
  }

  private final Map<String, Call> calls = new HashMap<>();

  private ToolCalls() {}

  /** The calls in chat completion and Anthropic messages. */
  static ToolCalls inMessages(final List<Json> messages) {
    final ToolCalls found = new ToolCalls();
    for (final Json entry : messages) {
      if (!(entry instanceof final Json.Obj message) || !"assistant".equals(message.text("role"))) {
        continue;
      }
      for (final Json item : message.list("tool_calls")) {
        if (item instanceof final Json.Obj call) {
          if (call.get("function") instanceof final Json.Obj function) {
            found.add(call.text("id"), function.text("name"), function.get("arguments"));
          } else if (call.text("id") != null) {
            found.calls.put(call.text("id"), new Call("", "", "", true));
          }
        }
      }
      for (final Json item : message.list("content")) {
        if (item instanceof final Json.Obj block && "tool_use".equals(block.text("type"))) {
          found.add(block.text("id"), block.text("name"), block.get("input"));
        }
      }
    }
    return found;
  }

  /** The calls in the input items of the Responses API. */
  static ToolCalls inItems(final List<Json> items) {
    final ToolCalls found = new ToolCalls();
    for (final Json entry : items) {
      if (entry instanceof final Json.Obj item && item.text("type") != null) {
        switch (item.text("type")) {
          case "function_call" ->
              found.add(item.text("call_id"), item.text("name"), item.get("arguments"));
          case "custom_tool_call" ->
              found.add(item.text("call_id"), item.text("name"), item.get("input"));
          case "local_shell_call" ->
              found.add(item.text("call_id"), "local_shell", item.get("action"));
          default -> {}
        }
      }
    }
    return found;
  }

  private void add(final String id, final String name, final Json arguments) {
    if (id != null && !id.isEmpty() && name != null && !name.isEmpty()) {
      calls.put(id, new Call(name, words(arguments), command(arguments), false));
    }
  }

  Call get(final String id) {
    return id == null ? UNKNOWN : calls.getOrDefault(id, UNKNOWN);
  }

  private static String words(final Json arguments) {
    final String text =
        switch (arguments) {
          case Json.Str(final String value) -> value;
          case Json.Obj(final Map<String, Json> members) ->
              members.values().stream()
                  .flatMap(value -> scalar(value).stream())
                  .collect(Collectors.joining(" "));
          case null, default -> "";
        };
    return PythonText.head(String.join(" ", PythonText.words(text)), MAX_ARGUMENTS);
  }

  private static Optional<String> scalar(final Json value) {
    return switch (value) {
      case Json.Str(final String text) -> Optional.of(text);
      case Json.Num(final String source) -> Optional.of(source);
      case Json.Bool(final boolean flag) -> Optional.of(flag ? "True" : "False");
      default -> Optional.empty();
    };
  }

  static String command(final Json arguments) {
    final Json parsed =
        arguments instanceof Json.Str(final String text)
            ? PythonJson.parse(text).orElse(Json.NULL)
            : arguments;
    if (!(parsed instanceof final Json.Obj named)) {
      return "";
    }
    final Json command = named.members().getOrDefault("command", named.get("cmd"));
    return switch (command) {
      case Json.Str(final String text) -> text;
      case Json.Arr(final List<Json> words) ->
          words.stream().flatMap(word -> scalar(word).stream()).collect(Collectors.joining(" "));
      case null, default -> "";
    };
  }
}
