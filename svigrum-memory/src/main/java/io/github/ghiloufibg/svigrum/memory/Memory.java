package io.github.ghiloufibg.svigrum.memory;

import io.github.ghiloufibg.svigrum.core.json.Json;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * Something to know in later sessions.
 *
 * @param topics names that it is about
 * @param time when it was saved or last changed
 */
public record Memory(String id, String text, List<String> topics, Instant time) {
  public Memory {
    topics = List.copyOf(topics);
  }

  public Json.Obj toJson() {
    return Json.object(
        "id",
        Json.of(id),
        "content",
        Json.of(text),
        "entities",
        new Json.Arr(topics.stream().map(topic -> (Json) Json.of(topic)).toList()),
        "time",
        Json.of(time.toString()));
  }

  static Optional<Memory> of(final Json json) {
    return json instanceof final Json.Obj entry
            && entry.text("id") != null
            && entry.text("content") != null
        ? Optional.of(
            new Memory(
                entry.text("id"),
                entry.text("content"),
                texts(entry.list("entities")),
                entry.text("time") == null ? Instant.EPOCH : Instant.parse(entry.text("time"))))
        : Optional.empty();
  }

  static List<String> texts(final List<Json> items) {
    return items.stream()
        .filter(Json.Str.class::isInstance)
        .map(item -> ((Json.Str) item).value().strip())
        .filter(text -> !text.isEmpty())
        .distinct()
        .toList();
  }
}
