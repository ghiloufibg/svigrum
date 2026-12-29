package io.github.ghiloufibg.svigrum.proxy;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.ghiloufibg.svigrum.core.Settings;
import io.github.ghiloufibg.svigrum.core.SvigrumConfigException;
import io.github.ghiloufibg.svigrum.testkit.FakeProvider;
import io.github.ghiloufibg.svigrum.testkit.Reply;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class RetriesTest {
  private record Outcome(HttpResponse<String> response, int attempts) {}

  private static Outcome post(
      final Map<String, String> more, final String path, final String body, final Reply first)
      throws Exception {
    final Map<String, String> values =
        new HashMap<>(
            Map.of(
                "SVIGRUM_STATELESS", "1",
                "SVIGRUM_DETECT_BACKEND", "regex",
                "SVIGRUM_RETRY_BASE_DELAY_MS", "1",
                "SVIGRUM_RETRY_MAX_DELAY_MS", "1000"));
    values.putAll(more);
    final Settings settings = Settings.of(values);
    try (FakeProvider provider = FakeProvider.start();
        HttpClient client = HttpClient.newHttpClient()) {
      provider.rule(any -> provider.requests().size() <= 1 ? first : Reply.text("ok"));
      final ProxyConfig config =
          ProxyConfig.from(settings).withPort(0).withOpenAiUrl(provider.url());
      try (ProxyServer proxy = ProxyServer.start(config, settings)) {
        final HttpRequest request =
            HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + proxy.port() + path))
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build();
        final HttpResponse<String> response =
            client.send(request, HttpResponse.BodyHandlers.ofString());
        return new Outcome(response, provider.requests().size());
      }
    }
  }

  private static Reply failure(final int status, final String... headers) {
    final Map<String, String> map = new HashMap<>();
    for (int i = 0; i < headers.length; i += 2) {
      map.put(headers[i], headers[i + 1]);
    }
    return new Reply.Raw(status, map, "failed".getBytes(UTF_8));
  }

  @ParameterizedTest
  @CsvSource({
    "429, false, 2", "529, false, 2", "503, false, 2", "500, false, 2", "400, false, 1",
    "401, false, 1", "429, true, 2", "529, true, 2", "503, true, 1", "400, true, 1"
  })
  void a_failure_that_may_pass_is_tried_again(
      final int status, final boolean streamed, final int attempts) throws Exception {
    for (final String optimize : new String[] {"0", "1"}) {
      final String body =
          "{\"model\":\"m\",\"messages\":[{\"role\":\"user\",\"content\":\"Hi\"}],\"stream\":%s}"
              .formatted(streamed);
      final Outcome outcome =
          post(
              Map.of("SVIGRUM_NO_OPTIMIZE", optimize),
              "/v1/chat/completions",
              body,
              failure(status));
      assertThat(outcome.attempts()).isEqualTo(attempts);
      assertThat(outcome.response().statusCode()).isEqualTo(attempts == 1 ? status : 200);
    }
  }

  @Test
  void an_overload_that_lasts_is_reported_at_once() throws Exception {
    final String path = "/v1/chat/completions";
    assertThat(post(Map.of(), path, "{}", failure(429, "Retry-After", "3")).attempts()).isOne();
    assertThat(post(Map.of(), path, "{}", failure(429, "x-should-retry", "False")).attempts())
        .isOne();
    assertThat(
            post(
                    Map.of("SVIGRUM_RETRY_MAX_ATTEMPTS", "1"),
                    path,
                    "{}",
                    failure(429, "Retry-After", "0"))
                .attempts())
        .isOne();
  }

  @Test
  void the_wait_that_the_upstream_asks_for_is_respected() throws Exception {
    final long start = System.nanoTime();
    final Outcome outcome =
        post(Map.of(), "/v1/chat/completions", "{}", failure(429, "Retry-After", "0.5"));
    assertThat(outcome.attempts()).isEqualTo(2);
    assertThat(Duration.ofNanos(System.nanoTime() - start)).isGreaterThan(Duration.ofMillis(500));
  }

  @Test
  void other_requests_are_sent_once() throws Exception {
    assertThat(post(Map.of(), "/v1/embeddings", "{}", failure(503)).attempts()).isOne();
  }

  @Test
  void delays_are_seconds_or_dates() {
    assertThat(Retries.delay("1.5")).contains(Duration.ofMillis(1500));
    assertThat(Retries.delay("-1")).contains(Duration.ZERO);
    assertThat(Retries.delay("soon")).isEmpty();
    assertThat(Retries.delay("NaN")).isEmpty();
    final String date =
        DateTimeFormatter.RFC_1123_DATE_TIME.format(
            Instant.now().plusSeconds(60).atOffset(ZoneOffset.UTC));
    assertThat(Retries.delay(date).orElseThrow())
        .isBetween(Duration.ofSeconds(50), Duration.ofSeconds(60));
    assertThatThrownBy(() -> Retries.from(Settings.of(Map.of("SVIGRUM_RETRY_MAX_ATTEMPTS", "0"))))
        .isInstanceOf(SvigrumConfigException.class);
  }
}
