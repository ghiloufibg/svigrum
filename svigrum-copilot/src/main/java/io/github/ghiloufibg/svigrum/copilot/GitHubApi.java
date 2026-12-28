// Ported from Headroom 0.46.0: headroom/copilot_auth.py
// Copyright 2025 Headroom Contributors. Licensed under the Apache License, Version 2.0.
package io.github.ghiloufibg.svigrum.copilot;

import io.github.ghiloufibg.svigrum.core.Settings;
import io.github.ghiloufibg.svigrum.core.SvigrumAuthException;
import io.github.ghiloufibg.svigrum.core.SvigrumException;
import io.github.ghiloufibg.svigrum.core.json.Json;
import io.github.ghiloufibg.svigrum.core.json.JsonReader;
import io.github.ghiloufibg.svigrum.proxy.UpstreamClient;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

/** The few GitHub calls that a subscription login needs. Redirects are never followed. */
final class GitHubApi implements AutoCloseable {
  private static final System.Logger LOG = System.getLogger(GitHubApi.class.getName());
  private static final String CLIENT_ID = "Iv1.b507a08c87ecfe98";
  private static final Duration TIMEOUT = Duration.ofSeconds(10);
  private static final int MAX_ANSWER = 8 * 1024 * 1024;
  private static final Duration DEFAULT_LIFETIME = Duration.ofMinutes(30);
  private static final int SLOW_DOWN_SECONDS = 5;

  /** What the user needs to approve a login in a browser. */
  record DeviceCode(
      String code, String userCode, String verificationUrl, int intervalSeconds, int lifetime) {}

  private final GitHubEndpoints endpoints;
  private final ClientIdentity identity;
  private final UpstreamClient client;

  GitHubApi(final Settings settings, final GitHubEndpoints endpoints) {
    this.endpoints = endpoints;
    this.identity = new ClientIdentity(settings);
    this.client = new UpstreamClient(settings, TIMEOUT);
  }

  DeviceCode startLogin(final String domain) {
    final Json.Obj answer =
        post(
            endpoints.loginUrl(domain) + "/login/device/code",
            Map.of("client_id", CLIENT_ID, "scope", "read:user"));
    final DeviceCode device =
        new DeviceCode(
            answer.text("device_code"),
            answer.text("user_code"),
            answer.text("verification_uri"),
            Math.max(1, integer(answer, "interval", 5)),
            Math.max(1, integer(answer, "expires_in", 900)));
    if (device.code() == null || device.userCode() == null || device.verificationUrl() == null) {
      throw new SvigrumAuthException("GitHub's login answer is incomplete");
    }
    return device;
  }

  /** Waits until the user has approved the login, and returns the GitHub token. */
  String awaitLogin(final String domain, final DeviceCode device) {
    final Instant deadline = Instant.now().plusSeconds(device.lifetime());
    int interval = device.intervalSeconds();
    while (Instant.now().isBefore(deadline)) {
      final Json.Obj answer =
          post(
              endpoints.loginUrl(domain) + "/login/oauth/access_token",
              Map.of(
                  "client_id",
                  CLIENT_ID,
                  "device_code",
                  device.code(),
                  "grant_type",
                  "urn:ietf:params:oauth:grant-type:device_code"));
      final String token = answer.text("access_token");
      if (token != null && !token.isBlank()) {
        return token.strip();
      }
      final String error = answer.text("error");
      switch (error == null ? "" : error) {
        case "", "authorization_pending" -> {}
        case "slow_down" -> interval += SLOW_DOWN_SECONDS;
        case "expired_token" -> throw new SvigrumAuthException("The login code has expired");
        default -> {
          final String description = answer.text("error_description");
          throw new SvigrumAuthException(
              "GitHub refused the login: " + (description == null ? error : description));
        }
      }
      sleep(interval);
    }
    throw new SvigrumAuthException("The login code has expired");
  }

