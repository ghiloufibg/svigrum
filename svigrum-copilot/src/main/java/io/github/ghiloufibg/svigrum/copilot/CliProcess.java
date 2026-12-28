package io.github.ghiloufibg.svigrum.copilot;

import io.github.ghiloufibg.svigrum.core.SvigrumConfigException;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import sun.misc.Signal;
import sun.misc.SignalHandler;

/** Finds the agent's executable and runs it in the current terminal. */
public final class CliProcess {
  private static final String NAME = "copilot";
  private static final List<String> WINDOWS_SUFFIXES = List.of(".exe", ".cmd", ".bat");

  private CliProcess() {}

  public static Optional<Path> find(final Map<String, String> environment) {
    final boolean windows = System.getProperty("os.name", "").startsWith("Windows");
    final List<String> suffixes = windows ? WINDOWS_SUFFIXES : List.of("");
    for (final String directory : searchPath(environment).split(File.pathSeparator)) {
      for (final String suffix : suffixes) {
        final Path candidate = Path.of(directory.isEmpty() ? "." : directory, NAME + suffix);
        if (Files.isRegularFile(candidate) && Files.isExecutable(candidate)) {
          return Optional.of(candidate.toAbsolutePath());
        }
      }
    }
    return Optional.empty();
  }

  // Windows spells the variable "Path".
  private static String searchPath(final Map<String, String> environment) {
    return environment.entrySet().stream()
        .filter(entry -> entry.getKey().equalsIgnoreCase("PATH"))
        .map(Map.Entry::getValue)
        .findFirst()
        .orElse("");
  }

  /** Runs the agent until it exits and returns its exit code. */
  public static int run(
      final Path executable, final List<String> arguments, final Map<String, String> environment) {
    final List<String> command = new ArrayList<>();
    command.add(executable.toString());
    command.addAll(arguments);
    final ProcessBuilder builder = new ProcessBuilder(command).inheritIO();
    builder.environment().clear();
    builder.environment().putAll(environment);
    // Ctrl+C belongs to the agent, which shares this terminal and may use it to cancel a turn.
    final SignalHandler previous = Signal.handle(new Signal("INT"), SignalHandler.SIG_IGN);
    try {
      return waitFor(builder.start());
    } catch (final IOException e) {
      throw new SvigrumConfigException("Cannot start " + executable + ": " + e.getMessage(), e);
    } finally {
      Signal.handle(new Signal("INT"), previous);
    }
  }

  private static int waitFor(final Process process) {
    final Thread stop = new Thread(process::destroy);
    Runtime.getRuntime().addShutdownHook(stop);
    try {
      return process.waitFor();
    } catch (final InterruptedException e) {
      process.destroy();
      Thread.currentThread().interrupt();
      return 1;
    } finally {
      removeHook(stop);
    }
  }

  private static void removeHook(final Thread hook) {
    try {
      Runtime.getRuntime().removeShutdownHook(hook);
    } catch (final IllegalStateException e) {
      // Already shutting down: the hook is running, which is what it is for.
    }
  }
}
