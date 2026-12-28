package io.github.ghiloufibg.svigrum.testkit;

import static java.nio.charset.StandardCharsets.UTF_8;

import io.github.ghiloufibg.svigrum.core.json.Json;
import io.github.ghiloufibg.svigrum.core.json.JsonWriter;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

/**
 * Plays GitHub: the device login, the token exchange, the account, and the hosted models, which
 * refuse any token but the latest one issued.
 */
public final class FakeGitHub implements AutoCloseable {
  public static final String GITHUB_TOKEN = "gho_fake-login-token";
  private static final String API_TOKEN_PREFIX = "tid=fake-api-token-";

  private final FakeProvider server = FakeProvider.start();
  private final AtomicInteger issued = new AtomicInteger();
  private final Queue<String> loginErrors = new ArrayDeque<>();
  private Json.Obj endpoints = Json.object();
  private Json.Arr models = Json.array();
  private Duration tokenLifetime = Duration.ofMinutes(30);
  private int exchangeStatus = 200;
  private Function<RecordedRequest, Reply> modelRule = request -> Reply.text("ok");

  private FakeGitHub() {
    server.rule(this::answer);
  }

  public static FakeGitHub start() {
    return new FakeGitHub();
  }

  /** The variables that point Svigrúm at this server instead of GitHub. */
  public Map<String, String> environment() {
    return Map.of(
        "SVIGRUM_GITHUB_LOGIN_URL",
        server.url(),
        "GITHUB_COPILOT_TOKEN_EXCHANGE_URL",
        server.url() + "/copilot_internal/v2/token",
        "GITHUB_COPILOT_USER_INFO_URL",
        server.url() + "/copilot_internal/user",
        "GITHUB_COPILOT_API_URL",
        server.url());
  }

  public FakeProvider server() {
    return server;
  }

  public List<RecordedRequest> requests(final String path) {
    return server.requests().stream().filter(request -> request.path().equals(path)).toList();
  }

  /** Errors to answer before the login succeeds, such as {@code authorization_pending}. */
  public FakeGitHub loginErrors(final String... errors) {
    loginErrors.addAll(List.of(errors));
    return this;
  }

  public FakeGitHub tokenLifetime(final Duration lifetime) {
    this.tokenLifetime = lifetime;
    return this;
  }

  public FakeGitHub exchangeStatus(final int status) {
    this.exchangeStatus = status;
    return this;
  }

  public FakeGitHub advertise(final String apiUrl) {
    this.endpoints = Json.object("api", Json.of(apiUrl));
    return this;
  }

  /** Decides the answers of the hosted models. */
  public FakeGitHub modelRule(final Function<RecordedRequest, Reply> rule) {
    this.modelRule = rule;
    return this;
  }

  public FakeGitHub models(final Json.Arr list) {
    this.models = list;
    return this;
  }

  private Reply answer(final RecordedRequest request) {
    final String authorization = request.headers().getFirst("Authorization");
    return switch (request.path()) {
      case "/login/device/code" ->
          json(
              200,
              Json.object(
                  "device_code", Json.of("fake-device-code"),
                  "user_code", Json.of("ABCD-1234"),
                  "verification_uri", Json.of("https://github.com/login/device"),
                  "interval", Json.of(1),
                  "expires_in", Json.of(60)));
      case "/login/oauth/access_token" -> login();
      case "/copilot_internal/v2/token" -> exchange(authorization);
      case "/copilot_internal/user" ->
          ("Bearer " + GITHUB_TOKEN).equals(authorization)
              ? json(200, Json.object("endpoints", endpoints))
              : json(401, Json.object());
      case "/models" -> json(200, Json.object("data", models));
      default ->
          ("Bearer " + API_TOKEN_PREFIX + issued.get()).equals(authorization)
              ? modelRule.apply(request)
              : json(401, Json.object("error", Json.of("bad token")));
    };
  }

  private Reply login() {
    final String error = loginErrors.poll();
    return json(
        200,
        error == null
            ? Json.object("access_token", Json.of(GITHUB_TOKEN))
            : Json.object("error", Json.of(error)));
  }

  private Reply exchange(final String authorization) {
    if (exchangeStatus != 200 || !("Bearer " + GITHUB_TOKEN).equals(authorization)) {
      return json(exchangeStatus == 200 ? 401 : exchangeStatus, Json.object());
    }
    final long expiry = Instant.now().plus(tokenLifetime).getEpochSecond();
    return json(
        200,
        Json.object(
            "token", Json.of(API_TOKEN_PREFIX + issued.incrementAndGet()),
            "expires_at", Json.of(expiry),
            "endpoints", endpoints));
  }

  private static Reply json(final int status, final Json body) {
    return new Reply.Raw(
        status,
        Map.of("Content-Type", "application/json"),
        JsonWriter.COMPACT.write(body).getBytes(UTF_8));
  }

  @Override
  public void close() {
    server.close();
  }
}
