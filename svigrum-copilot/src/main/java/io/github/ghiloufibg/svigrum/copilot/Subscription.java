// Ported from Headroom 0.46.0: headroom/copilot_auth.py
// Copyright 2025 Headroom Contributors. Licensed under the Apache License, Version 2.0.
package io.github.ghiloufibg.svigrum.copilot;

import io.github.ghiloufibg.svigrum.core.Settings;
import io.github.ghiloufibg.svigrum.core.SvigrumAuthException;
import io.github.ghiloufibg.svigrum.core.SvigrumException;
import io.github.ghiloufibg.svigrum.core.json.Json;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.function.Consumer;

/** The user's GitHub login, and the tokens for the hosted models that it gives access to. */
public final class Subscription {
  private static final System.Logger LOG = System.getLogger(Subscription.class.getName());
  private static final List<String> API_TOKEN_VARIABLES =
      List.of("GITHUB_COPILOT_API_TOKEN", "COPILOT_PROVIDER_BEARER_TOKEN");
  static final Duration UNKNOWN_LIFETIME = Duration.ofHours(1);

  /** A token GitHub accepted, and the GitHub token that can replace it, when there is one. */
  public record Access(ApiToken token, Optional<String> gitHubToken, String source) {
    public String apiUrl() {
      return token.apiUrl();
    }

    @Override
    public String toString() {
      return "Access[" + token + ", " + source + "]";
    }
  }

  private final Settings settings;
  private final GitHubEndpoints endpoints;

  public Subscription(final Settings settings) {
    this.settings = settings;
    this.endpoints = new GitHubEndpoints(settings);
  }

  public String defaultDomain() {
    return endpoints.loginHost();
  }

  /**
   * Logs in with a code that the user types in a browser. {@code instructions} receives the lines
   * to show while waiting.
   */
  public void login(final String domain, final Consumer<String> instructions) {
    try (GitHubApi api = new GitHubApi(settings, endpoints)) {
      final GitHubApi.DeviceCode device = api.startLogin(domain);
      instructions.accept("Open " + device.verificationUrl());
      instructions.accept("and enter the code " + device.userCode());
      new LoginFile(settings).save(api.awaitLogin(domain, device), domain);
    }
  }

  public Optional<String> savedLoginFingerprint() {
    return new LoginFile(settings).read().map(Tokens::fingerprint);
  }

  /** Whether any GitHub token is at hand. Nothing is checked with GitHub. */
  public boolean hasLogin() {
    return API_TOKEN_VARIABLES.stream().anyMatch(name -> settings.environment(name).isPresent())
        || !new TokenSources(settings, endpoints).all().isEmpty();
  }

  /** Finds the first token that GitHub accepts for the hosted models. */
  public Access resolve() {
    try (GitHubApi api = new GitHubApi(settings, endpoints)) {
      return explicitToken(api)
          .or(() -> discoveredToken(api))
          .orElseThrow(
              () ->
                  new SvigrumAuthException(
                      "No GitHub login gives access to the hosted models. Run 'svigrum"
                          + " copilot-auth login', or set GITHUB_COPILOT_TOKEN."));
    }
  }

  private Optional<Access> explicitToken(final GitHubApi api) {
    for (final String name : API_TOKEN_VARIABLES) {
      final Optional<Access> access =
          settings.environment(name).flatMap(token -> accepted(api, token.strip(), name));
      if (access.isPresent()) {
        return access;
      }
    }
    return Optional.empty();
  }

  private Optional<Access> discoveredToken(final GitHubApi api) {
    for (final TokenSources.Found found : new TokenSources(settings, endpoints).all()) {
      final Optional<Access> access =
          Tokens.isApiToken(found.token())
              ? accepted(api, found.token(), found.source())
              : exchanged(api, found);
      if (access.isPresent()) {
        return access;
      }
    }
    return Optional.empty();
  }

  private Optional<Access> accepted(final GitHubApi api, final String token, final String source) {
    return api.account(token)
        .map(
            account ->
                new Access(
                    new ApiToken(
                        token, Instant.now().plus(UNKNOWN_LIFETIME), endpoints.apiUrl(account)),
                    Optional.empty(),
                    source));
  }

  private Optional<Access> exchanged(final GitHubApi api, final TokenSources.Found found) {
    try {
      final String integration = new ClientIdentity(settings).integration(null);
      return Optional.of(
          new Access(
              api.exchange(found.token(), integration),
              Optional.of(found.token()),
              found.source()));
    } catch (final SvigrumException e) {
      LOG.log(
          System.Logger.Level.DEBUG,
          "GitHub did not accept the token from {0}: {1}",
          found.source(),
          e.getMessage());
      return Optional.empty();
    }
  }

  /** The wire API for a model: what GitHub lists for it, or else the rule for its family. */
  public String wireApi(final Access access, final Optional<String> model) {
    if (model.isEmpty()) {
      return WireApiRule.forModel("", List.of());
    }
    try (GitHubApi api = new GitHubApi(settings, endpoints.withApiUrl(access.apiUrl()))) {
      final List<Json.Obj> models = api.models(access.token());
      return WireApiRule.forModel(model.get(), models);
    }
  }
}
