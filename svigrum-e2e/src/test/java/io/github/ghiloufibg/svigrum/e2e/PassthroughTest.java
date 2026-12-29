package io.github.ghiloufibg.svigrum.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.ghiloufibg.svigrum.testkit.FakeAgent;
import io.github.ghiloufibg.svigrum.testkit.FakeProvider;
import io.github.ghiloufibg.svigrum.testkit.RecordedRequest;
import io.github.ghiloufibg.svigrum.testkit.Reply;
import io.github.ghiloufibg.svigrum.testkit.WireFormat;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

class PassthroughTest {
  private static final int TURNS = 30;

  @TempDir private Path folder;
  private FakeProvider provider;
  private RunningProxy proxy;

  @BeforeEach
  void startServers() throws IOException {
    provider = FakeProvider.start();
    proxy = RunningProxy.start(provider.url(), folder, "--no-optimize");
  }

  @AfterEach
  void stopServers() {
    proxy.close();
    provider.close();
  }

  static Stream<Arguments> formats() {
    return Stream.of(WireFormat.values())
        .flatMap(format -> Stream.of(true, false).map(stream -> Arguments.of(format, stream)));
  }

  @ParameterizedTest
  @MethodSource("formats")
  void a_long_session_passes_through_unchanged(final WireFormat format, final boolean streaming) {
    final Stream<Reply> calls =
        IntStream.range(1, TURNS)
            .mapToObj(i -> Reply.call("c" + i, "bash", "{\"cmd\":\"é " + i + "\"}"));
    provider.reply(
        Stream.concat(calls, Stream.of(Reply.text("Done, naïve ✓"))).toArray(Reply[]::new));
    final FakeAgent agent =
        new FakeAgent(
            proxy.url(),
            format,
            streaming,
            Map.of("User-Agent", "github-copilot/1.0", "Authorization", "Bearer sk-x"),
            Map.of("bash", arguments -> "output of " + arguments));
    assertThat(agent.run("Fix the build")).isEqualTo("Done, naïve ✓");
    assertThat(provider.requests()).hasSize(TURNS);
    assertThat(provider.requests().stream().map(RecordedRequest::body).toList())
        .containsExactlyElementsOf(agent.sent());
  }

  @Test
  void wrap_runs_the_agent_with_the_proxy_environment() throws Exception {
    Assumptions.assumeFalse(System.getProperty("os.name").startsWith("Windows"));
    final Path agent = folder.resolve("copilot");
    Files.writeString(
        agent,
        """
        #!/bin/sh
        echo "$COPILOT_PROVIDER_TYPE $COPILOT_PROVIDER_BASE_URL $COPILOT_PROVIDER_API_KEY $*"
        exit 7
        """);
    assertThat(agent.toFile().setExecutable(true)).isTrue();
    final ProcessBuilder builder =
        new ProcessBuilder(
            RunningProxy.command(
                "wrap",
                "copilot",
                "--port",
                "0",
                "--provider-type",
                "openai",
                "--",
                "--model",
                "gpt-4o",
                "-p",
                "do it"));
    builder.environment().put("PATH", folder + ":/usr/bin:/bin");
    builder.environment().put("COPILOT_PROVIDER_API_KEY", "sk-test");
    builder.environment().put("SVIGRUM_HOME", folder.toString());
    final Process process = builder.redirectError(ProcessBuilder.Redirect.INHERIT).start();
    final List<String> output = process.inputReader().lines().toList();
    assertThat(process.waitFor()).isEqualTo(7);
    assertThat(output).hasSize(1);
    assertThat(output.getFirst())
        .matches("openai http://127\\.0\\.0\\.1:\\d+/p/[^ ]+/v1 sk-test --model gpt-4o -p do it");
  }
}
