// Ported from Headroom 0.46.0: headroom/transforms/content_router.py
// Copyright 2025 Headroom Contributors. Licensed under the Apache License, Version 2.0.
package io.github.ghiloufibg.svigrum.transforms;

import io.github.ghiloufibg.svigrum.core.json.Json;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;

/** Compresses the new messages of a chat completion or Anthropic request. */
public final class MessageRouter {
  private static final int MIN_TOKENS = 10;
  private static final int MIN_BLOCK_LENGTH = 25;

  /** Words of a question about the code itself, which then stays complete. */
  private static final Set<String> ANALYSIS =
      Set.of(
          "analyze",
          "analyse",
          "review",
          "audit",
          "inspect",
          "security",
          "vulnerability",
          "bug",
          "issue",
          "problem",
          "explain",
          "understand",
          "how does",
          "what does",
          "debug",
          "fix",
          "error",
          "wrong",
          "broken",
          "refactor",
          "improve",
          "optimize",
          "clean up");

  private final ContentRouter router;
  private final TokenCounter tokens;

  public MessageRouter(final ContentRouter router, final TokenCounter tokens) {
    this.router = router;
    this.tokens = tokens;
  }

  /**
   * Compresses the messages from {@code start} on. Those before it were already sent.
   *
   * @param pointsBack whether a text that was already shown is replaced by a reference to it
   */
  public Rewritten rewrite(final List<Json> messages, final int start, final boolean pointsBack) {
    final Run run = new Run(messages);
    final List<Json> rewritten = new ArrayList<>(messages.subList(0, start));
    for (int i = start; i < messages.size(); i++) {
      rewritten.add(
          messages.get(i) instanceof final Json.Obj message
              ? run.rewrite(message, i)
              : messages.get(i));
    }
    return new Rewritten(
        pointsBack ? run.withoutRepetition(rewritten, start) : List.copyOf(rewritten),
        run.texts.originals(),
        run.texts.steps());
  }

  static String role(final Json.Obj message) {
    final String role = message.text("role");
    return role == null ? "" : role;
  }

  static boolean isMarkedForCache(final Json.Obj block) {
    return block.members().containsKey("cache_control")
        || ("tool_result".equals(block.text("type"))
            && block.list("content").stream()
                .anyMatch(
                    part ->
                        part instanceof final Json.Obj inner
                            && inner.members().containsKey("cache_control")));
  }

  /** The text of a tool result, or nothing if it holds anything else. */
  static Optional<String> resultText(final Json content) {
    if (content instanceof Json.Str(final String text)) {
      return Optional.of(text);
    }
    if (!(content instanceof Json.Arr(final List<Json> parts)) || parts.isEmpty()) {
      return Optional.empty();
    }
    final StringBuilder text = new StringBuilder();
    for (final Json part : parts) {
      if (!(part instanceof final Json.Obj block)
          || !"text".equals(block.text("type"))
          || block.text("text") == null) {
        return Optional.empty();
      }
      if (!text.isEmpty() && text.charAt(text.length() - 1) != '\n') {
        text.append('\n');
      }
      text.append(block.text("text"));
    }
    return Optional.of(text.toString());
  }

  private final class Run {
    private final List<Json> messages;
    private final ToolCalls calls;
    private final String question;
    private final boolean isAnalysis;
    private final int firstAnswer;
    private final int newTurn;
    private final TextRouter texts = new TextRouter(router);

    Run(final List<Json> messages) {
      this.messages = messages;
      calls = ToolCalls.inMessages(messages);
      question = UserQuestion.in(messages);
      isAnalysis = asksForAnalysis();
      int first = messages.size();
      int last = -1;
      for (int i = 0; i < messages.size(); i++) {
        if (roleAt(i).equals("assistant")) {
          first = Math.min(first, i);
          last = i;
        }
      }
      firstAnswer = first;
      newTurn = last + 1;
    }

    private String roleAt(final int index) {
      return messages.get(index) instanceof final Json.Obj message ? role(message) : "";
    }

    private boolean asksForAnalysis() {
      for (int i = messages.size() - 1; i >= 0; i--) {
        if (roleAt(i).equals("user")) {
          final String text = ((Json.Obj) messages.get(i)).text("content");
          return text != null
              && ANALYSIS.stream().anyMatch(text.toLowerCase(Locale.ROOT)::contains);
        }
      }
      return false;
    }

    /** The command that a user message shows the output of, for agents without tool calls. */
    private String commandBefore(final int index) {
      for (int i = index - 1; i >= 0; i--) {
        if (roleAt(i).equals("assistant")) {
          final String text = ((Json.Obj) messages.get(i)).text("content");
          return text == null ? "" : ShellCommands.fenced(text);
        }
        if (roleAt(i).equals("user")) {
          return "";
        }
      }
      return "";
    }

    private boolean isPrompt(final int index) {
      return roleAt(index).equals("user")
          && (index < firstAnswer
              || (index == messages.size() - 1 && commandBefore(index).isEmpty()));
    }

