package io.github.ghiloufibg.svigrum.transforms;

import io.github.ghiloufibg.svigrum.core.ApiFormat;
import io.github.ghiloufibg.svigrum.core.json.Json;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Function;

/** How each format spells a conversation. */
final class Conversation {
  private static final Set<String> NOT_TEXT =
      Set.of("data", "url", "image_url", "file_data", "encrypted_content", "signature");

  private Conversation() {}

  static boolean isUserMessage(final Json item) {
    return item instanceof final Json.Obj message && "user".equals(message.text("role"));
  }

  static boolean isFromModel(final Json item) {
    if (!(item instanceof final Json.Obj message)) {
      return false;
    }
    final String role = message.text("role");
    return role == null ? !ItemRouter.isOutput(message) : role.equals("assistant");
  }

  /** The system prompt, as far as it is plain text. */
  static String systemPrompt(final ApiFormat format, final Json.Obj request) {
    return switch (format) {
      case CHAT -> {
        final StringBuilder prompt = new StringBuilder();
        for (final Json item : request.list("messages")) {
          if (item instanceof final Json.Obj message && "system".equals(message.text("role"))) {
            prompt.append(MessageRouter.resultText(message.get("content")).orElse("")).append('\n');
          }
        }
        yield prompt.toString();
      }
      case RESPONSES -> Optional.ofNullable(request.text("instructions")).orElse("");
      case ANTHROPIC -> MessageRouter.resultText(request.get("system")).orElse("");
    };
  }

  /** Counts the tokens of all texts in a message, but not of images and the like. */
  static int tokens(final Json value, final TokenCounter counter) {
    final int[] sum = new int[1];
    forEachText(value, text -> sum[0] += counter.count(text));
    return sum[0];
  }

  private static void forEachText(final Json value, final Consumer<String> action) {
    switch (value) {
      case Json.Str(final String text) -> action.accept(text);
      case Json.Arr(final List<Json> items) -> items.forEach(item -> forEachText(item, action));
      case Json.Obj(final Map<String, Json> members) ->
          members.forEach(
              (name, member) -> {
                if (!NOT_TEXT.contains(name)) {
                  forEachText(member, action);
                }
              });
      default -> {}
    }
  }

  /**
   * Adds text to the outputs of tool calls.
   *
   * @param additions what to add to the output of a call, by the call's id
   */
  static Json withAdditions(final Json item, final Function<String, Optional<String>> additions) {
    if (!(item instanceof final Json.Obj message)) {
      return item;
    }
    if (ItemRouter.isOutput(message)) {
      return added(message, message.text("call_id"), "output", "input_text", additions);
    }
    if ("tool".equals(message.text("role"))) {
      return added(message, message.text("tool_call_id"), "content", "text", additions);
    }
    if (!"user".equals(message.text("role"))) {
      return item;
    }
    final List<Json> blocks = message.list("content");
    final List<Json> longer =
        blocks.stream()
            .map(
                part ->
                    part instanceof final Json.Obj block && "tool_result".equals(block.text("type"))
                        ? added(block, block.text("tool_use_id"), "content", "text", additions)
                        : part)
            .toList();
    return longer.equals(blocks) ? item : message.with("content", new Json.Arr(longer));
  }

  private static Json added(
      final Json.Obj holder,
      final String id,
      final String name,
      final String type,
      final Function<String, Optional<String>> additions) {
    final Optional<String> addition = id == null ? Optional.empty() : additions.apply(id);
    return addition
        .map(
            text ->
                holder.with(
                    name,
                    switch (holder.get(name)) {
                      case Json.Str(final String output) -> Json.of(output + "\n\n" + text);
                      case final Json.Arr parts ->
                          parts.plus(Json.object("type", Json.of(type), "text", Json.of(text)));
                      case null, default -> Json.of(text);
                    }))
        .orElse(holder);
  }
}
