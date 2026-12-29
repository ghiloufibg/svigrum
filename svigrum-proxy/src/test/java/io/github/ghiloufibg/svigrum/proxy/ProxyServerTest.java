package io.github.ghiloufibg.svigrum.proxy;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.ghiloufibg.svigrum.core.Settings;
import io.github.ghiloufibg.svigrum.core.SvigrumConfigException;
import io.github.ghiloufibg.svigrum.core.json.JsonReader;
import io.github.ghiloufibg.svigrum.testkit.FakeProvider;
import io.github.ghiloufibg.svigrum.testkit.RecordedRequest;
import io.github.ghiloufibg.svigrum.testkit.Reply;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.zip.GZIPOutputStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class ProxyServerTest {
  private static final Settings SETTINGS =
      Settings.of(
          Map.of(
              "SVIGRUM_MAX_BODY_MB",
              "1",
              "SVIGRUM_STATELESS",
              "1",
              "SVIGRUM_RETRY_BASE_DELAY_MS",
              "1",
              "SVIGRUM_RETRY_MAX_DELAY_MS",
              "5",
              "SVIGRUM_DETECT_BACKEND",
              "regex"));

  private final HttpClient client = HttpClient.newHttpClient();
  private FakeProvider provider;
  private ProxyServer proxy;

  @BeforeEach
  void startServers() {
    provider = FakeProvider.start();
    proxy = startProxy(provider.url());
  }

  @AfterEach
  void stopServers() {
    proxy.close();
    provider.close();
  }

  private static ProxyServer startProxy(final String upstream) {
    return ProxyServer.start(
        ProxyConfig.from(SETTINGS)
            .withPort(0)
            .withOpenAiUrl(upstream)
            .withAnthropicUrl(upstream + "/anthropic"),
        SETTINGS);
  }

  private HttpRequest.Builder request(final String path) {
    return HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + proxy.port() + path));
  }

  private HttpResponse<byte[]> send(final HttpRequest.Builder request)
      throws IOException, InterruptedException {
    return client.send(request.build(), HttpResponse.BodyHandlers.ofByteArray());
  }

  private static HttpRequest.BodyPublisher body(final String text) {
    return HttpRequest.BodyPublishers.ofString(text);
  }

  @Test
  void bodies_pass_through_byte_for_byte() throws Exception {
    final String odd = "{ \"model\" : \"m\",\t\"x\":1.0, \"x\":2, \"u\":\"\\u00e9é\" }\n";
    provider.reply(new Reply.Raw(200, Map.of("X-Request-Id", "r1"), "{ \"a\" :1}".getBytes(UTF_8)));
    final HttpResponse<byte[]> response =
        send(request("/v1/chat/completions?a=b%20c").POST(body(odd)));
    final RecordedRequest seen = provider.requests().getFirst();
    assertThat(new String(seen.body(), UTF_8)).isEqualTo(odd);
    assertThat(seen.path()).isEqualTo("/v1/chat/completions");
    assertThat(seen.query()).isEqualTo("a=b%20c");
    assertThat(new String(response.body(), UTF_8)).isEqualTo("{ \"a\" :1}");
    assertThat(response.headers().firstValue("x-request-id")).contains("r1");
  }

  @Test
  void credentials_are_forwarded_and_internal_headers_are_not() throws Exception {
    send(
        request("/v1/chat/completions")
            .header("Authorization", "Bearer sk-x")
            .header("Accept-Encoding", "gzip, br")
            .header("X-Headroom-Bypass", "true")
            .header("TE", "trailers")
            .POST(body("{}")));
    final var headers = provider.requests().getFirst().headers();
    assertThat(headers.getFirst("Authorization")).isEqualTo("Bearer sk-x");
    assertThat(headers.getFirst("Accept-Encoding")).isEqualTo("gzip, br");
    assertThat(headers).doesNotContainKeys("X-headroom-bypass", "Te");
  }

  @Test
  void anthropic_requests_go_to_the_anthropic_upstream() throws Exception {
    send(request("/p/my%20app/v1/messages").POST(body("{}")));
    provider.reply(new Reply.Raw(200, Map.of(), "{}".getBytes(UTF_8)));
    send(request("/v1/models").header("anthropic-version", "2023-06-01").GET());
    assertThat(provider.requests())
        .extracting(RecordedRequest::path)
        .containsExactly("/anthropic/v1/messages", "/anthropic/v1/models");
  }

  @ParameterizedTest
  @ValueSource(ints = {400, 401, 429, 500, 529})
  void upstream_errors_reach_the_agent_unchanged(final int status) throws Exception {
    provider.rule(
        any -> new Reply.Raw(status, Map.of("Retry-After", "7"), "{\"error\":".getBytes(UTF_8)));
    final HttpResponse<byte[]> response = send(request("/v1/responses").POST(body("{}")));
    assertThat(response.statusCode()).isEqualTo(status);
    assertThat(response.headers().firstValue("retry-after")).contains("7");
    assertThat(new String(response.body(), UTF_8)).isEqualTo("{\"error\":");
  }

  @Test
  void compressed_answers_are_not_decoded() throws Exception {
    final ByteArrayOutputStream packed = new ByteArrayOutputStream();
    try (GZIPOutputStream gzip = new GZIPOutputStream(packed)) {
      gzip.write("hello".getBytes(UTF_8));
    }
    provider.reply(new Reply.Raw(200, Map.of("Content-Encoding", "gzip"), packed.toByteArray()));
    final HttpResponse<byte[]> response = send(request("/v1/responses").POST(body("{}")));
    assertThat(response.body()).isEqualTo(packed.toByteArray());
    assertThat(response.headers().firstValue("content-encoding")).contains("gzip");
  }

  @Test
  void streams_are_forwarded_as_they_arrive() throws Exception {
    final Duration pause = Duration.ofMillis(700);
    provider.reply(
        new Reply.Raw(
            200,
            Map.of("Content-Type", "text/event-stream"),
            List.of("data: 1\n\n".getBytes(UTF_8), "data: 2\n\n".getBytes(UTF_8)),
            pause));
    final long start = System.nanoTime();
    final HttpResponse<InputStream> response =
        client.send(
            request("/v1/responses").POST(body("{}")).build(),
            HttpResponse.BodyHandlers.ofInputStream());
    try (InputStream stream = response.body()) {
      assertThat(new String(stream.readNBytes(9), UTF_8)).isEqualTo("data: 1\n\n");
      assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(pause);
      assertThat(new String(stream.readAllBytes(), UTF_8)).isEqualTo("data: 2\n\n");
    }
  }

  @Test
  void a_broken_stream_looks_broken_to_the_agent() throws Exception {
    provider.reply(new Reply.Broken("data: 1\n\n".getBytes(UTF_8)));
    final HttpResponse<InputStream> response =
        client.send(
            request("/v1/responses").POST(body("{}")).build(),
            HttpResponse.BodyHandlers.ofInputStream());
    try (InputStream stream = response.body()) {
      assertThat(new String(stream.readNBytes(9), UTF_8)).isEqualTo("data: 1\n\n");
      assertThatThrownBy(stream::readAllBytes).isInstanceOf(IOException.class);
    }
    assertThat(statistic("interrupted_streams")).isEqualTo("1");
  }

  @Test
  void the_proxy_survives_an_agent_that_disconnects() throws Exception {
    provider.reply(
        new Reply.Raw(
            200,
            Map.of(),
            java.util.Collections.nCopies(20, new byte[100_000]),
            Duration.ofMillis(5)));
    try (Socket socket = new Socket(InetAddress.getLoopbackAddress(), proxy.port())) {
      final String head =
          "POST /v1/responses HTTP/1.1\r\nHost: 127.0.0.1\r\nContent-Length: 2\r\n\r\n{}";
      socket.getOutputStream().write(head.getBytes(UTF_8));
      assertThat(socket.getInputStream().read()).isEqualTo('H');
    }
    assertThat(send(request("/health").GET()).statusCode()).isEqualTo(200);
  }

  @Test
  void an_unreachable_upstream_gives_a_readable_error() throws Exception {
    try (ProxyServer isolated = startProxy("http://127.0.0.1:1")) {
      final HttpResponse<byte[]> response =
          send(
              HttpRequest.newBuilder(
                      URI.create("http://127.0.0.1:" + isolated.port() + "/v1/responses"))
                  .POST(body("{}")));
      assertThat(response.statusCode()).isEqualTo(502);
      assertThat(new String(response.body(), UTF_8)).contains("upstream_unreachable");
    }
  }

  @Test
  void oversized_requests_are_refused() throws Exception {
    final HttpResponse<byte[]> response =
        send(request("/v1/responses").POST(body("x".repeat(1024 * 1024 + 1))));
    assertThat(response.statusCode()).isEqualTo(413);
    assertThat(provider.requests()).isEmpty();
  }

  @Test
  void web_pages_cannot_use_the_proxy() throws Exception {
    final HttpResponse<byte[]> response =
        send(request("/v1/responses").header("Origin", "https://evil.example").POST(body("{}")));
    assertThat(response.statusCode()).isEqualTo(403);
    try (Socket socket = new Socket(InetAddress.getLoopbackAddress(), proxy.port())) {
      final String head = "GET /stats HTTP/1.1\r\nHost: evil.example\r\nConnection: close\r\n\r\n";
      socket.getOutputStream().write(head.getBytes(UTF_8));
      assertThat(new String(socket.getInputStream().readNBytes(12), UTF_8))
          .isEqualTo("HTTP/1.1 403");
    }
    assertThat(provider.requests()).isEmpty();
  }

  @Test
  void statistics_count_requests_by_auth_mode() throws Exception {
    send(request("/v1/chat/completions").header("User-Agent", "github-copilot/1").POST(body("{}")));
    send(request("/v1/chat/completions").POST(body("{}")));
    assertThat(statistic("requests")).isEqualTo("2");
    assertThat(statistic("requests_by_auth_mode"))
        .isEqualTo("{\"payg\":1,\"oauth\":0,\"subscription\":1}");
  }

  private String statistic(final String name) throws Exception {
    final byte[] stats = send(request("/stats").GET()).body();
    return io.github.ghiloufibg.svigrum.core.json.JsonWriter.COMPACT.write(
        JsonReader.readObject(stats).get(name));
  }

  @Test
  void the_token_of_the_proxy_does_not_reach_the_provider() throws Exception {
    final Settings settings =
        Settings.of(Map.of("SVIGRUM_PROXY_TOKEN", "mine", "SVIGRUM_STATELESS", "1"));
    try (ProxyServer guarded =
        ProxyServer.start(
            ProxyConfig.from(settings).withPort(0).withOpenAiUrl(provider.url()), settings)) {
      send(
          HttpRequest.newBuilder(
                  URI.create("http://127.0.0.1:" + guarded.port() + "/v1/chat/completions"))
              .header("Authorization", "Bearer mine")
              .POST(body("{}")));
    }
    assertThat(provider.requests().getFirst().headers()).doesNotContainKey("Authorization");
  }

  @Test
  void a_stream_that_falls_silent_is_given_up() throws Exception {
    final Settings settings =
        Settings.of(Map.of("SVIGRUM_REQUEST_TIMEOUT_SECONDS", "1", "SVIGRUM_STATELESS", "1"));
    try (ServerSocket silent = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
        ProxyServer impatient =
            ProxyServer.start(
                ProxyConfig.from(settings)
                    .withPort(0)
                    .withOpenAiUrl("http://127.0.0.1:" + silent.getLocalPort()),
                settings)) {
      Thread.ofVirtual()
          .start(
              () -> {
                try {
                  silent
                      .accept()
                      .getOutputStream()
                      .write("HTTP/1.1 200 OK\r\nContent-Length: 9\r\n\r\nabc".getBytes(UTF_8));
                } catch (final IOException e) {
                  throw new UncheckedIOException(e);
                }
              });
      assertThatThrownBy(
              () ->
                  send(
                      HttpRequest.newBuilder(
                              URI.create("http://127.0.0.1:" + impatient.port() + "/v1/responses"))
                          .timeout(Duration.ofSeconds(20))
                          .POST(body("{}"))))
          .isInstanceOf(IOException.class)
          .isNotInstanceOf(HttpTimeoutException.class);
    }
  }

  @Test
  void a_busy_port_is_reported() {
    final ProxyConfig taken = ProxyConfig.from(SETTINGS).withPort(proxy.port());
    assertThatThrownBy(() -> ProxyServer.start(taken, SETTINGS))
        .isInstanceOf(SvigrumConfigException.class)
        .hasMessageContaining(String.valueOf(proxy.port()))
        .hasMessageContaining("--port");
  }
}
