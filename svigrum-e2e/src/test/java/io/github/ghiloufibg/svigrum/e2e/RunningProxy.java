package io.github.ghiloufibg.svigrum.e2e;

import java.io.BufferedReader;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * The {@code svigrum proxy} command in its own process: the native executable named by the system
 * property {@code svigrum.executable}, or else the JVM build.
 */
final class RunningProxy implements AutoCloseable {
  private static final String BANNER = "Svigrum is listening on ";

  private final Process process;
  private final String url;

  private RunningProxy(final Process process, final String url) {
    this.process = process;
    this.url = url;
  }

  static List<String> command(final String... arguments) {
    final String executable = System.getProperty("svigrum.executable", "");
    final List<String> command = new ArrayList<>();
    if (executable.isBlank()) {
      command.add(Path.of(System.getProperty("java.home"), "bin", "java").toString());
      command.add("-cp");
      command.add(System.getProperty("java.class.path"));
      command.add("io.github.ghiloufibg.svigrum.cli.Main");
    } else {
      command.add(executable);
    }
    command.addAll(List.of(arguments));
    return command;
  }

  static RunningProxy start(final String upstream, final Path home, final String... options)
      throws IOException {
    return start(
        Map.of(
            "SVIGRUM_HOME", home.toString(),
            "OPENAI_TARGET_API_URL", upstream,
            "ANTHROPIC_TARGET_API_URL", upstream),
        ProcessBuilder.Redirect.INHERIT,
        options);
  }

  static RunningProxy start(
      final Map<String, String> settings,
      final ProcessBuilder.Redirect log,
      final String... options)
      throws IOException {
    final List<String> arguments = new ArrayList<>(List.of("proxy", "--port", "0"));
    arguments.addAll(List.of(options));
    final ProcessBuilder builder =
        new ProcessBuilder(command(arguments.toArray(String[]::new))).redirectError(log);
    builder.environment().put("SVIGRUM_DISABLE_KOMPRESS", "1");
    builder.environment().putAll(settings);
    final Process process = builder.start();
    final BufferedReader output = process.inputReader();
    for (String line = output.readLine(); line != null; line = output.readLine()) {
      if (line.startsWith(BANNER)) {
        return new RunningProxy(process, line.substring(BANNER.length()));
      }
    }
    throw new IOException("The proxy exited before listening");
  }

  String url() {
    return url;
  }

  @Override
  public void close() {
    process.destroy();
    process.onExit().join();
  }
}
