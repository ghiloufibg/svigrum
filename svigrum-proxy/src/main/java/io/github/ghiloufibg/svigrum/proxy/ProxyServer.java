package io.github.ghiloufibg.svigrum.proxy;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.github.ghiloufibg.svigrum.core.Settings;
import io.github.ghiloufibg.svigrum.core.SvigrumAuthException;
import io.github.ghiloufibg.svigrum.core.SvigrumConfigException;
import io.github.ghiloufibg.svigrum.core.SvigrumUpstreamException;
import io.github.ghiloufibg.svigrum.core.Version;
import io.github.ghiloufibg.svigrum.core.json.Json;
import io.github.ghiloufibg.svigrum.core.json.JsonWriter;
import io.github.ghiloufibg.svigrum.policy.AuthClassifier;
import io.github.ghiloufibg.svigrum.policy.AuthMode;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** The local HTTP server that the agent talks to. */
public final class ProxyServer implements AutoCloseable {
  private static final System.Logger LOG = System.getLogger(ProxyServer.class.getName());
  private static final Pattern PROJECT_PREFIX = Pattern.compile("^/p/[^/]+(?=/|$)");
  private static final int STREAM_BUFFER = 16 * 1024;
  private static final int BACKLOG = 128;
  private static final long NO_BODY = -1;
  private static final long CHUNKED = 0;

  private final ProxyConfig config;
  private final UpstreamClient upstream;
  private final Optional<UpstreamAuth> auth;
  private final HttpServer server;
  private final ExecutorService threads;
  private final ProxyStats stats = new ProxyStats();
  private final Instant started = Instant.now();

  private ProxyServer(
      final ProxyConfig config, final Settings settings, final Optional<UpstreamAuth> auth)
      throws IOException {
    this.auth = auth;
    this.config = config;
    this.server = HttpServer.create(new InetSocketAddress(config.host(), config.port()), BACKLOG);
    this.upstream = new UpstreamClient(settings, config.connectTimeout());
    this.threads = Executors.newVirtualThreadPerTaskExecutor();
    server.setExecutor(threads);
    server.createContext("/", this::handle);
  }

  public static ProxyServer start(final ProxyConfig config, final Settings settings) {
    return start(config, settings, Optional.empty());
  }

  public static ProxyServer start(
      final ProxyConfig config, final Settings settings, final Optional<UpstreamAuth> auth) {
    // Without this, small streamed chunks wait up to 40 ms for the previous one's ACK.
    System.setProperty("sun.net.httpserver.nodelay", "true");
    try {
      final ProxyServer proxy = new ProxyServer(config, settings, auth);
      if (!proxy.server.getAddress().getAddress().isLoopbackAddress()) {
        LOG.log(
            System.Logger.Level.WARNING,
            "Listening on {0}: other machines can reach this proxy, and it has no login",
            config.host());
      }
      proxy.server.start();
      return proxy;
    } catch (final IOException e) {
      throw new SvigrumConfigException(
          "Cannot listen on " + config.host() + ":" + config.port() + ": " + e.getMessage(), e);
    }
  }

  public int port() {
    return server.getAddress().getPort();
  }

  /** How many requests were forwarded so far. */
  public long requests() {
    return stats.requests();
  }

  @Override
  public void close() {
    server.stop(0);
    upstream.close();
    threads.shutdownNow();
  }

  /**
   * Leaves the exchange open when it fails with an {@link IOException}: the server then drops the
   * connection, whereas closing the exchange would present a truncated answer as complete.
   */
  private void handle(final HttpExchange exchange) throws IOException {
    dispatch(exchange);
    exchange.close();
  }

  private void dispatch(final HttpExchange exchange) throws IOException {
    try {
      if (!BrowserGuard.allows(server.getAddress().getAddress(), exchange.getRequestHeaders())) {
        sendError(exchange, 403, "forbidden_origin", "Requests from web pages are refused");
        return;
      }
      final Matcher project = PROJECT_PREFIX.matcher(exchange.getRequestURI().getRawPath());
      final String path = project.replaceFirst("");
      switch (path) {
        case "/health", "/livez", "/readyz" -> sendJson(exchange, 200, health());
        case "/stats" -> sendJson(exchange, 200, stats.toJson());
        default -> forward(exchange, path.isEmpty() ? "/" : path);
      }
    } catch (final SvigrumUpstreamException e) {
      stats.upstreamFailure();
      LOG.log(System.Logger.Level.WARNING, e.getMessage());
      sendError(exchange, 502, "upstream_unreachable", e.getMessage());
    } catch (final SvigrumAuthException e) {
      LOG.log(System.Logger.Level.WARNING, e.getMessage());
      sendError(exchange, 401, "login_required", e.getMessage());
    } catch (final RuntimeException e) {
      LOG.log(System.Logger.Level.ERROR, "Unexpected failure", e);
      sendError(exchange, 500, "internal_error", "Svigrum failed to handle this request");
    }
  }

