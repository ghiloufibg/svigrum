package io.github.ghiloufibg.svigrum.proxy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.ghiloufibg.svigrum.core.Settings;
import io.github.ghiloufibg.svigrum.core.SvigrumConfigException;
import io.github.ghiloufibg.svigrum.metrics.RequestLog;
import io.github.ghiloufibg.svigrum.metrics.RequestRecord;
import io.github.ghiloufibg.svigrum.metrics.Usage;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class BudgetTest {
  @TempDir private Path home;

  /** A request for three dollars. */
  private static RequestRecord request(final String time, final boolean isReported) {
    return new RequestRecord(
        Instant.parse(time),
        "claude-sonnet-4-5",
        "",
        1_000_000,
        0,
        0,
        0,
        0,
        Map.of(),
        "",
        isReported ? Optional.of(new Usage(1_000_000, 0, 0, 0, 0)) : Optional.empty(),
        Optional.empty());
  }

  private boolean allows(
      final double limit, final Budget.Period period, final Budget.Estimates estimates) {
    final Clock clock = Clock.fixed(Instant.parse("2026-05-20T12:00:00Z"), ZoneOffset.UTC);
    return new Budget(limit, period, estimates, new RequestLog(home), clock).refusal().isEmpty();
  }

  @Test
  void only_the_period_counts() {
    new RequestLog(home).append(request("2026-05-02T10:00:00Z", true));
    new RequestLog(home).append(request("2026-05-20T10:00:00Z", true));
    assertThat(allows(2, Budget.Period.HOURLY, Budget.Estimates.COUNT)).isTrue();
    assertThat(allows(2, Budget.Period.DAILY, Budget.Estimates.COUNT)).isFalse();
    assertThat(allows(4, Budget.Period.DAILY, Budget.Estimates.COUNT)).isTrue();
    assertThat(allows(4, Budget.Period.MONTHLY, Budget.Estimates.COUNT)).isFalse();
  }

  @Test
  void estimates_count_as_chosen() {
    new RequestLog(home).append(request("2026-05-20T10:00:00Z", false));
    assertThat(allows(2, Budget.Period.DAILY, Budget.Estimates.COUNT)).isFalse();
    assertThat(allows(2, Budget.Period.DAILY, Budget.Estimates.IGNORE)).isTrue();
    assertThat(allows(9, Budget.Period.DAILY, Budget.Estimates.BLOCK)).isFalse();
  }

  @Test
  void wrong_settings_are_reported() {
    final Optional<RequestLog> log = Optional.of(new RequestLog(home));
    for (final Map<String, String> wrong :
        List.of(
            Map.of("SVIGRUM_BUDGET", "much"),
            Map.of("SVIGRUM_BUDGET", "-1"),
            Map.of("SVIGRUM_BUDGET", "1", "SVIGRUM_BUDGET_PERIOD", "weekly"))) {
      assertThatThrownBy(() -> Budget.from(Settings.of(wrong), log))
          .isInstanceOf(SvigrumConfigException.class);
    }
    assertThatThrownBy(
            () -> Budget.from(Settings.of(Map.of("SVIGRUM_BUDGET", "1")), Optional.empty()))
        .isInstanceOf(SvigrumConfigException.class);
    assertThat(Budget.from(Settings.of(Map.of()), log)).isEmpty();
  }
}
