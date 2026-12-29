package io.github.ghiloufibg.svigrum.cli;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.ghiloufibg.svigrum.core.Settings;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import org.junit.jupiter.api.Test;

class CompletionCommandTest {
  @Test
  void the_script_knows_the_commands() {
    final PrintStream original = System.out;
    final ByteArrayOutputStream captured = new ByteArrayOutputStream();
    System.setOut(new PrintStream(captured, true, StandardCharsets.UTF_8));
    final int exit;
    try {
      exit = Main.commandLine(Settings.of(Map.of())).execute("completion");
    } finally {
      System.setOut(original);
    }
    final String script = captured.toString(StandardCharsets.UTF_8);

    assertThat(exit).isZero();
    assertThat(script).startsWith("#!/usr/bin/env bash").contains("savings", "doctor", "health");
  }
}