    Json.Obj rewrite(final Json.Obj message, final int index) {
      return switch (message.get("content")) {
        case Json.Str(final String text) ->
            compress(message, text, index)
                .map(shorter -> message.with("content", Json.of(shorter)))
                .orElse(message);
        case Json.Arr(final List<Json> blocks) -> rewriteBlocks(message, blocks, index);
        case null, default -> message;
      };
    }

    private Optional<String> compress(final Json.Obj message, final String text, final int index) {
      final String role = role(message);
      double bias = 1;
      if (role.equals("tool")) {
        final ToolCalls.Call call = calls.get(message.text("tool_call_id"));
        if (call.isKept()) {
          return call.isVerbatim() ? Optional.empty() : texts.folded(text);
        }
        final Optional<String> folded = foldedOrKept(call, text);
        if (folded.isPresent()) {
          return folded.filter(shorter -> !shorter.equals(text));
        }
        bias = ToolNames.bias(call.name());
      }
      final boolean isProtected =
          role.equals("system")
              || role.equals("developer")
              || isPrompt(index)
              || isFile(message, text, index)
              || tokens.count(text) < MIN_TOKENS
              || (role.equals("tool") && TextRouter.isError(text, false))
              || (isAnalysis && router.detect(text).is(ContentType.SOURCE_CODE))
              || Markers.maybePresent(text);
      return isProtected
          ? Optional.empty()
          : texts.compressed(
              text, question, bias, role.equals("tool"), TextRouter.fewerTokens(tokens));
    }

    private boolean isFile(final Json.Obj message, final String text, final int index) {
      return switch (role(message)) {
        case "tool" -> isFile(calls.get(message.text("tool_call_id")), text);
        case "user" -> {
          final String command = commandBefore(index);
          yield ShellCommands.readsFile(command) && FileOutputs.mustStay(text, command, router);
        }
        default -> false;
      };
    }

    private boolean isFile(final ToolCalls.Call call, final String text) {
      return call.readsFile() && FileOutputs.mustStay(text, call.command(), router);
    }

    /** The folded output, the output itself if it must stay, or nothing if neither applies. */
    private Optional<String> foldedOrKept(final ToolCalls.Call call, final String output) {
      if (ToolNames.isSmallMcpResult(call.name(), output)) {
        return Optional.of(output);
      }
      final Optional<String> folded = texts.foldedShellOutput(call, output);
      return folded.isEmpty() && ToolNames.isSmallShellResult(call.name(), output)
          ? Optional.of(output)
          : folded;
    }

    private Json.Obj rewriteBlocks(
        final Json.Obj message, final List<Json> blocks, final int index) {
      final List<Json> rewritten =
          blocks.stream()
              .map(
                  item ->
                      item instanceof final Json.Obj block
                          ? rewriteBlock(message, block, index)
                          : item)
              .toList();
      return rewritten.equals(blocks) ? message : message.with("content", new Json.Arr(rewritten));
    }

    private Json rewriteBlock(final Json.Obj message, final Json.Obj block, final int index) {
      final String role = role(message);
      final boolean isResult = "tool_result".equals(block.text("type"));
      final boolean isNew = index >= newTurn && (role.equals("user") || role.equals("tool"));
      if (isMarkedForCache(block) && !(isNew && isResult)) {
        return block;
      }
      if (isResult) {
        return compressResult(block)
            .map(
                shorter ->
                    block.with(
                        "content",
                        block.get("content") instanceof Json.Arr
                            ? Json.array(textBlock(shorter))
                            : Json.of(shorter)))
            .orElse(block);
      }
      return "text".equals(block.text("type")) && block.text("text") != null
          ? compressTextBlock(message, block.text("text"), index)
              .map(shorter -> block.with("text", Json.of(shorter)))
              .orElse(block)
          : block;
    }

    private static Json.Obj textBlock(final String text) {
      return Json.object("type", Json.of("text"), "text", Json.of(text));
    }

    private Optional<String> compressResult(final Json.Obj block) {
      final Optional<String> output = resultText(block.get("content"));
      if (output.isEmpty()) {
        return Optional.empty();
      }
      final String text = output.get();
      final ToolCalls.Call call = calls.get(block.text("tool_use_id"));
      if (isFile(call, text)) {
        return Optional.empty();
      }
      if (call.isKept()) {
        return call.isVerbatim() || block.get("content") instanceof Json.Arr
            ? Optional.empty()
            : texts.folded(text);
      }
      final Optional<String> folded = foldedOrKept(call, text);
      if (folded.isPresent()) {
        return folded.filter(shorter -> !shorter.equals(text));
      }
      return TextRouter.isError(text, block.isTrue("is_error"))
          ? Optional.empty()
          : compressBlock(text, questionFor(call), ToolNames.bias(call.name()), true);
    }

    private String questionFor(final ToolCalls.Call call) {
      if (call.arguments().isEmpty()) {
        return question;
      }
      final String looksFor = PythonText.strip(call.name()) + " " + call.arguments();
      return question.isEmpty() ? looksFor : question + "\n" + looksFor;
    }

