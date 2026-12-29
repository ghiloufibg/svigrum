package io.github.ghiloufibg.svigrum.ccr;

import io.github.ghiloufibg.svigrum.core.json.Json;
import java.io.IOException;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** Streamed chat completions, which consist of chunks. */
final class ChatStream extends StreamFilter {
  private static final List<String> IDENTITY =
      List.of("id", "created", "model", "system_fingerprint");

  private static final class Call {
    private String id;
    private String name = "";
    private final StringBuilder arguments = new StringBuilder();
    private int place = -1;

    Json.Obj complete() {
      return Json.object(
          "id",
          Json.of(id),
          "type",
          Json.of("function"),
          "function",
          Json.object("name", Json.of(name), "arguments", Json.of(arguments.toString())));
    }
  }

  private final Map<Integer, Call> calls = new TreeMap<>();
  private final Map<String, Json> said = new LinkedHashMap<>();
  private Json.Obj first;
  private int nextPlace;
  private boolean isContinued;
  private boolean isHeld;

  ChatStream(final OutputStream out, final OwnTools tools) {
    super(out, tools);
  }

  @Override
  void accept(final SseEvent event) throws IOException {
    final Json.Obj chunk = event.data();
    if (chunk == null) {
      if (!isHeld) {
        forward(event);
      }
      return;
    }
    if (chunk.list("choices").isEmpty()) {
      if (!isHeld) {
        forward(event, continued(chunk));
      }
      return;
    }
    if (first == null) {
      first = chunk;
    }
    final List<Json> choices = new ArrayList<>();
    boolean isEmpty = true;
    for (final Json item : chunk.list("choices")) {
      if (item instanceof final Json.Obj choice) {
        final Json.Obj rewritten = rewrite(choice);
        choices.add(rewritten);
        isEmpty &= rewritten != choice && isEmpty(rewritten);
      }
    }
    if (!isEmpty) {
      forward(event, continued(chunk.with("choices", new Json.Arr(choices))));
    }
  }

  private static boolean isEmpty(final Json.Obj choice) {
    return choice.text("finish_reason") == null
        && choice.get("delta") instanceof final Json.Obj delta
        && delta.members().values().stream()
            .allMatch(value -> value.equals(Json.NULL) || value.equals(Json.of("")));
  }

  /** Makes a chunk look like the first one, so that all belong to one answer. */
  private Json.Obj continued(final Json.Obj chunk) {
    Json.Obj result = chunk;
    if (isContinued && first != null) {
      for (final String name : IDENTITY) {
        if (first.members().containsKey(name) && chunk.members().containsKey(name)) {
          result = result.with(name, first.get(name));
        }
      }
    }
    return result;
  }

  private Json.Obj rewrite(final Json.Obj choice) {
    Json.Obj result = choice;
    if (choice.get("delta") instanceof final Json.Obj delta) {
      remember(delta);
      Json.Obj rewritten = delta;
      if (!delta.list("tool_calls").isEmpty()) {
        final List<Json> kept = new ArrayList<>();
        for (final Json item : delta.list("tool_calls")) {
          if (item instanceof final Json.Obj part) {
            rewriteCall(part, kept);
          }
        }
        if (kept.isEmpty()) {
          rewritten = delta.without("tool_calls");
        } else if (!kept.equals(delta.list("tool_calls"))) {
          rewritten = delta.with("tool_calls", new Json.Arr(kept));
        }
      }
      if (isContinued) {
        rewritten = rewritten.without("role");
      }
      if (!rewritten.equals(delta)) {
        result = result.with("delta", rewritten);
      }
    }
    if (choice.text("finish_reason") != null && turn().isOnlyForProxy()) {
      isHeld = true;
      result = result.with("finish_reason", Json.NULL);
    }
    return result;
  }

  private void remember(final Json.Obj delta) {
    delta
        .members()
        .forEach(
            (name, value) -> {
              if (value instanceof Json.Str(final String text) && !name.equals("role")) {
                said.merge(
                    name, value, (before, added) -> Json.of(((Json.Str) before).value() + text));
              } else if (value instanceof final Json.Arr parts && !name.equals("tool_calls")) {
                said.merge(
                    name,
                    parts,
                    (before, added) -> {
                      final List<Json> all = new ArrayList<>(((Json.Arr) before).items());
                      all.addAll(parts.items());
                      return new Json.Arr(all);
                    });
              }
            });
  }

  private void rewriteCall(final Json.Obj part, final List<Json> kept) {
    final int index = index(part, "index");
    final boolean isFirstPart = !calls.containsKey(index);
    final Call call = calls.computeIfAbsent(index, key -> new Call());
    final Json.Obj function =
        part.get("function") instanceof final Json.Obj given ? given : Json.object();
    call.id = part.text("id") == null || part.text("id").isEmpty() ? call.id : part.text("id");
    if (function.text("name") != null) {
      call.name += function.text("name");
    }
    if (function.text("arguments") != null) {
      call.arguments.append(function.text("arguments"));
    }
    // Until its name is complete, a call may still turn out to be one for the proxy.
    if (tools.mayBecome(call.name)) {
      return;
    }
    final boolean wasHeldBack = call.place < 0 && !isFirstPart;
    if (call.place < 0) {
      call.place = nextPlace++;
    }
    kept.add((wasHeldBack ? call.complete() : part).with("index", Json.of(call.place)));
  }

  @Override
  boolean isHeld() {
    return isHeld;
  }

  @Override
  Turn turn() {
    final Map<String, Json> message = new LinkedHashMap<>();
    message.put("role", Json.of("assistant"));
    message.put("content", Json.NULL);
    message.putAll(said);
    if (Json.of("").equals(message.get("content"))) {
      message.put("content", Json.NULL);
    }
    if (!calls.isEmpty()) {
      message.put(
          "tool_calls",
          new Json.Arr(calls.values().stream().map(call -> (Json) call.complete()).toList()));
    }
    return CompleteAnswers.messageTurn(new Json.Obj(message), tools);
  }

  @Override
  void next() {
    calls.clear();
    said.clear();
    isContinued = true;
    isHeld = false;
  }
}
