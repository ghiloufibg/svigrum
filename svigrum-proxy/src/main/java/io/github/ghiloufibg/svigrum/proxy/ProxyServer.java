package io.github.ghiloufibg.svigrum.proxy;

import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.github.ghiloufibg.svigrum.ccr.OriginalStore;
import io.github.ghiloufibg.svigrum.ccr.ToolLoop;
import io.github.ghiloufibg.svigrum.core.ApiFormat;
import io.github.ghiloufibg.svigrum.core.Settings;
import io.github.ghiloufibg.svigrum.core.SvigrumAuthException;
import io.github.ghiloufibg.svigrum.core.SvigrumConfigException;
import io.github.ghiloufibg.svigrum.core.SvigrumUpstreamException;
import io.github.ghiloufibg.svigrum.core.SvigrumWireFormatException;
import io.github.ghiloufibg.svigrum.core.Version;
import io.github.ghiloufibg.svigrum.core.json.Json;
import io.github.ghiloufibg.svigrum.core.json.JsonReader;
import io.github.ghiloufibg.svigrum.core.json.JsonWriter;
import io.github.ghiloufibg.svigrum.kompress.LocalModels;
import io.github.ghiloufibg.svigrum.memory.Memories;
import io.github.ghiloufibg.svigrum.metrics.RequestLog;
import io.github.ghiloufibg.svigrum.policy.AuthClassifier;
import io.github.ghiloufibg.svigrum.policy.AuthMode;
import io.github.ghiloufibg.svigrum.transforms.Models;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.BiFunction;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.zip.GZIPInputStream;

/** The local HTTP server that the agent talks to. */
public final class ProxyServer implements AutoCloseable {
  private static final System.Logger LOG = System.getLogger(ProxyServer.class.getName());
  private static final Pattern PROJECT_PREFIX = Pattern.compile("^/p/([^/]+)(?=/|$)");
  private static final int STREAM_BUFFER = 16 * 1024;
  private static final int BACKLOG = 128;
  private static final int MAX_SETTINGS_REQUEST = 16 * 1024;
  private static final int MAX_KEY_REQUEST = 1024;
  private static final List<String> BYPASS = List.of("X-Svigrum-Bypass", "X-Headroom-Bypass");
  private static final Set<String> READABLE = Set.of("identity", "gzip");
  private static final long NO_BODY = -1;
  private static final int MAX_FRAMES = 12;
  private static final Duration DOWNLOAD_TIMEOUT = Duration.ofSeconds(10);
  private static final long CHUNKED = 0;

  private final ProxyConfig config;
  private final UpstreamClient upstream;
  private final Optional<UpstreamAuth> auth;
  private final HttpServer server;
  private final ExecutorService threads;
  private final ProxyStats stats = new ProxyStats();
  private final Compression compression;
  private final SteeringSettings steering;
  private final AccessGate gate;
  private final Retries retries;
  private final Optional<RateLimit> limit;
  private final Optional<RequestLog> requestLog;
  private final Optional<Budget> budget;
  private final Dashboard dashboard;
  private final Instant started = Instant.now();

  private ProxyServer(
      final ProxyConfig config, final Settings settings, final Optional<UpstreamAuth> auth)
      throws IOException {
    this.auth = auth;
    this.config = config;
    this.gate = new AccessGate(settings);
    this.retries = Retries.from(settings);
    this.limit = RateLimit.from(settings);
    final InetSocketAddress address = new InetSocketAddress(config.host(), config.port());
    if (address.isUnresolved()) {
      throw new SvigrumConfigException("Unknown host: " + config.host());
    }
    gate.checkListening(address.getAddress());
    this.steering = new SteeringSettings(settings);
    this.compression =
        new Compression(
            config.compression(),
            models(settings),
            new Steerer(steering),
            memories(config, settings),
            stats);
    this.requestLog =
        settings.isOn("STATELESS")
            ? Optional.empty()
            : Optional.of(new RequestLog(settings.home()));
    this.budget = Budget.from(settings, requestLog);
    this.dashboard = new Dashboard(requestLog);
    this.server = HttpServer.create(address, BACKLOG);
    this.upstream = new UpstreamClient(settings, config.connectTimeout());
    this.threads = Executors.newVirtualThreadPerTaskExecutor();
    server.setExecutor(threads);
    server.createContext("/", this::handle);
  }

