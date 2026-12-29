package io.github.ghiloufibg.svigrum.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.ghiloufibg.svigrum.core.json.Json;
import io.github.ghiloufibg.svigrum.core.json.JsonWriter;
import io.github.ghiloufibg.svigrum.testkit.FakeGitHub;
import io.github.ghiloufibg.svigrum.testkit.FakeProvider;
import io.github.ghiloufibg.svigrum.testkit.RecordedRequest;
import io.github.ghiloufibg.svigrum.testkit.Reply;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * Runs the real Copilot CLI, found in the folder named by {@code svigrum.agent.folder}. With {@code
 * svigrum.captures} set, the requests are also saved there.
 */
@EnabledIfSystemProperty(named = "svigrum.agent.folder", matches = ".+")
class RealCliSmokeTest {
  private static final String COMMAND = "echo smoke > made.txt";

  @TempDir private Path folder;

  @ParameterizedTest
  @CsvSource({
    "anthropic, , claude-sonnet-4-5",
    "openai, completions, gpt-4o",
    "openai, responses, gpt-5"
  })
  void the_real_cli_completes_a_task(
      final String provider, final String wireApi, final String model) throws Exception {
    try (FakeProvider upstream = FakeProvider.start()) {
      upstream.rule(RealCliSmokeTest::answer);
      final Process process = start(upstream.url(), provider, wireApi, model);
      final String output = new String(process.getInputStream().readAllBytes());
      assertThat(process.waitFor(2, TimeUnit.MINUTES)).isTrue();
      capture(upstream.requests(), provider + "-" + wireApi);
      assertThat(output).contains("All done");
      assertThat(process.exitValue()).isZero();
      assertThat(folder.resolve("made.txt")).hasContent("smoke");
      assertThat(upstream.requests()).hasSizeGreaterThanOrEqualTo(2);
    }
  }

  private static Reply answer(final RecordedRequest request) {
    final String body = new String(request.body());
    if (body.contains(COMMAND)) {
      return Reply.text("All done");
    }
    final Json.Obj arguments =
        Json.object("command", Json.of(COMMAND), "description", Json.of("Create a file"));
    return Reply.call("call_1", "bash", JsonWriter.COMPACT.write(arguments));
  }

  /** The proxy leaves this to the CLI. */
  @ParameterizedTest
  @CsvSource({
    "anthropic, , claude-sonnet-4-5",
    "openai, completions, gpt-4o",
    "openai, responses, gpt-5"
  })
  void the_real_cli_repeats_failed_requests(
      final String provider, final String wireApi, final String model) throws Exception {
    try (FakeProvider upstream = FakeProvider.start()) {
      final AtomicInteger requests = new AtomicInteger();
      upstream.rule(
          request ->
              requests.incrementAndGet() == 1
                  ? new Reply.Raw(503, Map.of(), "{\"error\":{\"message\":\"busy\"}}".getBytes())
                  : Reply.text("All done"));
      final Process process = start(upstream.url(), provider, wireApi, model);
      final String output = new String(process.getInputStream().readAllBytes());
      assertThat(process.waitFor(2, TimeUnit.MINUTES)).isTrue();
      assertThat(output).contains("All done");
    }
  }

  @Test
  void the_real_cli_calls_the_mcp_tools() throws Exception {
    final Path agentHome = folder.resolve(".copilot");
    final ProcessBuilder install = new ProcessBuilder(RunningProxy.command("mcp", "install"));
    install.environment().put("COPILOT_HOME", agentHome.toString());
    assertThat(install.inheritIO().start().waitFor()).isZero();

    try (FakeProvider upstream = FakeProvider.start()) {
      upstream.rule(RealCliSmokeTest::compressWithMcp);
      final Process process =
          run(
              List.of(
                  "wrap",
                  "copilot",
                  "--port",
                  "0",
                  "--provider-type",
                  "openai",
                  "--openai-api-url",
                  upstream.url()),
              "gpt-4o",
              Map.of(
                  "COPILOT_HOME",
                  agentHome.toString(),
                  "COPILOT_PROVIDER_API_KEY",
                  "sk-smoke-test"));
      final String output = new String(process.getInputStream().readAllBytes());
      assertThat(process.waitFor(2, TimeUnit.MINUTES)).isTrue();
      capture(upstream.requests(), "mcp");
      assertThat(upstream.requests()).as(output).isNotEmpty();
      assertThat(new String(upstream.requests().getFirst().body()))
          .contains("svigrum-compress", "svigrum-retrieve", "svigrum-stats");
      assertThat(output).contains("All done");
    }
  }

