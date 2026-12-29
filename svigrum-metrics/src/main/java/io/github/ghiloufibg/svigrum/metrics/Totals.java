package io.github.ghiloufibg.svigrum.metrics;

import io.github.ghiloufibg.svigrum.core.json.Json;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * The input tokens and costs of several requests.
 *
 * @param paid what they cost at list prices, in dollars
 * @param savedMoney how much more they would have cost without compression
 * @param unpriced for how many of them no price is known
 */
public record Totals(
    int requests,
    long tokens,
    long saved,
    long newTokens,
    long newSaved,
    double paid,
    double savedMoney,
    int unpriced) {

  public static Totals of(final Collection<RequestRecord> entries) {
    final List<Cost> costs = entries.stream().map(Cost::of).flatMap(Optional::stream).toList();
    return new Totals(
        entries.size(),
        entries.stream().mapToLong(RequestRecord::tokens).sum(),
        entries.stream().mapToLong(RequestRecord::saved).sum(),
        entries.stream().mapToLong(RequestRecord::newTokens).sum(),
        entries.stream().mapToLong(RequestRecord::newSaved).sum(),
        costs.stream().mapToDouble(Cost::paid).sum(),
        costs.stream().mapToDouble(Cost::saved).sum(),
        entries.size() - costs.size());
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
        "new_input_tokens_saved", Json.of(newSaved),
        "cost_usd", dollars(paid),
        "saved_usd", dollars(savedMoney),
        "requests_without_price", Json.of(unpriced));
  }

  private static Json dollars(final double value) {
    return new Json.Num(String.format(Locale.ROOT, "%.6f", value));
  }
}