  private static Optional<Memories> memories(final ProxyConfig config, final Settings settings) {
    if (!config.withMemory()) {
      return Optional.empty();
    }
    if (settings.isOn("STATELESS")) {
      throw new SvigrumConfigException("Memory keeps files, so drop STATELESS or the memory");
    }
    if (!config.compression().isEnabled()) {
      throw new SvigrumConfigException("Memory needs compression, which is turned off");
    }
    return Optional.of(
        new Memories(
            settings.home(),
            settings.get("MEMORY_PROJECT_ROOT").map(Path::of),
            LocalModels.embedder(
                settings,
                () ->
                    UpstreamClient.client(
                        settings, DOWNLOAD_TIMEOUT, HttpClient.Redirect.NORMAL))));
  }

  /** The models that these settings allow. */
  public static Models models(final Settings settings) {
    return LocalModels.open(
        settings,
        () -> UpstreamClient.client(settings, DOWNLOAD_TIMEOUT, HttpClient.Redirect.NORMAL));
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
      if (proxy.gate.isOpenOn(proxy.server.getAddress().getAddress())) {
        LOG.log(
            System.Logger.Level.WARNING,
            "Listening on {0} without a token: whoever reaches this port can use the proxy",
            config.host());
      }
      proxy.server.start();
      return proxy;
    } catch (final IOException e) {
      final String hint =
          e instanceof java.net.BindException
              ? ". Another program may be using the port: choose another with --port, or stop the"
                  + " other Svigrúm with `svigrum unwrap copilot`"
              : "";
      throw new SvigrumConfigException(
          "Cannot listen on " + config.host() + ":" + config.port() + ": " + e.getMessage() + hint,
          e);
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
    shutDown(0);
  }