  /** Says "All done" only after a tool result that came from our server. */
  private static Reply compressWithMcp(final RecordedRequest request) {
    if (new String(request.body()).contains("The retrieve tool gives the original back")) {
      return Reply.text("All done");
    }
    final String log =
        IntStream.range(0, 300)
            .mapToObj(i -> i == 150 ? "ERROR: broken" : "INFO compiling file" + i + ".c")
            .collect(Collectors.joining("\n"));
    return request.json().list("messages").size() > 4
        ? Reply.text("The tool did not answer")
        : Reply.call(
            "call_1",
            "svigrum-compress",
            JsonWriter.COMPACT.write(Json.object("content", Json.of(log))));
  }

  /** Without the model that compares meanings, common words decide. */
  @ParameterizedTest
  @CsvSource({
    "anthropic, , claude-sonnet-4-5",
    "openai, completions, gpt-4o",
    "openai, responses, gpt-5"
  })
  void what_one_session_saves_is_known_in_the_next(
      final String provider, final String wireApi, final String model) throws Exception {
    final Map<String, String> memory = Map.of("SVIGRUM_MEMORY", "1", "SVIGRUM_OFFLINE", "1");
    final String fact = "Every file that you create needs a licence line";
    try (FakeProvider upstream = FakeProvider.start()) {
      upstream.rule(
          request ->
              new String(request.body()).contains("\\\"saved\\\"")
                  ? Reply.text("All done")
                  : Reply.call("m1", "memory_save", "{\"content\":\"" + fact + "\"}"));
      final String output = finish(start(upstream.url(), provider, wireApi, model, memory));
      assertThat(output).contains("All done").doesNotContain("memory_save");

      upstream.rule(request -> Reply.text("All done"));
      assertThat(finish(start(upstream.url(), provider, wireApi, model, memory)))
          .contains("All done");
      assertThat(new String(upstream.requests().getLast().body())).contains("] " + fact);

      final String id = memoryCommand("list").replaceAll("(?s).*\\n  (\\w+)  .*", "$1");
      assertThat(memoryCommand("export")).contains(fact);
      assertThat(memoryCommand("delete", id)).contains(id + " deleted");
      assertThat(memoryCommand("list")).contains("Nothing is saved");
      finish(start(upstream.url(), provider, wireApi, model, memory));
      assertThat(new String(upstream.requests().getLast().body()))
          .contains("memory_save")
          .doesNotContain(fact);
    }
  }

  private String memoryCommand(final String... arguments) throws Exception {
    final List<String> all = new ArrayList<>(List.of("memory"));
    all.addAll(List.of(arguments));
    final ProcessBuilder builder =
        new ProcessBuilder(RunningProxy.command(all.toArray(String[]::new)))
            .directory(folder.toFile())
            .redirectErrorStream(true);
    builder.environment().put("SVIGRUM_HOME", folder.resolve(".svigrum").toString());
    return finish(builder.start());
  }

  private static String finish(final Process process) throws Exception {
    final String output = new String(process.getInputStream().readAllBytes());
    assertThat(process.waitFor(2, TimeUnit.MINUTES)).isTrue();
    return output;
  }

