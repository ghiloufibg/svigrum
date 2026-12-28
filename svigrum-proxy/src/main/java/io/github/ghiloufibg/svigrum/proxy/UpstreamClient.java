package io.github.ghiloufibg.svigrum.proxy;

import io.github.ghiloufibg.svigrum.core.Settings;
import io.github.ghiloufibg.svigrum.core.SvigrumUpstreamException;
import java.io.IOException;
import java.io.InputStream;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.time.Duration;

/** Sends requests through the corporate network settings and streams the answers. */
public final class UpstreamClient implements AutoCloseable {
  private final HttpClient client;

  public UpstreamClient(final Settings settings, final Duration connectTimeout) {
    client = client(settings, connectTimeout, HttpClient.Redirect.NEVER);
  }

  /** A client that uses the corporate network settings. */
  public static HttpClient client(
      final Settings settings, final Duration connectTimeout, final HttpClient.Redirect redirects) {
    // The JDK refuses proxy passwords over CONNECT unless these lists are cleared.
    System.setProperty("jdk.http.auth.tunneling.disabledSchemes", "");
    System.setProperty("jdk.http.auth.proxying.disabledSchemes", "");
    final NetworkProxy network = NetworkProxy.from(settings);
    final HttpClient.Builder builder =
        HttpClient.newBuilder()
            .proxy(network)
            .sslContext(TlsTrust.context(settings))
            .connectTimeout(connectTimeout)
            .followRedirects(redirects);
    network.authenticator().ifPresent(builder::authenticator);
    return builder.build();
  }

  public HttpResponse<InputStream> send(final HttpRequest request) {
    try {
      return client.send(request, HttpResponse.BodyHandlers.ofInputStream());
    } catch (final HttpTimeoutException e) {
      throw new SvigrumUpstreamException(
          "The upstream " + request.uri().getHost() + " did not answer in time", e);
    } catch (final IOException e) {
      throw new SvigrumUpstreamException(
          "Cannot reach the upstream " + request.uri().getHost() + ": " + e, e);
    } catch (final InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new SvigrumUpstreamException("Interrupted while calling the upstream", e);
    }
  }

  @Override
  public void close() {
    client.shutdownNow();
  }
}
