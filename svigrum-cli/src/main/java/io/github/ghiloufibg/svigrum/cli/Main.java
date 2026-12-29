package io.github.ghiloufibg.svigrum.cli;

import io.github.ghiloufibg.svigrum.core.Logging;
import io.github.ghiloufibg.svigrum.core.Settings;
import io.github.ghiloufibg.svigrum.core.SvigrumException;
import io.github.ghiloufibg.svigrum.core.Version;
import picocli.CommandLine;
import picocli.CommandLine.Command;

@Command(
    name = "svigrum",
    description = "Compresses what Copilot CLI sends to its model provider.",
    mixinStandardHelpOptions = true,
    versionProvider = Main.VersionText.class,
    subcommands = {
      ProxyCommand.class,
      WrapCommand.class,
      UnwrapCommand.class,
      HealthCommand.class,
      CompletionCommand.class,
      InitCommand.class,
      CopilotAuthCommand.class,
      DoctorCommand.class,
      McpCommand.class,
      SavingsCommand.class,
      DashboardCommand.class,
      MemoryCommand.class,
      OutputSavingsCommand.class,
      PerfCommand.class
    })
public final class Main {
  private final Settings settings;

  Main(final Settings settings) {
    this.settings = settings;
  }

  Settings settings() {
    return settings;
  }

  public static void main(final String[] arguments) {
    System.exit(run(arguments));
  }

  static int run(final String... arguments) {
    try {
      final Settings settings = Settings.load(System.getenv());
      Logging.configure(settings);
      return commandLine(settings).execute(arguments);
    } catch (final SvigrumException e) {
      System.err.println("svigrum: " + e.getMessage());
      return 1;
    }
  }

  static CommandLine commandLine(final Settings settings) {
    return new CommandLine(new Main(settings))
        .setExecutionExceptionHandler(
            (failure, command, parsed) -> {
              if (failure instanceof SvigrumException) {
                command.getErr().println("svigrum: " + failure.getMessage());
                return 1;
              }
              throw failure;
            });
  }

  static final class VersionText implements CommandLine.IVersionProvider {
    @Override
    public String[] getVersion() {
      return new String[] {
        "svigrum " + Version.CURRENT + " (behaves like Headroom " + Version.REFERENCE + ")"
      };
    }
  }
}
