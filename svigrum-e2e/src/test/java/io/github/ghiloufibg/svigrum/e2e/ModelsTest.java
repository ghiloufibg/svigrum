package io.github.ghiloufibg.svigrum.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.ghiloufibg.svigrum.testkit.FakeAgent;
import io.github.ghiloufibg.svigrum.testkit.FakeProvider;
import io.github.ghiloufibg.svigrum.testkit.Reply;
import io.github.ghiloufibg.svigrum.testkit.WireFormat;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.CleanupMode;
import org.junit.jupiter.api.io.TempDir;

/** Downloads the real models into the given folder, or uses those that are there. */
@EnabledIfSystemProperty(named = "svigrum.models", matches = ".+")
class ModelsTest {
  private static final Duration LOADING_TIME = Duration.ofMinutes(5);

  private static final String OUTPUT = "def answer():\n    return 42\n\n".repeat(200);

  /** Windows may hold the log for a moment after the proxy has ended. */
  @TempDir(cleanup = CleanupMode.NEVER)
  private Path folder;

  private Map<String, String> settings(final FakeProvider provider) {
    return new HashMap<>(
        Map.of(
            "SVIGRUM_HOME",
            System.getProperty("svigrum.models"),
            "SVIGRUM_ALLOW_PUBLIC_DOWNLOADS",
            "1",
            "SVIGRUM_STATELESS",
            "1",
            "SVIGRUM_DETECT_BACKEND",
            "magika",
            "SVIGRUM_KOMPRESS",
            "1",
            "SVIGRUM_DEBUG",
            "1",
            "OPENAI_TARGET_API_URL",
            provider.url(),
            "ANTHROPIC_TARGET_API_URL",
            provider.url()));
  }

  private static final String PROSE =
      Stream.of("committee", "teacher", "gardener", "captain", "neighbour", "doctor", "singer")
          .flatMap(
              who ->
                  Stream.of("spring", "summer", "autumn", "winter")
                      .map(
                          season ->
                              "The %s who had been asked in the %s was of the opinion that the"
                                      .formatted(who, season)
                                  + " matter would have to be looked at again in the future."))
          .collect(Collectors.joining("\n", "", "\nNever change number 42.\n"));

  private static void run(final RunningProxy proxy, final String output) {
    final FakeAgent agent =
        new FakeAgent(
            proxy.url(), WireFormat.CHAT, true, Map.of(), Map.of("bash", ignored -> output));
    assertThat(agent.run("Go on")).isEqualTo("Done");
  }

  @Test
  void the_models_are_loaded_when_a_request_needs_them() throws Exception {
    final Path log = folder.resolve("log.txt");
    try (FakeProvider provider = FakeProvider.start();
        RunningProxy proxy =
            RunningProxy.start(settings(provider), ProcessBuilder.Redirect.to(log.toFile()))) {
      provider.rule(
          request ->
              request.json().list("messages").size() > 2
                  ? Reply.text("Done")
                  : Reply.call("c1", "bash", "{\"command\":\"make\"}"));
      assertThat(log).content().doesNotContain("Magika");
      run(proxy, OUTPUT);
      final Instant end = Instant.now().plus(LOADING_TIME);
      while (!Files.readString(log).contains("Magika")) {
        assertThat(Instant.now()).isBefore(end);
        Thread.sleep(50);
      }
      assertThat(log).content().contains("Magika is ready");
      run(proxy, OUTPUT);
    }
    assertThat(log).content().doesNotContain("failed");
  }

  @Test
  void prose_is_shortened_once_the_model_is_there() throws Exception {
    final Path log = folder.resolve("log.txt");
    try (FakeProvider provider = FakeProvider.start();
        RunningProxy proxy =
            RunningProxy.start(settings(provider), ProcessBuilder.Redirect.to(log.toFile()))) {
      provider.rule(
          request ->
              request.json().list("messages").size() > 2
                  ? Reply.text("Done")
                  : Reply.call("c1", "bash", "{\"command\":\"make\"}"));
      run(proxy, PROSE);
      final Instant end = Instant.now().plus(LOADING_TIME);
      while (!Files.readString(log).contains("Kompress is ready")) {
        assertThat(Instant.now()).isBefore(end);
        Thread.sleep(50);
      }
      // The same text would be sent again as it was sent before.
      run(proxy, PROSE.replace("42", "43"));
      assertThat(new String(provider.requests().getLast().body(), StandardCharsets.UTF_8))
          .contains(" words compressed to ")
          .contains("Never change number 43.");
    }
    assertThat(log).content().doesNotContain("failed");
  }

  @Test
  void memories_are_found_by_their_meaning() throws Exception {
    final Path log = folder.resolve("log.txt");
    final String fact = "The project stores its data in PostgreSQL";
    try (FakeProvider provider = FakeProvider.start()) {
      final Map<String, String> settings = settings(provider);
      settings.remove("SVIGRUM_STATELESS");
      settings.put("SVIGRUM_MEMORY", "1");
      settings.put("SVIGRUM_MEMORY_PROJECT_ROOT", folder.toString());
      try (RunningProxy proxy =
          RunningProxy.start(settings, ProcessBuilder.Redirect.to(log.toFile()))) {
        provider.rule(
            request ->
                request.json().list("messages").size() > 2
                    ? Reply.text("Done")
                    : Reply.call("m1", "memory_save", "{\"content\":\"" + fact + "\"}"));
        assertThat(ask(proxy, "Remember that")).isEqualTo("Done");
        final Instant end = Instant.now().plus(LOADING_TIME);
        while (!Files.readString(log).contains("Finding memories by meaning is ready")) {
          assertThat(Instant.now()).isBefore(end);
          Thread.sleep(50);
        }
        provider.rule(request -> Reply.text("Done"));
        ask(proxy, "Which database do we use?");
        assertThat(new String(provider.requests().getLast().body(), StandardCharsets.UTF_8))
            .contains(fact);
        ask(proxy, "Write a poem about the sea");
        assertThat(new String(provider.requests().getLast().body(), StandardCharsets.UTF_8))
            .doesNotContain(fact);
      }
    }
  }

  private static String ask(final RunningProxy proxy, final String question) {
    return new FakeAgent(
            proxy.url(), WireFormat.CHAT, true, Map.of(), Map.of("bash", ignored -> ""))
        .run(question);
  }
}
