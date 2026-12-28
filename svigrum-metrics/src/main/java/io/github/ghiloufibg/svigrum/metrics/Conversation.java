// Ported from Headroom 0.46.0: headroom/proxy/output_savings_policy.py, output_turn_policy.py
// Copyright 2025 Headroom Contributors. Licensed under the Apache License, Version 2.0.
package io.github.ghiloufibg.svigrum.metrics;

import io.github.ghiloufibg.svigrum.core.ApiFormat;
import io.github.ghiloufibg.svigrum.core.json.Json;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Stream;

/** Puts requests into groups that can be compared. */
public final class Conversation {
  private static final Set<String> OUTPUTS =
      Set.of(
          "custom_tool_call_output",
          "function_call_output",
          "local_shell_call_output",
          "apply_patch_call_output");
  private static final Set<String> NEUTRAL_ITEMS = Set.of("message", "function_call", "reasoning");
  private static final List<String> FAMILIES =
      List.of("opus", "sonnet", "haiku", "fable", "mythos", "gpt", "gemini");
  private static final double LARGEST_FRACTION = 4294967295.0;

  private Conversation() {}

  /** A hash that all requests of a conversation share. */
  public static String key(final Json.Obj request) {
    final MessageDigest digest = sha256();
    final String model = request.text("model");
    add(digest, model == null ? "" : model);
    request.list("messages").stream()
        .filter(message -> message instanceof final Json.Obj m && "user".equals(m.text("role")))
        .findFirst()
        .ifPresent(message -> addContent(digest, ((Json.Obj) message).get("content"), true));
    if (request.get("input") != null) {
      final String id = id(request);
      if (!id.isEmpty()) {
        addPart(digest, id);
      } else if (request.list("messages").isEmpty()) {
        addPart(digest, "responses");
        addFirstQuestion(digest, request.get("input"));
      }
    }
    return HexFormat.of().formatHex(digest.digest());
  }

  private static void addFirstQuestion(final MessageDigest digest, final Json input) {
    if (input instanceof Json.Str(final String text)) {
      addPart(digest, withoutSteering(text));
    } else if (input instanceof Json.Arr(final List<Json> items)) {
      items.stream()
          .filter(item -> item instanceof final Json.Obj i && "user".equals(i.text("role")))
          .findFirst()
          .ifPresent(item -> addContent(digest, ((Json.Obj) item).get("content"), false));
    }
  }

  private static void addContent(
      final MessageDigest digest, final Json content, final boolean isChat) {
    if (content instanceof Json.Str(final String text)) {
      addPart(digest, isChat ? text : withoutSteering(text));
    } else if (content instanceof Json.Arr(final List<Json> parts)) {
      final List<String> texts =
          parts.stream()
              .filter(Json.Obj.class::isInstance)
              .map(Json.Obj.class::cast)
              .filter(part -> part.text("text") != null)
              .filter(part -> !isChat || "text".equals(part.text("type")))
              .map(part -> isChat ? part.text("text") : withoutSteering(part.text("text")))
              .toList();
      (texts.isEmpty() ? List.of("") : texts).forEach(text -> addPart(digest, text));
    }
  }

  private static String withoutSteering(final String text) {
    final String stripped = text.stripTrailing();
    final int start = stripped.endsWith(Steering.END) ? stripped.lastIndexOf(Steering.START) : -1;
    return start < 0 ? stripped : stripped.substring(0, start).stripTrailing();
  }

  private static String id(final Json.Obj request) {
    for (final String name :
        List.of("conversation", "conversation_id", "session_id", "thread_id")) {
      final String value = idText(request.get(name));
      if (!value.isEmpty()) {
        return name + ":" + value;
      }
    }
    for (final String holder : List.of("client_metadata", "metadata")) {
      if (request.get(holder) instanceof final Json.Obj metadata) {
        for (final String name :
            List.of(
                "conversation_id",
                "conversation_key",
                "session_id",
                "thread_id",
                "codex_session_id")) {
          final String value = idText(metadata.get(name));
          if (!value.isEmpty()) {
            return holder + "." + name + ":" + value;
          }
        }
      }
    }
    return "";
  }

  private static String idText(final Json value) {
    final String text =
        switch (value) {
          case Json.Str(final String id) -> id;
          case final Json.Obj object ->
              Stream.of("id", "conversation_id", "session_id", "thread_id")
                  .map(object::text)
                  .filter(id -> id != null && !id.isEmpty())
                  .findFirst()
                  .orElse("");
          case null, default -> "";
        };
    return text.equalsIgnoreCase("auto") ? "" : text;
  }

