// Ported from Headroom 0.46.0: headroom/copilot_auth.py (CopilotTokenProvider,
// apply_copilot_api_auth)
// Copyright 2025 Headroom Contributors. Licensed under the Apache License, Version 2.0.
package io.github.ghiloufibg.svigrum.copilot;

import io.github.ghiloufibg.svigrum.core.Settings;
import io.github.ghiloufibg.svigrum.core.SvigrumAuthException;
import io.github.ghiloufibg.svigrum.proxy.UpstreamAuth;
import java.net.URI;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReentrantLock;

/** Signs requests to GitHub's hosted models, renewing the short-lived token when needed. */
public final class SubscriptionAuth implements UpstreamAuth, AutoCloseable {
  static final String PLACEHOLDER = "svigrum-managed";
  private static final String AUTHORIZATION = "Authorization";
  private static final String BEARER = "bearer ";

  private final Settings settings;
  private final GitHubEndpoints endpoints;
  private final ClientIdentity identity;
  private final GitHubApi api;
  private final Optional<String> gitHubToken;
  private final Optional<ApiToken> initial;
  private final Map<String, ApiToken> byIntegration = new HashMap<>();
  private final Lock lock = new ReentrantLock();

  private SubscriptionAuth(
      final Settings settings,
      final GitHubEndpoints endpoints,
      final Optional<ApiToken> initial,
      final Optional<String> gitHubToken) {
    this.settings = settings;
    this.endpoints = endpoints;
    this.identity = new ClientIdentity(settings);
    this.api = new GitHubApi(settings, endpoints);
    this.initial = initial;
    this.gitHubToken = gitHubToken;
  }

  /** For a proxy started on its own: tokens come from the variables or the saved login. */
  public static SubscriptionAuth fromSettings(final Settings settings) {
    final GitHubEndpoints endpoints = new GitHubEndpoints(settings);
    final Optional<String> refresh = settings.environment("GITHUB_COPILOT_REFRESH_OAUTH_TOKEN");
    final Optional<Instant> expiry =
        settings.environment("GITHUB_COPILOT_API_TOKEN_EXPIRES_AT").flatMap(Tokens::expiry);
    final Instant untilThen = refresh.isPresent() ? expiry.orElse(Instant.EPOCH) : Instant.MAX;
    final Optional<ApiToken> initial =
        settings
            .environment("GITHUB_COPILOT_API_TOKEN")
            .map(token -> new ApiToken(token.strip(), untilThen, endpoints.apiUrl()));
    return new SubscriptionAuth(settings, endpoints, initial, refresh);
  }

  /** For a wrapped agent: starts from the access already checked with GitHub. */
  public static SubscriptionAuth forAccess(
      final Settings settings, final Subscription.Access access) {
    return new SubscriptionAuth(
        settings,
        new GitHubEndpoints(settings).withApiUrl(access.apiUrl()),
        Optional.of(access.token()),
        access.gitHubToken());
  }

  @Override
  public boolean covers(final URI upstream) {
    return endpoints.isApi(upstream);
  }

  @Override
  public void apply(final URI target, final Map<String, List<String>> headers) {
    final String integration =
        identity.integration(first(headers, ClientIdentity.INTEGRATION_HEADER));
    identity
        .headers(integration)
        .forEach((name, value) -> headers.putIfAbsent(name, List.of(value)));
    headers.remove("X-Api-Key");
    if (isForwardable(first(headers, AUTHORIZATION))) {
      return;
    }
    headers.remove(AUTHORIZATION);
    if (endpoints.isTrusted(target)) {
      headers.put(AUTHORIZATION, List.of("Bearer " + token(integration).token()));
      headers.put(ClientIdentity.INTEGRATION_HEADER, List.of(integration));
    }
  }

  private boolean isForwardable(final String authorization) {
    if (authorization == null
        || !authorization.regionMatches(true, 0, BEARER, 0, BEARER.length())) {
      return false;
    }
    final String token = authorization.substring(BEARER.length()).strip();
    final boolean ours =
        gitHubToken.isPresent() && initial.filter(own -> own.token().equals(token)).isPresent();
    return Tokens.isForwardable(token) && !ours;
  }

  private ApiToken token(final String integration) {
    lock.lock();
    try {
      final ApiToken cached = byIntegration.get(integration);
      if (cached != null && cached.isValid()) {
        return cached;
      }
      final ApiToken fresh = cached == null ? firstToken(integration) : renewed(integration);
      byIntegration.put(integration, fresh);
      return fresh;
    } finally {
      lock.unlock();
    }
  }

  private ApiToken firstToken(final String integration) {
    return initial
        .filter(token -> gitHubToken.isEmpty() || token.isValid())
        .orElseGet(() -> renewed(integration));
  }

  private ApiToken renewed(final String integration) {
    if (gitHubToken.isPresent()) {
      return api.exchange(gitHubToken.get(), integration);
    }
    if (initial.isPresent()) {
      return initial.get();
    }
    final String found =
        new TokenSources(settings, endpoints)
            .all().stream()
                .findFirst()
                .map(TokenSources.Found::token)
                .orElseThrow(
                    () ->
                        new SvigrumAuthException(
                            "No GitHub login found. Run 'svigrum copilot-auth login'."));
    return isExchangeRequested()
        ? api.exchange(found, integration)
        : new ApiToken(
            found, Instant.now().plus(Subscription.UNKNOWN_LIFETIME), endpoints.apiUrl());
  }

  private boolean isExchangeRequested() {
    return settings
        .environment("GITHUB_COPILOT_USE_TOKEN_EXCHANGE")
        .map(value -> value.strip().toLowerCase(java.util.Locale.ROOT))
        .filter(List.of("1", "true", "yes", "on")::contains)
        .isPresent();
  }

  private static String first(final Map<String, List<String>> headers, final String name) {
    final List<String> values = headers.get(name);
    return values == null || values.isEmpty() ? null : values.getFirst();
  }

  @Override
  public void close() {
    api.close();
  }
}
