package io.github.ghiloufibg.svigrum.proxy;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpServer;
import io.github.ghiloufibg.svigrum.core.Settings;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

class ShutdownTest {
  private static final Settings SETTINGS =
      Settings.of(Map.of("SVIGRUM_STATELESS", "1", "SVIGRUM_DETECT_BACKEND", "regex"));

  @Test
  void a_request_that_is_being_answered_is_finished_when_the_proxy_is_told_to_stop()
      throws Exception {
    final CountDownLatch arrived = new CountDownLatch(1);
    final HttpServer provider =
        HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
    provider.createContext(
        "/",
        exchange -> {
          arrived.countDown();
          try {
            Thread.sleep(700);
          } catch (final InterruptedException e) {
            Thread.currentThread().interrupt();
          }
          final byte[] answer = "{\"done\":true}".getBytes(UTF_8);
          exchange.sendResponseHeaders(200, answer.length);
          exchange.getResponseBody().write(answer);
          exchange.close();
        });
    provider.start();
    final ProxyServer proxy =
        ProxyServer.start(
            ProxyConfig.from(SETTINGS)
                .withPort(0)
                .withOpenAiUrl("http://127.0.0.1:" + provider.getAddress().getPort())
                .withAnthropicUrl("http://127.0.0.1:" + provider.getAddress().getPort()),
            SETTINGS);
    try {
      final CompletableFuture<HttpResponse<String>> answer =
          HttpClient.newHttpClient()
              .sendAsync(
                  HttpRequest.newBuilder(
                          URI.create("http://127.0.0.1:" + proxy.port() + "/v1/chat/completions"))
                      .POST(HttpRequest.BodyPublishers.ofString("{\"model\":\"m\"}"))
                      .build(),
                  HttpResponse.BodyHandlers.ofString());
      assertThat(arrived.await(10, TimeUnit.SECONDS)).isTrue();

      proxy.shutDown(10);

      final HttpResponse<String> response = answer.get(10, TimeUnit.SECONDS);
      assertThat(response.statusCode()).isEqualTo(200);
      assertThat(response.body()).isEqualTo("{\"done\":true}");
    } finally {
      proxy.close();
      provider.stop(0);
    }
  }
}
