package io.github.ghiloufibg.svigrum.cli;

import static io.github.ghiloufibg.svigrum.cli.SavingsCommand.number;
import static io.github.ghiloufibg.svigrum.cli.SavingsCommand.percent;

import io.github.ghiloufibg.svigrum.metrics.OutputSavings;
import io.github.ghiloufibg.svigrum.metrics.RequestLog;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.concurrent.Callable;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.ParentCommand;

@Command(
    name = "output-savings",
    description = "Shows how much shorter answers became, compared with untouched conversations.",
    mixinStandardHelpOptions = true)
final class OutputSavingsCommand implements Callable<Integer> {
  @ParentCommand private Main parent;

  @Option(names = "--days", description = "How far to look back (default: ${DEFAULT-VALUE}).")
  private int days = 90;

  @Override
  public Integer call() {
    final OutputSavings savings = new OutputSavings();
    new RequestLog(parent.settings().home())
        .since(Instant.now().minus(Duration.ofDays(days)))
        .forEach(
            entry ->
                entry
                    .answer()
                    .ifPresent(
                        answer ->
                            savings.add(
                                answer.isHeldOut(),
                                answer.group(),
                                answer.tokens(),
                                entry.conversation())));
    System.out.println("Answers to steered requests:   " + number(savings.steeredRequests()));
    System.out.println("Answers to untouched requests: " + number(savings.untouchedRequests()));
    final Optional<OutputSavings.Estimate> estimate = savings.estimate();
    if (estimate.isEmpty()) {
      System.out.println(
          """

          Not enough data for a comparison. It needs at least 5 steered and 5 untouched
          conversations of the same kind. SVIGRUM_OUTPUT_SHAPER=1 asks for shorter answers, and
          SVIGRUM_OUTPUT_HOLDOUT=0.1 leaves a tenth of the conversations untouched.""");
      return 0;
    }
    final OutputSavings.Estimate result = estimate.get();
    System.out.println("Compared requests:             " + number(result.requests()));
    System.out.println(
        "Output tokens saved:           "
            + number(Math.round(result.saved()))
            + " of "
            + number(Math.round(result.expected())));
    System.out.println(
        "Reduction:                     "
            + percent(result.percent())
            + " (95% confidence interval: "
            + percent(result.low())
            + " to "
            + percent(result.high())
            + ")");
    if (result.low() <= 0 && result.high() >= 0) {
      System.out.println("The interval includes zero, so this may be chance.");
    }
    return 0;
  }
}
