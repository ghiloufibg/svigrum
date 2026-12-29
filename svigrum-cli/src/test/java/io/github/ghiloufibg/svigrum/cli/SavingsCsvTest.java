package io.github.ghiloufibg.svigrum.cli;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.ghiloufibg.svigrum.core.Settings;
import io.github.ghiloufibg.svigrum.metrics.RequestLog;
import io.github.ghiloufibg.svigrum.metrics.RequestRecord;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SavingsCsvTest {
  @TempDir private Path home;

  private static RequestRecord record(final String model, final int tokens, final int saved) {
    return new RequestRecord(
        Instant.now(),
        model,
        "c1",
        tokens,
        saved,
        tokens,
        saved,
        1,
        Map.of(),
        "",
        Optional.empty(),
        Optional.empty());
  }

  private String run(final String... arguments) {
    final PrintStream original = System.out;
    final ByteArrayOutputStream captured = new ByteArrayOutputStream();
    System.setOut(new PrintStream(captured, true, StandardCharsets.UTF_8));
    try {
      Main.commandLine(Settings.of(Map.of("SVIGRUM_HOME", home.toString()))).execute(arguments);
    } finally {
      System.setOut(original);
    }
    return captured.toString(StandardCharsets.UTF_8);
  }

  @Test
  void one_line_for_each_day_and_model_with_a_header() {
    final RequestLog log = new RequestLog(home);
    log.append(record("claude-haiku-5-5", 1000, 100));
    log.append(record("claude-haiku-5-5", 500, 50));
    log.append(record("unknown-model", 200, 20));

    final String[] lines = run("savings", "--csv").strip().lines().toArray(String[]::new);

    assertThat(lines[0])
        .isEqualTo(
            "date,model,requests,input_tokens,tokens_saved,percent_saved,cost_usd,saved_usd");
    assertThat(lines).hasSize(3);
    assertThat(lines[1]).contains(",claude-haiku-5-5,2,1500,150,10.0,");
    assertThat(lines[2]).contains(",unknown-model,1,200,20,10.0,,");
  }

  @Test
  void an_empty_log_still_prints_the_header() {
    assertThat(run("savings", "--csv").strip())
        .isEqualTo(
            "date,model,requests,input_tokens,tokens_saved,percent_saved,cost_usd,saved_usd");
  }
}
