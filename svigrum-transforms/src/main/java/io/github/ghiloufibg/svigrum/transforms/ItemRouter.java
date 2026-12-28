// Ported from Headroom 0.46.0: headroom/proxy/handlers/openai.py,
// headroom/transforms/compression_units.py
// Copyright 2025 Headroom Contributors. Licensed under the Apache License, Version 2.0.
package io.github.ghiloufibg.svigrum.transforms;

import io.github.ghiloufibg.svigrum.core.json.Json;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;

/** Compresses the new input items of a request to the Responses API. */
public final class ItemRouter {
  private static final int MIN_OUTPUT_BYTES = 512;
  private static final int MIN_MESSAGE_BYTES = 8192;
  private static final Set<String> OUTPUTS =
      Set.of(
          "function_call_output",
          "custom_tool_call_output",
          "local_shell_call_output",
          "apply_patch_call_output");
  private static final Set<String> TEXTS = Set.of("input_text", "output_text", "text");

  private final ContentRouter router;
  private final TokenCounter tokens;

  public ItemRouter(final ContentRouter router, final TokenCounter tokens) {
    this.router = router;
    this.tokens = tokens;
  }

  public static boolean isOutput(final Json.Obj item) {
    return item.text("type") != null && OUTPUTS.contains(item.text("type"));
  }

  /** Compresses the items from {@code start} on. Those before it were already sent. */
  public Rewritten rewrite(final List<Json> items, final int start) {
    final ToolCalls calls = ToolCalls.inItems(items);
    final TextRouter texts = new TextRouter(router);
    final int lastQuestion = lastQuestion(items);
    final List<Json> rewritten = new ArrayList<>(items.subList(0, start));
    for (int i = start; i < items.size(); i++) {
      rewritten.add(
          items.get(i) instanceof final Json.Obj item
              ? rewrite(item, i == lastQuestion, calls, texts)
              : items.get(i));
    }
    return new Rewritten(
        withoutRepetition(items, rewritten, start, calls, texts), texts.originals(), texts.steps());
  }

  private static int lastQuestion(final List<Json> items) {
    for (int i = items.size() - 1; i >= 0; i--) {
      if (items.get(i) instanceof final Json.Obj item
          && "message".equals(item.text("type"))
          && "user".equals(item.text("role"))) {
        return i;
      }
    }
    return -1;
  }

  private Json.Obj rewrite(
      final Json.Obj item,
      final boolean isQuestion,
      final ToolCalls calls,
      final TextRouter texts) {
    if (isOutput(item)) {
      final ToolCalls.Call call = calls.get(item.text("call_id"));
      return mustNotChange(call, item)
          ? item
          : replace(
              item,
              "output",
              text ->
                  call.isKept()
                      ? texts.folded(text)
                      : compress(text, MIN_OUTPUT_BYTES, true, texts));
    }
    final boolean isOld =
        "message".equals(item.text("type"))
            && !isQuestion
            && ("user".equals(item.text("role")) || "assistant".equals(item.text("role")));
    return isOld
        ? replace(item, "content", text -> compress(text, MIN_MESSAGE_BYTES, false, texts))
        : item;
  }

  private boolean mustNotChange(final ToolCalls.Call call, final Json.Obj item) {
    return call.isVerbatim()
        || (call.readsFile()
            && FileOutputs.mustStay(allText(item.get("output")), call.command(), router));
  }

  private static String allText(final Json output) {
    if (output instanceof Json.Str(final String text)) {
      return text;
    }
    return output instanceof Json.Arr(final List<Json> parts)
        ? String.join(
            "\n",
            parts.stream()
                .map(
                    part ->
                        part instanceof final Json.Obj block && block.text("text") != null
                            ? block.text("text")
                            : "")
                .filter(text -> !text.isEmpty())
                .toList())
        : "";
  }

  private static Json.Obj replace(
      final Json.Obj item, final String name, final Function<String, Optional<String>> shorten) {
    return switch (item.get(name)) {
      case Json.Str(final String text) ->
          shorten.apply(text).map(shorter -> item.with(name, Json.of(shorter))).orElse(item);
      case Json.Arr(final List<Json> parts) ->
          item.with(
              name, new Json.Arr(parts.stream().map(part -> replace(part, shorten)).toList()));
      case null, default -> item;
    };
  }

  private static Json replace(final Json part, final Function<String, Optional<String>> shorten) {
    if (!(part instanceof final Json.Obj block)
        || block.text("type") == null
        || !TEXTS.contains(block.text("type"))
        || block.text("text") == null) {
      return part;
    }
    return shorten
        .apply(block.text("text"))
        .map(shorter -> block.with("text", Json.of(shorter)))
        .orElse(block);
  }

  private Optional<String> compress(
      final String text, final int minBytes, final boolean isToolOutput, final TextRouter texts) {
    if (text.getBytes(StandardCharsets.UTF_8).length < minBytes || Markers.isPresent(text)) {
      return Optional.empty();
    }
    return texts.compressed(
        text,
        "",
        1,
        isToolOutput,
        (original, routed) -> tokens.count(routed.text()) < tokens.count(original));
  }

  private List<Json> withoutRepetition(
      final List<Json> originals,
      final List<Json> items,
      final int start,
      final ToolCalls calls,
      final TextRouter texts) {
    final List<Integer> places = new ArrayList<>();
    final List<RepeatedPassages.Passage> passages = new ArrayList<>();
    for (int i = 0; i < items.size(); i++) {
      if (items.get(i) instanceof final Json.Obj item
          && isOutput(item)
          && item.text("output") != null
          && !item.text("output").isEmpty()) {
        final boolean isFixed =
            i < start
                || mustNotChange(calls.get(item.text("call_id")), (Json.Obj) originals.get(i));
        places.add(i);
        passages.add(new RepeatedPassages.Passage(item.text("output"), i, isFixed));
      }
    }
    final List<Json> shorter = new ArrayList<>(items);
    final RepeatedPassages.Result result = RepeatedPassages.replace(passages);
    for (int i = 0; result.replaced() > 0 && i < places.size(); i++) {
      final String text = result.texts().get(i);
      if (!text.equals(passages.get(i).text())) {
        final int place = places.get(i);
        shorter.set(place, ((Json.Obj) items.get(place)).with("output", Json.of(text)));
        texts.did("repeated");
      }
    }
    return List.copyOf(shorter);
  }
}
