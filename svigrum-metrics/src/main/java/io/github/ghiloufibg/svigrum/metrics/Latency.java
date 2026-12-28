package io.github.ghiloufibg.svigrum.metrics;

import io.github.ghiloufibg.svigrum.core.json.Json;
import java.util.Collection;
import java.util.List;

/** How long compression took, in milliseconds. */
public record Latency(int requests, double p50, double p95, double p99, double longest) {
  private static final double MICROS = 1000;

  public static Latency of(final Collection<RequestRecord> entries) {
    final List<Long> times = entries.stream().map(RequestRecord::micros).sorted().toList();
    return times.isEmpty()
        ? new Latency(0, 0, 0, 0, 0)
        : new Latency(
            times.size(),
            percentile(times, 0.5),
            percentile(times, 0.95),
            percentile(times, 0.99),
            times.getLast() / MICROS);
  }

  private static double percentile(final List<Long> sorted, final double share) {
    final int rank = (int) Math.ceil(share * sorted.size());
    return sorted.get(Math.max(0, rank - 1)) / MICROS;
  }

  public Json.Obj toJson() {
    return Json.object(
        "requests", Json.of(requests),
        "p50_ms", number(p50),
        "p95_ms", number(p95),
        "p99_ms", number(p99),
        "max_ms", number(longest));
  }

  private static Json.Num number(final double value) {
    return new Json.Num(Double.toString(value));
  }
}