    private Optional<String> compressTextBlock(
        final Json.Obj message, final String text, final int index) {
      return switch (role(message)) {
        case "user" -> isPrompt(index) ? Optional.empty() : compressBlock(text, question, 1, false);
        case "tool" -> {
          final ToolCalls.Call call = calls.get(message.text("tool_call_id"));
          yield call.isKept() || foldedOrKept(call, text).isPresent() || isFile(call, text)
              ? Optional.empty()
              : compressBlock(text, question, 1, true);
        }
        default -> Optional.empty();
      };
    }

    private Optional<String> compressBlock(
        final String text, final String wanted, final double bias, final boolean isToolOutput) {
      final boolean isWorthIt = PythonText.length(text) > MIN_BLOCK_LENGTH || texts.hasFold(text);
      return isWorthIt && !Markers.maybePresent(text)
          ? texts.compressed(
              text, wanted, bias, isToolOutput, TextRouter.shorterFoldOrFewerTokens())
          : Optional.empty();
    }

    /** Where a passage is: a whole message, a block, or the only text in a block. */
    private record Place(int message, int block, int part) {
      static final int NONE = -1;
    }

    /** Replaces what an earlier message already shows. */
    List<Json> withoutRepetition(final List<Json> rewritten, final int start) {
      final List<Place> places = new ArrayList<>();
      final List<RepeatedPassages.Passage> passages = new ArrayList<>();
      for (int i = 0; i < rewritten.size(); i++) {
        if (rewritten.get(i) instanceof final Json.Obj message) {
          collect(message, i, i < start, places, passages);
        }
      }
      final RepeatedPassages.Result result = RepeatedPassages.replace(passages);
      if (result.replaced() == 0) {
        return List.copyOf(rewritten);
      }
      final List<Json> shorter = new ArrayList<>(rewritten);
      for (int i = 0; i < places.size(); i++) {
        final String text = result.texts().get(i);
        if (!text.equals(passages.get(i).text())) {
          final Place place = places.get(i);
          shorter.set(
              place.message(),
              replaced((Json.Obj) shorter.get(place.message()), place, Json.of(text)));
          texts.did("repeated");
        }
      }
      return List.copyOf(shorter);
    }

    private void collect(
        final Json.Obj message,
        final int index,
        final boolean isSent,
        final List<Place> places,
        final List<RepeatedPassages.Passage> passages) {
      if (message.get("content") instanceof Json.Str(final String text)) {
        final boolean isTool = role(message).equals("tool");
        final boolean isUserFile =
            role(message).equals("user") && ShellCommands.readsFile(commandBefore(index));
        if (!text.isEmpty() && (isTool || isUserFile)) {
          final ToolCalls.Call call = calls.get(message.text("tool_call_id"));
          final boolean isFixed =
              isSent || message.members().containsKey("cache_control") || mustNotChange(call, text);
          places.add(new Place(index, Place.NONE, Place.NONE));
          passages.add(new RepeatedPassages.Passage(text, index, isFixed));
        }
        return;
      }
      final List<Json> blocks = message.list("content");
      for (int i = 0; i < blocks.size(); i++) {
        if (blocks.get(i) instanceof final Json.Obj block
            && "tool_result".equals(block.text("type"))) {
          final int part = onlyText(block.list("content"));
          final String text =
              part == Place.NONE
                  ? block.text("content")
                  : ((Json.Obj) block.list("content").get(part)).text("text");
          if (text != null && !text.isEmpty()) {
            final ToolCalls.Call call = calls.get(block.text("tool_use_id"));
            final boolean isFixed =
                isSent || (index < newTurn && isMarkedForCache(block)) || mustNotChange(call, text);
            places.add(new Place(index, i, part));
            passages.add(new RepeatedPassages.Passage(text, index, isFixed));
          }
        }
      }
    }

    private boolean mustNotChange(final ToolCalls.Call call, final String text) {
      return ToolNames.isVerbatim(call.name()) || isFile(call, text);
    }

    private static int onlyText(final List<Json> parts) {
      int found = Place.NONE;
      for (int i = 0; i < parts.size(); i++) {
        if (parts.get(i) instanceof final Json.Obj part
            && "text".equals(part.text("type"))
            && part.text("text") != null
            && !part.text("text").isEmpty()) {
          if (found != Place.NONE) {
            return Place.NONE;
          }
          found = i;
        }
      }
      return found;
    }

    private static Json.Obj replaced(
        final Json.Obj message, final Place place, final Json.Str text) {
      if (place.block() == Place.NONE) {
        return message.with("content", text);
      }
      final Json.Obj block = (Json.Obj) message.list("content").get(place.block());
      final Json.Obj changed =
          place.part() == Place.NONE
              ? block.with("content", text)
              : block.with(
                  "content",
                  set(
                      block.list("content"),
                      place.part(),
                      ((Json.Obj) block.list("content").get(place.part())).with("text", text)));
      return message.with("content", set(message.list("content"), place.block(), changed));
    }

    private static Json.Arr set(final List<Json> items, final int index, final Json item) {
      final List<Json> copy = new ArrayList<>(items);
      copy.set(index, item);
      return new Json.Arr(copy);
    }
  }
}
