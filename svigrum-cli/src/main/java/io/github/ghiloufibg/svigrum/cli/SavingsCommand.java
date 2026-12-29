package io.github.ghiloufibg.svigrum.cli;

import io.github.ghiloufibg.svigrum.core.json.JsonWriter;
import io.github.ghiloufibg.svigrum.metrics.Report;
import io.github.ghiloufibg.svigrum.metrics.RequestLog;
import io.github.ghiloufibg.svigrum.metrics.RequestRecord;
import io.github.ghiloufibg.svigrum.metrics.Totals;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Callable;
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

  @Option(
      names = "--csv",
      description = "Print one line for each day and model, for a spreadsheet.")
  private boolean csv;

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
    if (csv) {
      printCsv(entries);
    } else if (json) {
      System.out.println(JsonWriter.pretty(Report.of(entries, ZoneId.systemDefault())));
    } else if (entries.isEmpty()) {
      System.out.println("Nothing recorded in the last " + days + " days");
    } else {
      print(entries, now);
    }
    return 0;
  }

  /** Day and model, one line each, with no price where none is known rather than a false zero. */
  private static void printCsv(final List<RequestRecord> entries) {
    System.out.println(
        "date,model,requests,input_tokens,tokens_saved,percent_saved,cost_usd,saved_usd");
    final DateTimeFormatter day = DateTimeFormatter.ISO_LOCAL_DATE;
    Report.groups(
            entries,
            entry -> day.format(entry.time().atZone(ZoneId.systemDefault())) + "\t" + entry.model())
        .entrySet()
        .stream()
        .sorted(Map.Entry.comparingByKey())
        .forEach(
            group -> {
              final String[] key = group.getKey().split("\t", 2);
              final Totals totals = Totals.of(group.getValue());
              final boolean isUnpriced = totals.unpriced() == totals.requests();
              System.out.println(
                  String.join(
                      ",",
                      key[0],
                      quoted(key[1]),
                      Long.toString(totals.requests()),
                      Long.toString(totals.tokens()),
                      Long.toString(totals.saved()),
                      String.format(Locale.ROOT, "%.1f", totals.percent()),
                      isUnpriced ? "" : String.format(Locale.ROOT, "%.4f", totals.paid()),
                      isUnpriced ? "" : String.format(Locale.ROOT, "%.4f", totals.savedMoney())));
            });
  }

  private static String quoted(final String value) {
    return value.contains(",") || value.contains("\"")
        ? "\"" + value.replace("\"", "\"\"") + "\""
        : value;
  }

  private void print(final List<RequestRecord> entries, final Instant now) {
    printLine("", "requests", "input tokens", "saved", "%", "% of new", "cost", "saved");
    printTotals("Last 24 hours", since(entries, now.minus(Duration.ofDays(1))));
    if (days > 7) {
      printTotals("Last 7 days", since(entries, now.minus(Duration.ofDays(7))));
    }
    printTotals("Last " + days + " days", entries);

    System.out.println("\nBy model");
    Report.groups(entries, RequestRecord::model).forEach(SavingsCommand::printTotals);

    System.out.println("\nBy project");
    Report.groups(entries, Report::project).forEach(SavingsCommand::printTotals);

    System.out.println("\nLatest conversations");
    Report.groups(entries, RequestRecord::conversation).values().stream()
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
            + " counts tokens when they\nare sent for the first time. Money is estimated from the"
            + " providers' list prices; a GitHub subscription is\nbilled differently.");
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
        percent(totals.newPercent()),
        money(totals, totals.paid()),
        money(totals, totals.savedMoney()));
  }

  private static void printLine(final String name, final String... columns) {
    System.out.printf(
        "%-26s %9s %14s %13s %7s %9s %10s %10s%n",
        name.length() > 26 ? name.substring(0, 26) : name,
        columns[0],
        columns[1],
        columns[2],
        columns[3],
        columns[4],
        columns[5],
        columns[6]);
  }

  private static String money(final Totals totals, final double value) {
    return totals.unpriced() == totals.requests()
        ? "unknown"
        : String.format(Locale.ROOT, "$%.2f", value);
  }

  static String number(final long value) {
    return String.format(Locale.ROOT, "%,d", value);
  }

  static String percent(final double value) {
    return String.format(Locale.ROOT, "%.1f%%", value);
  }
}
