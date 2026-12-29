package io.github.ghiloufibg.svigrum.proxy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.Headers;
import io.github.ghiloufibg.svigrum.core.Settings;
import io.github.ghiloufibg.svigrum.core.SvigrumConfigException;
import io.github.ghiloufibg.svigrum.testkit.FakeProvider;
import java.net.InetAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.OptionalInt;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

class RateLimitTest {
  private final AtomicLong now = new AtomicLong(Long.MAX_VALUE - 5);

  private void passes(final long seconds) {
    now.addAndGet(TimeUnit.SECONDS.toNanos(seconds));
  }

  @Test
  void requests_come_back_steadily() {
    final RateLimit limit = new RateLimit(2, OptionalInt.empty(), now::get);
    assertThat(limit.request("a")).isEmpty();
    assertThat(limit.request("a")).isEmpty();
    assertThat(limit.request("a")).contains(Duration.ofSeconds(30));
    assertThat(limit.request("b")).isEmpty();
    passes(30);
    assertThat(limit.request("a")).isEmpty();
    assertThat(limit.request("a")).isPresent();
    passes(600);
    assertThat(limit.request("a")).isEmpty();
    assertThat(limit.request("a")).isEmpty();
    assertThat(limit.request("a")).isPresent();
    assertThat(limit.tokens("a", Long.MAX_VALUE)).isEmpty();
  }

  @Test
  void a_request_larger_than_a_minute_allows_is_paid_off_afterwards() {
    final RateLimit limit = new RateLimit(60, OptionalInt.of(100), now::get);
    assertThat(limit.tokens("a", 250)).isEmpty();
    assertThat(limit.tokens("a", 50)).contains(Duration.ofSeconds(120));
    passes(120);
    assertThat(limit.tokens("a", 50)).isEmpty();
  }

  @Test
  void only_trusted_callers_are_told_apart_by_their_credentials() throws Exception {
    final RateLimit limit = new RateLimit(60, OptionalInt.empty(), now::get);
    final InetAddress address = InetAddress.getByName("192.0.2.1");
    final Headers first = Headers.of("Authorization", "Bearer secret-1");
    final Headers second = Headers.of("Authorization", "Bearer secret-2");
    assertThat(limit.caller(address, first, true))
        .isEqualTo(limit.caller(address, first, true))
        .isNotEqualTo(limit.caller(address, second, true))
        .doesNotContain("secret");
    assertThat(limit.caller(address, first, false)).isEqualTo(limit.caller(address, second, false));
    assertThat(limit.caller(InetAddress.getByName("2001:db8::1"), first, false))
        .isEqualTo(limit.caller(InetAddress.getByName("2001:db8::2:1"), first, false))
        .isNotEqualTo(limit.caller(InetAddress.getByName("2001:db8:0:1::1"), first, false));
  }

  @Test
  void settings_are_checked() {
    assertThat(RateLimit.from(Settings.of(Map.of("SVIGRUM_NO_RATE_LIMIT", "1")))).isEmpty();
    for (final String name : List.of("SVIGRUM_RPM", "HEADROOM_TPM")) {
      assertThatThrownBy(() -> RateLimit.from(Settings.of(Map.of(name, "0"))))
          .isInstanceOf(SvigrumConfigException.class);
    }
  }

  @Test
  void the_agent_learns_when_to_come_back() throws Exception {
    final Settings settings =
        Settings.of(
            Map.of(
                "SVIGRUM_STATELESS", "1", "SVIGRUM_DETECT_BACKEND", "regex", "SVIGRUM_RPM", "1"));
    try (FakeProvider provider = FakeProvider.start();
        HttpClient client = HttpClient.newHttpClient();
        ProxyServer proxy =
            ProxyServer.start(
                ProxyConfig.from(settings).withPort(0).withOpenAiUrl(provider.url()), settings)) {
      final HttpRequest request =
          HttpRequest.newBuilder(
                  URI.create("http://127.0.0.1:" + proxy.port() + "/v1/chat/completions"))
              .POST(HttpRequest.BodyPublishers.ofString("{}"))
              .build();
      assertThat(client.send(request, HttpResponse.BodyHandlers.discarding()).statusCode())
          .isEqualTo(200);
      final HttpResponse<String> refused =
          client.send(request, HttpResponse.BodyHandlers.ofString());
      assertThat(refused.statusCode()).isEqualTo(429);
      assertThat(refused.headers().firstValueAsLong("retry-after").orElse(0)).isBetween(50L, 60L);
      assertThat(refused.body()).contains("rate_limited");
      assertThat(provider.requests()).hasSize(1);
    }
  }
}