  /**
   * Stops listening at once, then gives the requests that are being answered up to this long to
   * end, which a container needs when it is told to stop.
   */
  public void shutDown(final int graceSeconds) {
    server.stop(graceSeconds);
    upstream.close();
    compression.close();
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
      if (!gate.allows(
          caller(exchange), exchange.getRequestMethod(), path, exchange.getRequestHeaders())) {
        LOG.log(System.Logger.Level.WARNING, "Refused a request without a valid proxy token");
        sendError(exchange, 401, "proxy_token_required", "This proxy needs its token");
        return;
      }
      switch (path) {
        case "/health", "/livez", "/readyz" -> sendJson(exchange, 200, health());
        case "/stats" -> sendJson(exchange, 200, stats.toJson());
        case "/admin/runtime-env" -> changeSettings(exchange);
        default -> {
          if (path.equals("/v1/retrieve") || path.startsWith("/v1/retrieve/")) {
            retrieve(exchange, path);
          } else if (Dashboard.covers(path)) {
            showDashboard(exchange, path);
          } else {
            forward(exchange, path.isEmpty() ? "/" : path, projectName(project));
          }
        }
      }
    } catch (final SvigrumUpstreamException e) {
      stats.upstreamFailure();
      LOG.log(System.Logger.Level.WARNING, e.getMessage());
      sendError(exchange, 502, "upstream_unreachable", e.getMessage());
    } catch (final SvigrumAuthException e) {
      LOG.log(System.Logger.Level.WARNING, e.getMessage());
      sendError(exchange, 401, "login_required", e.getMessage());
    } catch (final RuntimeException e) {
      LOG.log(System.Logger.Level.ERROR, "Unexpected failure: " + describe(e));
      sendError(exchange, 500, "internal_error", "Svigrum failed to handle this request");
    }
  }

  /** The folder that the agent works in, which it was started with an address for. */
  private static String projectName(final Matcher prefix) {
    return prefix.reset().find()
        ? URLDecoder.decode(prefix.group(1).replace("+", "%2B"), StandardCharsets.UTF_8)
            .replaceAll("\\p{Cntrl}", "")
        : "";
  }

  private void showDashboard(final HttpExchange exchange, final String path) throws IOException {
    if (!AccessGate.isLocal(caller(exchange), exchange.getRequestHeaders())) {
      sendError(exchange, 403, "local_only", "The dashboard is only shown on this machine");
    } else if (!exchange.getRequestMethod().equals("GET")) {
      sendError(exchange, 405, "method_not_allowed", "Use GET");
    } else if (!dashboard.answer(exchange, path)) {
      sendError(exchange, 404, "not_found", "No such page");
    }
  }

  private static InetAddress caller(final HttpExchange exchange) {
    return exchange.getRemoteAddress().getAddress();
  }

  /** Without the message, which may quote a request. */
  private static String describe(final RuntimeException e) {
    return e.getClass().getName()
        + Arrays.stream(e.getStackTrace())
            .limit(MAX_FRAMES)
            .map(frame -> "\n    at " + frame)
            .collect(Collectors.joining());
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

  private void changeSettings(final HttpExchange exchange) throws IOException {
    if (!AccessGate.isLocal(caller(exchange), exchange.getRequestHeaders())) {
      sendError(exchange, 403, "local_only", "Settings can only be changed from this machine");
      return;
    }
    if (!exchange.getRequestMethod().equals("POST")) {
      sendError(exchange, 405, "method_not_allowed", "Use POST");
      return;
    }
    try {
      final Json.Obj values =
          JsonReader.readObject(exchange.getRequestBody().readNBytes(MAX_SETTINGS_REQUEST));
      sendJson(
          exchange,
          200,
          Json.object("applied", steering.change(values), "runtime_env", steering.toJson()));
    } catch (final SvigrumWireFormatException e) {
      sendError(exchange, 400, "invalid_request", "Expected a JSON object of names and values");
    }
  }

  /** Gives originals to people and local tools; the model gets them through its tool. */
  private void retrieve(final HttpExchange exchange, final String path) throws IOException {
    if (!AccessGate.isLocal(caller(exchange), exchange.getRequestHeaders())) {
      sendError(exchange, 403, "local_only", "Originals are only given to this machine");
      return;
    }
    final String key;
    if (path.equals("/v1/retrieve")) {
      key = keyIn(exchange.getRequestBody().readNBytes(MAX_KEY_REQUEST));
    } else {
      key = path.substring("/v1/retrieve/".length());
    }
    if (key.equals("stats")) {
      final OriginalStore.Stats current = compression.store().stats();
      sendJson(
          exchange,
          200,
          Json.object(
              "entry_count", Json.of(current.entries()),
              "characters", Json.of(current.length()),
              "retrievals", Json.of(current.lookups()),
              "misses", Json.of(current.misses())));
      return;
    }
    switch (compression.store().find(key)) {
      case OriginalStore.Lookup.Found(final String text) ->
          sendJson(
              exchange, 200, Json.object("hash", Json.of(key), "original_content", Json.of(text)));
      case OriginalStore.Lookup.Missing(final String reason) ->
          sendError(exchange, 404, "not_found", reason);
    }
  }

  private static String keyIn(final byte[] body) {
    try {
      final String key = JsonReader.readObject(body).text("hash");
      return key == null ? "" : key;
    } catch (final SvigrumWireFormatException e) {
      return "";
    }
  }

  private void forward(final HttpExchange exchange, final String path, final String project)
      throws IOException {
    final byte[] body = exchange.getRequestBody().readNBytes(config.maxBodyBytes());
    if (exchange.getRequestBody().read() >= 0) {
      sendError(exchange, 413, "request_too_large", "Request body too large");
      return;
    }
    final Optional<ApiFormat> model =
        exchange.getRequestMethod().equals("POST") ? ApiFormat.ofPath(path) : Optional.empty();
    if (model.isPresent() && (isLimited(exchange, RateLimit::request) || isOverBudget(exchange))) {
      return;
    }
    final AuthMode mode = AuthClassifier.classify(exchange.getRequestHeaders()::getFirst);
    final Optional<Compression.Prepared> prepared =
        isCompressible(exchange)
            ? model.flatMap(format -> compression.prepare(format, body, mode, project))
            : Optional.empty();
    final byte[] outgoing = prepared.map(Compression.Prepared::body).orElse(body);
    stats.request(mode, body.length, outgoing.length);
    LOG.log(
        System.Logger.Level.DEBUG,
        "{0} {1} mode={2} bytes={3} forwarded={4}",
        exchange.getRequestMethod(),
        path,
        mode,
        String.valueOf(body.length),
        String.valueOf(outgoing.length));
    if (prepared.isEmpty()) {
      forwardUnchanged(exchange, path, body, model, project);
      return;
    }
    final Compression.Prepared request = prepared.get();
    final long tokens = request.figures().tokens();
    if (isLimited(exchange, (rates, caller) -> rates.tokens(caller, tokens))) {
      return;
    }
    final HttpRequest compressed = upstreamRequest(exchange, path, outgoing, Purpose.READ_ANSWER);
    final HttpResponse<InputStream> response =
        retries.send(() -> isStreamed(body), () -> upstream.send(compressed));
    if (response.statusCode() != 200) {
      relay(exchange, response);
      return;
    }
    final Recorder recorder =
        new Recorder(exchange.getResponseBody(), request.format(), request.figures(), requestLog);
    exchange.setStreams(null, recorder);
    if (!request.tools().isEmpty()) {
      relay(exchange, request, response, next -> send(exchange, path, next));
    } else {
      relay(exchange, response);
    }
    recorder.complete();
  }

  private void forwardUnchanged(
      final HttpExchange exchange,
      final String path,
      final byte[] body,
      final Optional<ApiFormat> model,
      final String project)
      throws IOException {
    if (model.isEmpty()) {
      relay(exchange, upstream.send(upstreamRequest(exchange, path, body, Purpose.RELAY)));
      return;
    }
    // Only a budget has to know what these cost.
    final Optional<Recorder> recorder =
        budget
            .flatMap(limited -> Compression.unchanged(body, project))
            .map(
                figures ->
                    new Recorder(exchange.getResponseBody(), model.get(), figures, requestLog));
    final HttpRequest unchanged =
        upstreamRequest(
            exchange, path, body, recorder.isPresent() ? Purpose.READ_ANSWER : Purpose.RELAY);
    final HttpResponse<InputStream> response =
        retries.send(() -> isStreamed(body), () -> upstream.send(unchanged));
    if (recorder.isEmpty() || response.statusCode() != 200) {
      relay(exchange, response);
      return;
    }
    exchange.setStreams(null, recorder.get());
    relay(exchange, response);
    recorder.get().complete();
  }

  private boolean isOverBudget(final HttpExchange exchange) throws IOException {
    final Optional<String> reason = budget.flatMap(Budget::refusal);
    if (reason.isEmpty()) {
      return false;
    }
    LOG.log(System.Logger.Level.WARNING, reason.get());
    sendError(exchange, 429, "budget_exceeded", reason.get());
    return true;
  }

  /** Refuses a request that exceeds a limit. */
  private boolean isLimited(
      final HttpExchange exchange,
      final BiFunction<RateLimit, String, Optional<Duration>> waitingTime)
      throws IOException {
    if (limit.isEmpty()) {
      return false;
    }
    final Headers headers = exchange.getRequestHeaders();
    final InetAddress address = caller(exchange);
    final Optional<Duration> wait =
        waitingTime.apply(
            limit.get(), limit.get().caller(address, headers, gate.isTrusted(address, headers)));
    if (wait.isEmpty()) {
      return false;
    }
    final long seconds = wait.get().toSeconds() + 1;
    LOG.log(System.Logger.Level.WARNING, "Refused a request that exceeds the limit per minute");
    exchange.getResponseHeaders().set("Retry-After", String.valueOf(seconds));
    sendError(
        exchange,
        429,
        "rate_limited",
        "Too much for this minute: try again in "
            + seconds
            + " s, or change SVIGRUM_RPM or SVIGRUM_TPM");
    return true;
  }

  private static boolean isStreamed(final byte[] body) {
    try {
      return Json.of(true).equals(JsonReader.readObject(body).get("stream"));
    } catch (final SvigrumWireFormatException e) {
      return false;
    }
  }

  private static boolean isCompressible(final HttpExchange exchange) {
    final Headers headers = exchange.getRequestHeaders();
    return exchange.getRequestMethod().equals("POST")
        && headers.getFirst("Content-Encoding") == null
        && BYPASS.stream().noneMatch(name -> "true".equalsIgnoreCase(headers.getFirst(name)));
  }

  /** Continues an answer in which the model called a tool of the proxy. */
  private ToolLoop.Answer send(
      final HttpExchange exchange, final String path, final Json.Obj request) throws IOException {
    final HttpRequest continued =
        upstreamRequest(exchange, path, JsonWriter.COMPACT.writeBytes(request), Purpose.CONTINUE);
    final HttpResponse<InputStream> response =
        retries.send(() -> false, () -> upstream.send(continued));
    return new ToolLoop.Answer(response.statusCode(), decoded(response));
  }

  private enum Purpose {
    RELAY,
    /** The proxy has to understand the answer. */
    READ_ANSWER,
    /** In addition, the request does not come from the user. */
    CONTINUE
  }

  private HttpRequest upstreamRequest(
      final HttpExchange exchange, final String path, final byte[] body, final Purpose purpose) {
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
    headers.computeIfPresent(
        "Authorization",
        (name, values) -> values.stream().anyMatch(gate::isOwnCredential) ? null : values);
    if (purpose != Purpose.RELAY) {
      headers.computeIfPresent("Accept-Encoding", (name, values) -> List.of("identity"));
    }
    gitHub.ifPresent(credentials -> credentials.apply(target, headers));
    if (purpose == Purpose.CONTINUE) {
      // GitHub counts requests that users start against their plan.
      headers.computeIfPresent("X-Initiator", (name, values) -> List.of("agent"));
    }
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
    try (InputStream source = watched(response.body())) {
      exchange.sendResponseHeaders(
          response.statusCode(), empty ? NO_BODY : length > 0 ? length : CHUNKED);
      if (!empty) {
        copy(exchange, source);
      }
    }
  }

  private void relay(
      final HttpExchange exchange,
      final Compression.Prepared request,
      final HttpResponse<InputStream> response,
      final ToolLoop.Upstream next)
      throws IOException {
    final String type = response.headers().firstValue("content-type").orElse("");
    final String encoding = response.headers().firstValue("content-encoding").orElse("identity");
    if (!READABLE.contains(encoding)) {
      relay(exchange, response);
      return;
    }
    ForwardedHeaders.toAgent(response.headers(), exchange.getResponseHeaders());
    exchange.getResponseHeaders().remove("Content-Encoding");
    if (type.startsWith("text/event-stream")) {
      exchange.sendResponseHeaders(200, CHUNKED);
      final OutputStream agent = exchange.getResponseBody();
      try (InputStream source = decoded(response)) {
        compression.toolLoop().stream(
            request.format(), request.request(), request.tools(), source, agent, next);
      } catch (final RuntimeException e) {
        // The answer has begun, so only a broken connection tells the agent that it is incomplete.
        stats.upstreamFailure();
        throw new IOException(e);
      }
      return;
    }
    final byte[] body;
    try (InputStream source = decoded(response)) {
      body = source.readAllBytes();
    }
    final ToolLoop.Complete answer =
        compression
            .toolLoop()
            .complete(request.format(), request.request(), request.tools(), body, next);
    exchange.sendResponseHeaders(
        answer.status(), answer.body().length == 0 ? NO_BODY : answer.body().length);
    exchange.getResponseBody().write(answer.body());
  }

  private InputStream decoded(final HttpResponse<InputStream> response) throws IOException {
    final InputStream source = watched(response.body());
    if (response.headers().firstValue("content-encoding").filter("gzip"::equals).isEmpty()) {
      return source;
    }
    try {
      return new GZIPInputStream(source);
    } catch (final IOException e) {
      source.close();
      throw e;
    }
  }

  /** Counts answers that break off. */
  private InputStream watched(final InputStream source) {
    return new FilterInputStream(new StallGuard(source, config.responseTimeout())) {
      @Override
      public int read(final byte[] target, final int offset, final int length) throws IOException {
        try {
          return super.read(target, offset, length);
        } catch (final IOException e) {
          stats.interruptedStream();
          LOG.log(System.Logger.Level.WARNING, "The upstream broke off its answer: " + e);
          throw e;
        }
      }
    };
  }

  private static void copy(final HttpExchange exchange, final InputStream source)
      throws IOException {
    final OutputStream target = exchange.getResponseBody();
    final byte[] buffer = new byte[STREAM_BUFFER];
    for (int count = source.read(buffer); count >= 0; count = source.read(buffer)) {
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
