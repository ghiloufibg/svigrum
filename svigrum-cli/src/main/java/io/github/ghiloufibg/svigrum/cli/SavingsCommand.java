package io.github.ghiloufibg.svigrum.cli;

import io.github.ghiloufibg.svigrum.core.json.Json;
import io.github.ghiloufibg.svigrum.core.json.JsonWriter;
import io.github.ghiloufibg.svigrum.metrics.RequestLog;
import io.github.ghiloufibg.svigrum.metrics.RequestRecord;
import io.github.ghiloufibg.svigrum.metrics.Totals;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.function.Function;
import java.util.stream.Collectors;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.ParentCommand;

@Command(
    name = "savings",
    description = "Shows how many input tokens were not sent.",
    mixinStandardHelpOptions = true)
final class SavingsCommand implements Callable<Integer> {
  private static final int SHOWN_CONVERSATIONS = 5;
  private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

  @ParentCommand private Main parent;

  @Option(names = "--days", description = "How far to look back (default: ${DEFAULT-VALUE}).")
  private int days = 30;

  @Option(names = "--json", description = "Print JSON.")
  private boolean json;

  @Option(names = "--reset", description = "Delete all recorded figures, those of perf included.")
  private boolean reset;

  @Override
  public Integer call() {
    final RequestLog log = new RequestLog(parent.settings().home());
    if (reset) {
      log.clear();
      System.out.println("Deleted the recorded figures");
      return 0;
    }
    final Instant now = Instant.now();
    final List<RequestRecord> entries = log.since(now.minus(Duration.ofDays(days)));
    if (json) {
      System.out.println(JsonWriter.pretty(toJson(entries)));
    } else if (entries.isEmpty()) {
      System.out.println("Nothing recorded in the last " + days + " days");
    } else {
      print(entries, now);
    }
    return 0;
  }

  private static Json.Obj toJson(final List<RequestRecord> entries) {
    return Json.object(
        "total", Totals.of(entries).toJson(),
        "by_model", toJson(groups(entries, RequestRecord::model)),
        "by_conversation", toJson(groups(entries, RequestRecord::conversation)));
  }

  private static Json.Obj toJson(final Map<String, List<RequestRecord>> groups) {
    final Map<String, Json> members = new LinkedHashMap<>();
    groups.forEach((name, entries) -> members.put(name, Totals.of(entries).toJson()));
    return new Json.Obj(members);
  }

  private static Map<String, List<RequestRecord>> groups(
      final List<RequestRecord> entries, final Function<RequestRecord, String> name) {
    return entries.stream()
        .collect(Collectors.groupingBy(name, LinkedHashMap::new, Collectors.toList()));
  }

  private void print(final List<RequestRecord> entries, final Instant now) {
    printLine("", "requests", "input tokens", "saved", "%", "% of new");
    printTotals("Last 24 hours", since(entries, now.minus(Duration.ofDays(1))));
    if (days > 7) {
      printTotals("Last 7 days", since(entries, now.minus(Duration.ofDays(7))));
    }
    printTotals("Last " + days + " days", entries);

    System.out.println("\nBy model");
    groups(entries, RequestRecord::model).forEach(SavingsCommand::printTotals);

    System.out.println("\nLatest conversations");
    groups(entries, RequestRecord::conversation).values().stream()
        .sorted(
            Comparator.comparing(
                    (final List<RequestRecord> conversation) -> conversation.getLast().time())
                .reversed())
        .limit(SHOWN_CONVERSATIONS)
        .forEach(
            conversation ->
                printTotals(
                    TIME.format(conversation.getFirst().time().atZone(ZoneId.systemDefault())),
                    conversation));
    System.out.println(
        "\nEach request sends the whole conversation, so what is left out of it counts again every"
            + " time.\nProviders charge less for the part they have cached. \"% of new\" only"
            + " counts tokens when they\nare sent for the first time.");
  }

  private static List<RequestRecord> since(final List<RequestRecord> entries, final Instant start) {
    return entries.stream().filter(entry -> !entry.time().isBefore(start)).toList();
  }

  private static void printTotals(final String name, final List<RequestRecord> entries) {
    final Totals totals = Totals.of(entries);
    printLine(
        name,
        number(totals.requests()),
        number(totals.tokens()),
        number(totals.saved()),
        percent(totals.percent()),
        percent(totals.newPercent()));
  }

  private static void printLine(final String name, final String... columns) {
    System.out.printf(
        "%-26s %9s %14s %13s %7s %9s%n",
        name.length() > 26 ? name.substring(0, 26) : name,
        columns[0],
        columns[1],
        columns[2],
        columns[3],
        columns[4]);
  }

  static String number(final long value) {
    return String.format(Locale.ROOT, "%,d", value);
  }

  static String percent(final double value) {
    return String.format(Locale.ROOT, "%.1f%%", value);
  }
}
