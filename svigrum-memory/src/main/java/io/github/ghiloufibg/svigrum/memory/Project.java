// Ported from Headroom 0.46.0: headroom/memory/storage_router.py
// Copyright 2025 Headroom Contributors. Licensed under the Apache License, Version 2.0.
package io.github.ghiloufibg.svigrum.memory;

import io.github.ghiloufibg.svigrum.core.ApiFormat;
import io.github.ghiloufibg.svigrum.core.json.Json;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * The folder that an agent works in. What is known about one must never appear in another.
 *
 * @param key names the project's file
 * @param name what people call it
 */
public record Project(String key, String name) {
  private static final int MAX_NAME = 64;
  private static final int HASH_LENGTH = 16;
  private static final Pattern FOLDER =
      Pattern.compile(
          "(?m)^[ \\t]*[-*]?[ \\t]*"
              + "(?:Current working directory|Primary working directory|Working directory|cwd):"
              + "[ \\t]*(\\S.*?)[ \\t\\r]*$");

  public static Project of(final Path folder) {
    Path path = folder.toAbsolutePath().normalize();
    try {
      path = path.toRealPath();
    } catch (final IOException e) {
      // The agent may run on another machine.
    }
    return named(path.toString());
  }

  private static Project named(final String path) {
    final String name = path.replaceAll("[/\\\\]+$", "").replaceFirst("^.*[/\\\\]|^[A-Za-z]:$", "");
    final String safe = name.replaceAll("[^A-Za-z0-9._-]+", "-").replaceAll("^[-._]+|[-._]+$", "");
    final String shortened = safe.substring(0, Math.min(safe.length(), MAX_NAME));
    return new Project(
        (shortened.isEmpty() ? "project" : shortened) + "-" + hash(path),
        name.isEmpty() ? "root" : name);
  }

  private static String hash(final String text) {
    try {
      return HexFormat.of()
          .formatHex(
              MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)))
          .substring(0, HASH_LENGTH);
    } catch (final NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  /**
   * The project of a request, if its system prompt names the folder. Other texts do not count: they
   * may hold anything.
   */
  static Optional<Project> of(final ApiFormat format, final Json.Obj request) {
    final Matcher folder = FOLDER.matcher(systemPrompt(format, request));
    if (!folder.find()) {
      return Optional.empty();
    }
    try {
      return Optional.of(of(Path.of(folder.group(1))));
    } catch (final InvalidPathException e) {
      // It comes from another system, or this one runs with a limited character set.
      return Optional.of(named(folder.group(1)));
    }
  }

  private static String systemPrompt(final ApiFormat format, final Json.Obj request) {
    final Json field =
        request.get(
            switch (format) {
              case ANTHROPIC -> "system";
              case RESPONSES -> "instructions";
              case CHAT -> "";
            });
    final String messages =
        format == ApiFormat.ANTHROPIC
            ? ""
            : request.list(format.history()).stream()
                .filter(Json.Obj.class::isInstance)
                .map(Json.Obj.class::cast)
                .filter(
                    message ->
                        "system".equals(message.text("role"))
                            || "developer".equals(message.text("role")))
                .map(message -> text(message.get("content")))
                .collect(Collectors.joining("\n"));
    return text(field) + "\n" + messages;
  }

  static String text(final Json content) {
    return switch (content) {
      case Json.Str(final String text) -> text;
      case Json.Arr(final List<Json> parts) ->
          parts.stream()
              .filter(Json.Obj.class::isInstance)
              .map(part -> ((Json.Obj) part).text("text"))
              .filter(Objects::nonNull)
              .collect(Collectors.joining("\n"));
      case null, default -> "";
    };
  }
}
