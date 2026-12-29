package io.github.ghiloufibg.svigrum.core;

import io.github.ghiloufibg.svigrum.core.json.Json;
import java.util.Optional;

/** The three ways to ask a model for its next answer. */
public enum ApiFormat {
  CHAT("messages"),
  RESPONSES("input"),
  ANTHROPIC("messages");

  private final String history;

  ApiFormat(final String history) {
    this.history = history;
  }

  /** The member of a request that holds the conversation. */
  public String history() {
    return history;
  }

  /** How a request declares a tool for the model. */
  public Json.Obj tool(final String name, final String description, final Json.Obj parameters) {
    final Json.Obj named = Json.object("name", Json.of(name), "description", Json.of(description));
    return switch (this) {
      case CHAT ->
          Json.object(
              "type", Json.of("function"), "function", named.with("parameters", parameters));
      case RESPONSES ->
          Json.object(
              "type",
              Json.of("function"),
              "name",
              Json.of(name),
              "description",
              Json.of(description),
              "parameters",
              parameters);
      case ANTHROPIC -> named.with("input_schema", parameters);
    };
  }

  /** The format of a path, or nothing if it does something else. */
  public static Optional<ApiFormat> ofPath(final String path) {
    return switch (path.startsWith("/v1/") ? path.substring(3) : path) {
      case "/chat/completions" -> Optional.of(CHAT);
      case "/responses" -> Optional.of(RESPONSES);
      case "/messages" -> Optional.of(ANTHROPIC);
      default -> Optional.empty();
    };
  }
}
