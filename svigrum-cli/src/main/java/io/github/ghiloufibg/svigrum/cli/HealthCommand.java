package io.github.ghiloufibg.svigrum.cli;

import io.github.ghiloufibg.svigrum.core.SvigrumException;
import io.github.ghiloufibg.svigrum.core.json.JsonReader;
import io.github.ghiloufibg.svigrum.proxy.ProxyConfig;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.concurrent.Callable;
import picocli.CommandLine.Command;
import picocli.CommandLine.ParentCommand;

/** For the health check of a container, which has no shell and no curl to ask with. */
@Command(
    name = "health",
    description = "Exits with 0 if the proxy on this machine answers that it is healthy.",
    mixinStandardHelpOptions = true)
final class HealthCommand implements Callable<Integer> {
  private static final Duration TIMEOUT = Duration.ofSeconds(3);

  @ParentCommand private Main parent;

  @Override
  public Integer call() {
    final int port = ProxyConfig.from(parent.settings()).port();
    final HttpRequest request =
        HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/health"))
            .timeout(TIMEOUT)
            .build();
    try (HttpClient client =
        HttpClient.newBuilder()
            .connectTimeout(TIMEOUT)
            .proxy(HttpClient.Builder.NO_PROXY)
            .build()) {
      final HttpResponse<byte[]> response =
          client.send(request, HttpResponse.BodyHandlers.ofByteArray());
      final boolean isHealthy =
          response.statusCode() == 200
              && "healthy".equals(JsonReader.readObject(response.body()).text("status"));
      System.out.println(isHealthy ? "healthy" : "not healthy");
      return isHealthy ? 0 : 1;
    } catch (final IOException | SvigrumException e) {
      System.out.println(
          "not reachable: "
              + (e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage()));
      return 1;
    } catch (final InterruptedException e) {
      Thread.currentThread().interrupt();
      return 1;
    }
  }
}
