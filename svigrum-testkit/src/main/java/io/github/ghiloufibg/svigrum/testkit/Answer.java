package io.github.ghiloufibg.svigrum.testkit;

/** What the model says in one turn. */
public sealed interface Answer {
  record Text(String text) implements Answer {}

  /** {@code arguments} is JSON text. */
  record ToolCall(String id, String name, String arguments) implements Answer {}
}