  private Json.Obj health() {
    return Json.object(
        "service", Json.of("svigrum-proxy"),
        "status", Json.of("healthy"),
        "ready", Json.of(true),
        "version", Json.of(Version.CURRENT),
        "pid", Json.of(ProcessHandle.current().pid()),
        "standalone", Json.of(config.standalone()),
        "uptime_seconds", Json.of(Duration.between(started, Instant.now()).toSeconds()));
  }

  private void forward(final HttpExchange exchange, final String path) throws IOException {
    final byte[] body = exchange.getRequestBody().readNBytes(config.maxBodyBytes());
    if (exchange.getRequestBody().read() >= 0) {
      sendError(exchange, 413, "request_too_large", "Request body too large");
      return;
    }
    final AuthMode mode = AuthClassifier.classify(exchange.getRequestHeaders()::getFirst);
    stats.request(mode, body.length, body.length);
    LOG.log(
        System.Logger.Level.DEBUG,
        "{0} {1} mode={2} bytes={3}",
        exchange.getRequestMethod(),
        path,
        mode,
        String.valueOf(body.length));
    relay(exchange, upstream.send(upstreamRequest(exchange, path, body)));
  }

  private HttpRequest upstreamRequest(
      final HttpExchange exchange, final String path, final byte[] body) {
    final boolean anthropic =
        path.startsWith("/v1/messages")
            || exchange.getRequestHeaders().containsKey("Anthropic-version");
    final URI base = anthropic ? config.anthropicUrl() : config.openAiUrl();
    final Optional<UpstreamAuth> gitHub = auth.filter(candidate -> candidate.covers(base));
    final URI target =
        UpstreamRoute.resolve(
            config, path, exchange.getRequestURI().getRawQuery(), anthropic, gitHub.isPresent());
    final HttpRequest.BodyPublisher publisher =
        body.length == 0
            ? HttpRequest.BodyPublishers.noBody()
            : HttpRequest.BodyPublishers.ofByteArray(body);
    final HttpRequest.Builder request =
        HttpRequest.newBuilder(target)
            .method(exchange.getRequestMethod(), publisher)
            .timeout(config.responseTimeout())
            .version(
                "https".equals(target.getScheme())
                    ? HttpClient.Version.HTTP_2
                    : HttpClient.Version.HTTP_1_1);
    final Map<String, List<String>> headers =
        ForwardedHeaders.toUpstream(exchange.getRequestHeaders());
    gitHub.ifPresent(credentials -> credentials.apply(target, headers));
    headers.forEach((name, values) -> values.forEach(value -> request.header(name, value)));
    return request.build();
  }

  private void relay(final HttpExchange exchange, final HttpResponse<InputStream> response)
      throws IOException {
    ForwardedHeaders.toAgent(response.headers(), exchange.getResponseHeaders());
    final long length = response.headers().firstValueAsLong("content-length").orElse(NO_BODY);
    final boolean empty =
        length == 0
            || exchange.getRequestMethod().equals("HEAD")
            || response.statusCode() == 204
            || response.statusCode() == 304;
    try (InputStream source = response.body()) {
      exchange.sendResponseHeaders(
          response.statusCode(), empty ? NO_BODY : length > 0 ? length : CHUNKED);
      if (!empty) {
        copy(exchange, source);
      }
    }
  }

  private void copy(final HttpExchange exchange, final InputStream source) throws IOException {
    final OutputStream target = exchange.getResponseBody();
    final byte[] buffer = new byte[STREAM_BUFFER];
    while (true) {
      final int count;
      try {
        count = source.read(buffer);
      } catch (final IOException e) {
        stats.interruptedStream();
        LOG.log(System.Logger.Level.WARNING, "The upstream broke off its answer: " + e);
        throw e;
      }
      if (count < 0) {
        return;
      }
      target.write(buffer, 0, count);
      target.flush();
    }
  }

  private static void sendError(
      final HttpExchange exchange, final int status, final String code, final String message)
      throws IOException {
    if (exchange.getResponseCode() >= 0) {
      return;
    }
    sendJson(
        exchange,
        status,
        Json.object(
            "error",
            Json.object(
                "message", Json.of(message),
                "type", Json.of("proxy_error"),
                "code", Json.of(code))));
  }

  private static void sendJson(final HttpExchange exchange, final int status, final Json body)
      throws IOException {
    final byte[] bytes = JsonWriter.COMPACT.writeBytes(body);
    exchange.getResponseHeaders().set("Content-Type", "application/json");
    exchange.sendResponseHeaders(status, bytes.length);
    exchange.getResponseBody().write(bytes);
  }
}
