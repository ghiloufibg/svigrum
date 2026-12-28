package io.github.ghiloufibg.svigrum.cli;

import io.github.ghiloufibg.svigrum.core.json.Json;
import io.github.ghiloufibg.svigrum.core.json.JsonWriter;
import io.github.ghiloufibg.svigrum.metrics.Latency;
import io.github.ghiloufibg.svigrum.metrics.RequestLog;
import io.github.ghiloufibg.svigrum.metrics.RequestRecord;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.Callable;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.ParentCommand;

@Command(
    name = "perf",
    description = "Shows how long compression held requests up.",
    mixinStandardHelpOptions = true)
final class PerfCommand implements Callable<Integer> {
  @ParentCommand private Main parent;

  @Option(names = "--hours", description = "How far to look back (default: ${DEFAULT-VALUE}).")
  private int hours = 168;

  @Option(names = "--json", description = "Print JSON.")
  private boolean json;

  @Override
  public Integer call() {
    final List<RequestRecord> entries =
        new RequestLog(parent.settings().home())
            .since(Instant.now().minus(Duration.ofHours(hours)));
    final Map<String, List<RequestRecord>> byStep = new TreeMap<>();
    for (final RequestRecord entry : entries) {
      entry
          .steps()
          .keySet()
          .forEach(step -> byStep.computeIfAbsent(step, key -> new ArrayList<>()).add(entry));
    }
    if (json) {
      final Map<String, Json> steps = new LinkedHashMap<>();
      byStep.forEach((step, used) -> steps.put(step, Latency.of(used).toJson()));
      System.out.println(
          JsonWriter.pretty(
              Json.object(
                  "total", Latency.of(entries).toJson(), "by_compressor", new Json.Obj(steps))));
    } else if (entries.isEmpty()) {
      System.out.println("Nothing recorded in the last " + hours + " hours");
    } else {
      System.out.printf(
          "%-22s %9s %9s %9s %9s %9s%n", "milliseconds", "requests", "p50", "p95", "p99", "max");
      print("All requests", entries);
      System.out.println("\nRequests in which a compressor did something");
      byStep.forEach(PerfCommand::print);
    }
    return 0;
  }

  private static void print(final String name, final List<RequestRecord> entries) {
    final Latency latency = Latency.of(entries);
    System.out.printf(
        Locale.ROOT,
        "%-22s %9d %9.1f %9.1f %9.1f %9.1f%n",
        name,
        latency.requests(),
        latency.p50(),
        latency.p95(),
        latency.p99(),
        latency.longest());
  }
}
