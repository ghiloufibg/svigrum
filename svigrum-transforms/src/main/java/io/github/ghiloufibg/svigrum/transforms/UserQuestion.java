// Ported from Headroom 0.46.0: headroom/utils.py
// Copyright 2025 Headroom Contributors. Licensed under the Apache License, Version 2.0.
package io.github.ghiloufibg.svigrum.transforms;

import io.github.ghiloufibg.svigrum.core.json.Json;
import java.util.List;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/** What the user last asked for, without the notes that agents add to it. */
final class UserQuestion {
  private static final Pattern REMINDER_START =
      PythonText.regex("<system-reminder(?=[\\s>])[^<>]*>", Pattern.CASE_INSENSITIVE);
  private static final Pattern REMINDER_END =
      PythonText.regex("</system-reminder\\s*>", Pattern.CASE_INSENSITIVE);

  private UserQuestion() {}

  static String in(final List<Json> messages) {
    for (final Json entry : messages.reversed()) {
      if (entry instanceof final Json.Obj message && "user".equals(message.text("role"))) {
        final String question = text(message.get("content"));
        if (!question.isEmpty()) {
          return question;
        }
      }
    }
    return "";
  }

  /** What the last message of the user asks, or an empty text if it only holds tool results. */
  static String inLastTurn(final List<Json> messages) {
    for (final Json entry : messages.reversed()) {
      if (Conversation.isUserMessage(entry)) {
        return text(((Json.Obj) entry).get("content"));
      }
    }
    return "";
  }

  private static String text(final Json content) {
    return switch (content) {
      case Json.Str(final String text) -> withoutReminders(text);
      case Json.Arr(final List<Json> blocks) ->
          blocks.stream()
              .filter(Json.Obj.class::isInstance)
              .map(Json.Obj.class::cast)
              .filter(block -> "text".equals(block.text("type")))
              .map(block -> block.text("text"))
              .filter(Objects::nonNull)
              .map(UserQuestion::withoutReminders)
              .filter(text -> !text.isEmpty())
              .collect(Collectors.joining("\n"));
      case null, default -> "";
    };
  }

  private static String withoutReminders(final String text) {
    final StringBuilder kept = new StringBuilder();
    final Matcher start = REMINDER_START.matcher(text);
    final Matcher end = REMINDER_END.matcher(text);
    int position = 0;
    while (start.find(position) && end.find(start.end())) {
      kept.append(text, position, start.start());
      position = end.end();
      if (start.start() > 0
          && position < text.length()
          && !PythonText.isSpace(text.charAt(start.start() - 1))
          && !PythonText.isSpace(text.charAt(position))) {
        kept.append(' ');
      }
    }
    return PythonText.strip(kept.append(text, position, text.length()).toString());
  }
}