  /** Whether a conversation belongs to the share that is left alone, to compare with. */
  public static boolean isHeldOut(final String key, final double share) {
    if (share <= 0 || share >= 1) {
      return share >= 1;
    }
    final MessageDigest digest = sha256();
    add(digest, "arm:" + key);
    final long start =
        Long.parseLong(HexFormat.of().formatHex(digest.digest()).substring(0, 8), 16);
    return start / LARGEST_FRACTION < share;
  }

  /** Requests of the same group are expected to get answers of similar length. */
  public static String group(final ApiFormat format, final Json.Obj request, final int tokens) {
    final String model = request.text("model") == null ? "" : request.text("model");
    final String turn =
        format == ApiFormat.RESPONSES
            ? turnOfItems(request.get("input"))
            : turnOfMessages(request.list("messages"));
    final boolean hasTools = !request.list("tools").isEmpty();
    return String.join("|", family(model), turn, size(tokens), hasTools ? "tools" : "notools");
  }

  private static String family(final String model) {
    final String name = model.toLowerCase(Locale.ROOT);
    return FAMILIES.stream().filter(name::contains).findFirst().orElse("other");
  }

  private static String size(final int tokens) {
    if (tokens < 2_000) {
      return "xs";
    }
    if (tokens < 8_000) {
      return "s";
    }
    return tokens < 32_000 ? "m" : tokens < 128_000 ? "l" : "xl";
  }

  private static final String QUESTION = "new_user_ask";
  private static final String CONTINUATION = "mechanical_continuation";
  private static final String AFTER_ERROR = "error_continuation";
  private static final String UNKNOWN = "unknown";

  private static String turnOfMessages(final List<Json> messages) {
    if (messages.isEmpty()
        || !(messages.getLast() instanceof final Json.Obj last)
        || !"user".equals(last.text("role"))) {
      return UNKNOWN;
    }
    if (last.text("content") != null) {
      return last.text("content").isBlank() ? UNKNOWN : QUESTION;
    }
    boolean hasResult = false;
    boolean hasError = false;
    for (final Json item : last.list("content")) {
      if (!(item instanceof final Json.Obj block)) {
        return UNKNOWN;
      }
      final String type = block.text("type") == null ? "" : block.text("type");
      if (Set.of("text", "image", "document").contains(type)) {
        return QUESTION;
      }
      if (type.equals("tool_result")) {
        hasResult = true;
        hasError |= block.isTrue("is_error");
      }
    }
    return hasError ? AFTER_ERROR : hasResult ? CONTINUATION : UNKNOWN;
  }

  private static String turnOfItems(final Json input) {
    if (input instanceof Json.Str(final String text)) {
      return text.isBlank() ? UNKNOWN : QUESTION;
    }
    if (!(input instanceof Json.Arr(final List<Json> items))) {
      return UNKNOWN;
    }
    boolean hasOutput = false;
    boolean hasOther = false;
    for (final Json value : items) {
      if (value instanceof final Json.Obj item) {
        final String type = item.text("type") == null ? "" : item.text("type");
        if (OUTPUTS.contains(type)) {
          hasOutput = true;
        } else if (isFromUser(item, type)) {
          return QUESTION;
        } else {
          hasOther |= !NEUTRAL_ITEMS.contains(type);
        }
      } else {
        hasOther = true;
      }
    }
    return hasOutput && !hasOther ? CONTINUATION : UNKNOWN;
  }

  private static boolean isFromUser(final Json.Obj item, final String type) {
    if ("user".equals(item.text("role"))) {
      final boolean hasAttachment =
          item.list("content").stream()
              .anyMatch(
                  part ->
                      part instanceof final Json.Obj p
                          && p.text("type") != null
                          && Set.of("input_file", "input_image").contains(p.text("type")));
      return hasAttachment || !partText(item.get("content")).isBlank();
    }
    return type.equals("input_image")
        || (type.equals("input_text") && !partText(item.get("text")).isBlank());
  }

  private static String partText(final Json value) {
    return switch (value) {
      case Json.Str(final String text) -> text;
      case Json.Arr(final List<Json> parts) ->
          String.join("", parts.stream().map(Conversation::textOfPart).toList());
      case null, default -> "";
    };
  }

  private static String textOfPart(final Json part) {
    return switch (part) {
      case Json.Str(final String text) -> text;
      case final Json.Obj object when object.text("text") != null -> object.text("text");
      default -> "";
    };
  }

  private static void addPart(final MessageDigest digest, final String text) {
    digest.update((byte) 0);
    add(digest, text);
  }

  private static void add(final MessageDigest digest, final String text) {
    digest.update(text.getBytes(StandardCharsets.UTF_8));
  }

  private static MessageDigest sha256() {
    try {
      return MessageDigest.getInstance("SHA-256");
    } catch (final NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }
}
