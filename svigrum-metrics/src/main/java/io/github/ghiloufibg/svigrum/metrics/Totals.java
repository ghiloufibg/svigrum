package io.github.ghiloufibg.svigrum.metrics;

import io.github.ghiloufibg.svigrum.core.json.Json;
import java.util.Collection;

/** The input tokens of several requests. */
public record Totals(int requests, long tokens, long saved, long newTokens, long newSaved) {

  public static Totals of(final Collection<RequestRecord> entries) {
    return new Totals(
        entries.size(),
        entries.stream().mapToLong(RequestRecord::tokens).sum(),
        entries.stream().mapToLong(RequestRecord::saved).sum(),
        entries.stream().mapToLong(RequestRecord::newTokens).sum(),
        entries.stream().mapToLong(RequestRecord::newSaved).sum());
  }

  public double percent() {
    return tokens == 0 ? 0 : 100.0 * saved / tokens;
  }

  /** The savings among the tokens that no earlier request had. */
  public double newPercent() {
    return newTokens == 0 ? 0 : 100.0 * newSaved / newTokens;
  }

  public Json.Obj toJson() {
    return Json.object(
        "requests", Json.of(requests),
        "input_tokens", Json.of(tokens),
        "input_tokens_saved", Json.of(saved),
        "new_input_tokens", Json.of(newTokens),
        "new_input_tokens_saved", Json.of(newSaved));
  }
}
