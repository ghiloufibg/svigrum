package io.github.ghiloufibg.svigrum.metrics;

import io.github.ghiloufibg.svigrum.core.json.Json;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/**
 * The figures of a request. It holds nothing of what was asked or answered.
 *
 * @param conversation the start of a hash that the requests of a conversation share
 * @param tokens the input tokens of the whole request, before compression
 * @param saved how many of them were not sent
 * @param newTokens the tokens of the messages that were not in an earlier request
 * @param newSaved how many of those were not sent
 * @param micros how long compression took
 * @param steps how often each compressor was used
 * @param project the name of the folder that the agent works in, if it is known
 * @param usage what the provider charges for, if it said so
 */
public record RequestRecord(
    Instant time,
    String model,
    String conversation,
    int tokens,
    int saved,
    int newTokens,
    int newSaved,
    long micros,
    Map<String, Integer> steps,
    String project,
    Optional<Usage> usage,
    Optional<Answer> answer) {

  /**
   * An answer that takes part in the comparison of output tokens.
   *
   * @param isHeldOut whether the model was not asked for a shorter one
   * @param group the requests to compare it with
   */
  public record Answer(boolean isHeldOut, String group, int tokens) {}

  public RequestRecord with(final Optional<Usage> charged, final Optional<Answer> value) {
    return new RequestRecord(
        time,
        model,
        conversation,
        tokens,
        saved,
        newTokens,
        newSaved,
        micros,
        steps,
        project,
        charged,
        value);
  }

  Json.Obj toJson() {
    final Map<String, Json> used = new LinkedHashMap<>();
    steps.forEach((step, count) -> used.put(step, Json.of(count)));
    Json.Obj json =
        Json.object(
            "time", Json.of(time.toEpochMilli()),
            "model", Json.of(model),
            "conversation", Json.of(conversation),
            "tokens", Json.of(tokens),
            "saved", Json.of(saved),
            "new_tokens", Json.of(newTokens),
            "new_saved", Json.of(newSaved),
            "micros", Json.of(micros),
            "steps", new Json.Obj(used));
    if (!project.isEmpty()) {
      json = json.with("project", Json.of(project));
    }
    if (usage.isPresent()) {
      json = json.with("usage", usage.get().toJson());
    }
    if (answer.isPresent()) {
      final Answer output = answer.get();
      json =
          json.with(
              "answer",
              Json.object(
                  "held_out", Json.of(output.isHeldOut()),
                  "group", Json.of(output.group()),
                  "tokens", Json.of(output.tokens())));
    }
    return json;
  }

  static RequestRecord of(final Json.Obj json) {
    final Map<String, Integer> steps = new LinkedHashMap<>();
    if (json.get("steps") instanceof Json.Obj(final Map<String, Json> used)) {
      used.forEach((step, count) -> steps.put(step, (int) number(count)));
    }
    return new RequestRecord(
        Instant.ofEpochMilli(number(json.get("time"))),
        text(json, "model"),
        text(json, "conversation"),
        (int) number(json.get("tokens")),
        (int) number(json.get("saved")),
        (int) number(json.get("new_tokens")),
        (int) number(json.get("new_saved")),
        number(json.get("micros")),
        steps,
        text(json, "project"),
        json.get("usage") instanceof final Json.Obj usage
            ? Optional.of(
                new Usage(
                    number(usage.get("uncached")),
                    number(usage.get("read")),
                    number(usage.get("write")),
                    number(usage.get("long_write")),
                    number(usage.get("output"))))
            : Optional.empty(),
        json.get("answer") instanceof final Json.Obj answer
            ? Optional.of(
                new Answer(
                    answer.isTrue("held_out"),
                    text(answer, "group"),
                    (int) number(answer.get("tokens"))))
            : Optional.empty());
  }

  private static String text(final Json.Obj json, final String name) {
    final String text = json.text(name);
    return text == null ? "" : text;
  }

  private static long number(final Json value) {
    return value instanceof final Json.Num number ? (long) number.asDouble() : 0;
  }
}
