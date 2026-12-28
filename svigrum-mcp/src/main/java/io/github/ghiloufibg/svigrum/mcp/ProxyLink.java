package io.github.ghiloufibg.svigrum.mcp;

import io.github.ghiloufibg.svigrum.core.SvigrumWireFormatException;
import io.github.ghiloufibg.svigrum.core.json.Json;
import io.github.ghiloufibg.svigrum.core.json.JsonReader;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Optional;

/** Asks the proxy on this machine, if one runs. */
public final class ProxyLink implements AutoCloseable {
  private static final Duration TIMEOUT = Duration.ofSeconds(2);

  private final HttpClient client =
      HttpClient.newBuilder().proxy(HttpClient.Builder.NO_PROXY).connectTimeout(TIMEOUT).build();
  private final URI url;

  public ProxyLink(final int port) {
    url = URI.create("http://127.0.0.1:" + port);
  }

  @Override
  public void close() {
    client.shutdownNow();
  }

  Optional<String> original(final String hash) {
    return get("/v1/retrieve/" + hash).map(answer -> answer.text("original_content"));
  }

  Optional<Json.Obj> stats() {
    return get("/stats");
  }

  private Optional<Json.Obj> get(final String path) {
    try {
      final HttpResponse<byte[]> response =
          client.send(
              HttpRequest.newBuilder(url.resolve(path)).timeout(TIMEOUT).build(),
              HttpResponse.BodyHandlers.ofByteArray());
      return response.statusCode() == 200
          ? Optional.of(JsonReader.readObject(response.body()))
          : Optional.empty();
    } catch (final IOException | SvigrumWireFormatException e) {
      return Optional.empty();
    } catch (final InterruptedException e) {
      Thread.currentThread().interrupt();
      return Optional.empty();
    }
  }
}