  @Test
  void the_real_cli_uses_a_github_login() throws Exception {
    try (FakeGitHub gitHub = FakeGitHub.start()) {
      gitHub.modelRule(RealCliSmokeTest::answer);
      final Map<String, String> login = new HashMap<>(gitHub.environment());
      login.put("GITHUB_COPILOT_TOKEN", FakeGitHub.GITHUB_TOKEN);
      final Process process =
          run(List.of("wrap", "copilot", "--port", "0", "--subscription"), "gpt-5", login);
      final String output = new String(process.getInputStream().readAllBytes());
      assertThat(process.waitFor(2, TimeUnit.MINUTES)).isTrue();
      capture(gitHub.server().requests(), "github-subscription");
      assertThat(output).contains("All done").doesNotContain("fake-api-token");
      assertThat(folder.resolve("made.txt")).hasContent("smoke");
    }
  }

  /** Offline, the CLI then stops before its first request, so this only covers the choice. */
  @Test
  void without_a_provider_key_the_github_login_is_chosen() throws Exception {
    try (FakeGitHub gitHub = FakeGitHub.start()) {
      gitHub.modelRule(RealCliSmokeTest::answer);
      final Map<String, String> login = new HashMap<>(gitHub.environment());
      login.put("GITHUB_COPILOT_TOKEN", FakeGitHub.GITHUB_TOKEN);
      final Process process = run(List.of("wrap", "copilot", "--port", "0"), "gpt-5", login);
      final String output = new String(process.getInputStream().readAllBytes());
      assertThat(process.waitFor(2, TimeUnit.MINUTES)).isTrue();
      assertThat(output)
          .contains("using your GitHub login", "Offline mode requires a local model provider")
          .doesNotContain("fake-api-token");
    }
  }

  private Process start(
      final String upstream, final String provider, final String wireApi, final String model)
      throws IOException {
    return start(upstream, provider, wireApi, model, Map.of());
  }

  private Process start(
      final String upstream,
      final String provider,
      final String wireApi,
      final String model,
      final Map<String, String> variables)
      throws IOException {
    final Map<String, String> environment = new HashMap<>(variables);
    environment.put("COPILOT_PROVIDER_API_KEY", "sk-smoke-test");
    final List<String> arguments =
        new ArrayList<>(List.of("wrap", "copilot", "--port", "0", "--provider-type", provider));
    if (wireApi != null) {
      arguments.addAll(List.of("--wire-api", wireApi));
    }
    arguments.addAll(List.of("--openai-api-url", upstream, "--anthropic-api-url", upstream));
    return run(arguments, model, environment);
  }

  private Process run(
      final List<String> wrap, final String model, final Map<String, String> variables)
      throws IOException {
    final List<String> arguments = new ArrayList<>(wrap);
    arguments.addAll(
        List.of("--", "--model", model, "--allow-all-tools", "-p", "Create the file made.txt"));
    final ProcessBuilder builder =
        new ProcessBuilder(RunningProxy.command(arguments.toArray(String[]::new)))
            .directory(folder.toFile())
            .redirectInput(ProcessBuilder.Redirect.from(new File("/dev/null")))
            .redirectErrorStream(true);
    final Map<String, String> environment = builder.environment();
    environment.merge(
        "PATH",
        System.getProperty("svigrum.agent.folder"),
        (path, agent) -> agent + File.pathSeparator + path);
    environment.put("SVIGRUM_DISABLE_KOMPRESS", "1");
    environment.put("COPILOT_OFFLINE", "true");
    environment.put("HOME", folder.toString());
    environment.put("SVIGRUM_HOME", folder.resolve(".svigrum").toString());
    environment.putAll(variables);
    return builder.start();
  }

  private static void capture(final List<RecordedRequest> requests, final String name)
      throws IOException {
    final String target = System.getProperty("svigrum.captures", "");
    if (target.isBlank()) {
      return;
    }
    final Path directory = Files.createDirectories(Path.of(target, name));
    for (int i = 0; i < requests.size(); i++) {
      final RecordedRequest request = requests.get(i);
      Files.write(directory.resolve(i + ".json"), request.body());
      Files.writeString(
          directory.resolve(i + ".txt"),
          request.method() + " " + request.path() + "\n" + request.headers().entrySet());
    }
  }
}