  /** Exchanges a GitHub token for a short-lived one that the model API accepts. */
  ApiToken exchange(final String gitHubToken, final String integration) {
    final Json.Obj answer = get(endpoints.tokenExchangeUrl(), gitHubToken, integration);
    final String token = answer.text("token");
    if (token == null || token.isBlank()) {
      throw new SvigrumAuthException("GitHub's token exchange returned no token");
    }
    return new ApiToken(
        token.strip(),
        Tokens.expiry(answer.get("expires_at"))
            .orElseGet(() -> Instant.now().plus(DEFAULT_LIFETIME)),
        apiUrl(answer, gitHubToken));
  }

  private String apiUrl(final Json.Obj exchange, final String gitHubToken) {
    final boolean usable =
        GitHubEndpoints.advertisedUrl(exchange)
            .filter(url -> endpoints.isApi(URI.create(url)))
            .isPresent();
    return usable
        ? endpoints.apiUrl(exchange)
        : endpoints.apiUrl(account(gitHubToken).orElseGet(Json::object));
  }

  /** The account behind a token, or empty when GitHub does not accept it. */
  Optional<Json.Obj> account(final String token) {
    try {
      return Optional.of(get(endpoints.userInfoUrl(), token, identity.integration(null)));
    } catch (final SvigrumException e) {
      LOG.log(System.Logger.Level.DEBUG, "Account lookup failed: {0}", e.getMessage());
      return Optional.empty();
    }
  }

  /** Lists the models an account can use, or nothing when the list is unavailable. */
  List<Json.Obj> models(final ApiToken token) {
    final URI url = URI.create(token.apiUrl() + "/models");
    if (!endpoints.isApi(url) || !endpoints.isTrusted(url)) {
      return List.of();
    }
    try {
      return get(url, token.token(), identity.integration(null)).list("data").stream()
          .filter(Json.Obj.class::isInstance)
          .map(Json.Obj.class::cast)
          .toList();
    } catch (final SvigrumException e) {
      LOG.log(System.Logger.Level.DEBUG, "Model listing failed: {0}", e.getMessage());
      return List.of();
    }
  }

  private Json.Obj get(final URI url, final String token, final String integration) {
    final HttpRequest.Builder request = HttpRequest.newBuilder(url).timeout(TIMEOUT);
    request.header("Accept", "application/json").header("Authorization", "Bearer " + token);
    identity.headers(integration).forEach(request::header);
    return call(request.build());
  }

  private Json.Obj post(final String url, final Map<String, String> form) {
    final String body =
        form.entrySet().stream()
            .map(field -> field.getKey() + "=" + encode(field.getValue()))
            .collect(Collectors.joining("&"));
    return call(
        HttpRequest.newBuilder(URI.create(url))
            .timeout(TIMEOUT)
            .header("Accept", "application/json")
            .header("Content-Type", "application/x-www-form-urlencoded")
            .header("User-Agent", ClientIdentity.DEFAULT_USER_AGENT)
            .POST(HttpRequest.BodyPublishers.ofString(body))
            .build());
  }

  private Json.Obj call(final HttpRequest request) {
    final HttpResponse<InputStream> response = client.send(request);
    final String endpoint = request.uri().getHost() + request.uri().getPath();
    try (InputStream body = response.body()) {
      if (response.statusCode() != 200) {
        throw new SvigrumAuthException(endpoint + " answered HTTP " + response.statusCode());
      }
      return JsonReader.readObject(body.readNBytes(MAX_ANSWER));
    } catch (final IOException e) {
      throw new SvigrumAuthException("Cannot read the answer of " + endpoint, e);
    }
  }

  private static int integer(final Json.Obj object, final String name, final int defaultValue) {
    return object.get(name) instanceof final Json.Num number
        ? (int) number.asDouble()
        : defaultValue;
  }

  private static String encode(final String value) {
    return URLEncoder.encode(value, StandardCharsets.UTF_8);
  }

  private static void sleep(final int seconds) {
    try {
      Thread.sleep(Duration.ofSeconds(seconds));
    } catch (final InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new SvigrumAuthException("The login was interrupted", e);
    }
  }

  @Override
  public void close() {
    client.close();
  }
}
