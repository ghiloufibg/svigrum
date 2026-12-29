// Ported from Headroom 0.46.0: headroom/proxy/cost.py, headroom/proxy/budget_basis_policy.py
// Copyright 2025 Headroom Contributors. Licensed under the Apache License, Version 2.0.
package io.github.ghiloufibg.svigrum.proxy;

import io.github.ghiloufibg.svigrum.core.Settings;
import io.github.ghiloufibg.svigrum.core.SvigrumConfigException;
import io.github.ghiloufibg.svigrum.metrics.Cost;
import io.github.ghiloufibg.svigrum.metrics.RequestLog;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * Refuses requests once a sum of money is spent. It is counted from the recorded figures, so all
 * proxies on this machine share it.
 */
final class Budget {
  private static final Duration REFRESH = Duration.ofSeconds(2);

  enum Period {
    HOURLY,
    DAILY,
    MONTHLY;

    private Instant start(final ZonedDateTime now) {
      return switch (this) {
        case HOURLY -> now.minusHours(1).toInstant();
        case DAILY -> now.truncatedTo(ChronoUnit.DAYS).toInstant();
        case MONTHLY -> now.truncatedTo(ChronoUnit.DAYS).withDayOfMonth(1).toInstant();
      };
    }
  }

  /** What to do with costs of requests for which the provider did not report its count. */
  enum Estimates {
    COUNT,
    IGNORE,
    BLOCK
  }

  private record Spent(Instant time, double measured, double estimated) {}

  private final double limit;
  private final Period period;
  private final Estimates estimates;
  private final RequestLog log;
  private final Clock clock;
  private Spent spent = new Spent(Instant.EPOCH, 0, 0);

  Budget(
      final double limit,
      final Period period,
      final Estimates estimates,
      final RequestLog log,
      final Clock clock) {
    this.limit = limit;
    this.period = period;
    this.estimates = estimates;
    this.log = log;
    this.clock = clock;
  }

  static Optional<Budget> from(final Settings settings, final Optional<RequestLog> log) {
    final Optional<String> limit = settings.get("BUDGET");
    if (limit.isEmpty()) {
      return Optional.empty();
    }
    if (log.isEmpty()) {
      throw new SvigrumConfigException("BUDGET needs the recorded figures, so drop STATELESS");
    }
    return Optional.of(
        new Budget(
            dollars(limit.get()),
            choice(Period.class, settings, "BUDGET_PERIOD", Period.DAILY),
            choice(Estimates.class, settings, "BUDGET_ESTIMATED_BASIS", Estimates.COUNT),
            log.get(),
            Clock.systemDefaultZone()));
  }

  private static double dollars(final String text) {
    try {
      final double value = Double.parseDouble(text);
      if (value > 0 && Double.isFinite(value)) {
        return value;
      }
    } catch (final NumberFormatException e) {
      // Reported below.
    }
    throw new SvigrumConfigException("BUDGET must be an amount in dollars, not " + text);
  }

  private static <T extends Enum<T>> T choice(
      final Class<T> type, final Settings settings, final String name, final T usual) {
    final Optional<String> text = settings.get(name);
    try {
      return text.map(value -> Enum.valueOf(type, value.strip().toUpperCase(Locale.ROOT)))
          .orElse(usual);
    } catch (final IllegalArgumentException e) {
      throw new SvigrumConfigException(
          name
              + " must be one of "
              + List.of(type.getEnumConstants()).toString().toLowerCase(Locale.ROOT)
              + ", not "
              + text.orElse(""),
          e);
    }
  }

  /** Why no more requests may be sent, if that is so. */
  synchronized Optional<String> refusal() {
    final Instant now = clock.instant();
    if (spent.time().plus(REFRESH).isBefore(now)) {
      final List<Cost> costs =
          log.since(period.start(now.atZone(clock.getZone()))).stream()
              .map(Cost::of)
              .flatMap(Optional::stream)
              .toList();
      spent = new Spent(now, sum(costs, false), sum(costs, true));
    }
    if (estimates == Estimates.BLOCK && spent.estimated() > 0) {
      return Optional.of(
          "The provider did not report what some requests cost, and"
              + " SVIGRUM_BUDGET_ESTIMATED_BASIS=block forbids to go on without knowing");
    }
    final double counted =
        spent.measured() + (estimates == Estimates.COUNT ? spent.estimated() : 0);
    return counted < limit
        ? Optional.empty()
        : Optional.of(
            String.format(
                Locale.ROOT,
                "The %s budget of $%.2f is used up ($%.2f). SVIGRUM_BUDGET changes it",
                period.name().toLowerCase(Locale.ROOT),
                limit,
                counted));
  }

  private static double sum(final List<Cost> costs, final boolean isEstimated) {
    return costs.stream()
        .filter(cost -> cost.isEstimated() == isEstimated)
        .mapToDouble(Cost::paid)
        .sum();
  }
}
