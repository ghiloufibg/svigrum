package io.github.ghiloufibg.svigrum.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.ghiloufibg.svigrum.testkit.FakeAgent;
import io.github.ghiloufibg.svigrum.testkit.FakeGitHub;
import io.github.ghiloufibg.svigrum.testkit.Reply;
import io.github.ghiloufibg.svigrum.testkit.WireFormat;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.CleanupMode;
import org.junit.jupiter.api.io.TempDir;

class SubscriptionSessionTest {
  /** Tokens are renewed a minute early, so this one works for three seconds. */
  private static final Duration SHORT_LIFETIME = Duration.ofSeconds(63);

  private static final Duration LONG_TOOL_CALL = Duration.ofSeconds(4);
  private static final String EXCHANGE = "/copilot_internal/v2/token";

  /** Windows may hold the log for a moment after the proxy has ended. */
  @TempDir(cleanup = CleanupMode.NEVER)
  private Path folder;

  @Test
  void a_session_survives_a_token_renewal_and_leaks_no_token() throws Exception {
    final Path log = folder.resolve("proxy.log");
    try (FakeGitHub gitHub = FakeGitHub.start()) {
      final Map<String, String> settings = settings(gitHub);
      final String login = run(settings, "copilot-auth", "login");
      assertThat(login).contains("ABCD-1234").contains("Logged in, token sha256:");
      gitHub
          .tokenLifetime(SHORT_LIFETIME)
          .modelRule(
              request ->
                  new String(request.body()).contains("slow result")
                      ? Reply.text("All done")
                      : Reply.call("c1", "bash", "{}"));
      try (RunningProxy proxy =
          RunningProxy.start(settings, ProcessBuilder.Redirect.to(log.toFile()))) {
        final FakeAgent agent =
            new FakeAgent(
                proxy.url(),
                WireFormat.RESPONSES,
                true,
                Map.of("Authorization", "Bearer svigrum-managed"),
                Map.of("bash", arguments -> slowly("slow result")));
        assertThat(agent.run("Fix the build")).isEqualTo("All done");
        assertThat(run(settings, "unwrap", "copilot", "--port", port(proxy))).contains("Stopped");
      }
      assertThat(gitHub.requests("/responses")).hasSize(2);
      assertThat(gitHub.requests(EXCHANGE)).hasSize(2);
      assertThat(run(settings, "copilot-auth", "logout")).contains("Logged out");
      assertThat(run(settings, "copilot-auth", "status")).contains("Not logged in");
      assertThat(login + Files.readString(log))
          .contains("/v1/responses")
          .doesNotContain(FakeGitHub.GITHUB_TOKEN, "fake-api-token", "fake-device-code");
    }
  }

  private Map<String, String> settings(final FakeGitHub gitHub) {
    final Map<String, String> settings = new HashMap<>(gitHub.environment());
    settings.put("OPENAI_TARGET_API_URL", gitHub.server().url());
    settings.put("GITHUB_COPILOT_USE_TOKEN_EXCHANGE", "true");
    settings.put("SVIGRUM_HOME", folder.toString());
    settings.put("SVIGRUM_DEBUG", "1");
    return settings;
  }

  private static String port(final RunningProxy proxy) {
    return proxy.url().replaceFirst("^.*:", "");
  }

  private static String slowly(final String result) {
    try {
      Thread.sleep(LONG_TOOL_CALL);
    } catch (final InterruptedException e) {
      Thread.currentThread().interrupt();
    }
    return result;
  }

  private static String run(final Map<String, String> settings, final String... arguments)
      throws IOException {
    final ProcessBuilder builder =
        new ProcessBuilder(RunningProxy.command(arguments)).redirectErrorStream(true);
    builder.environment().putAll(settings);
    return new String(builder.start().getInputStream().readAllBytes());
  }
}
