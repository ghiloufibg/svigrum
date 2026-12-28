// Ported from Headroom 0.46.0: headroom/copilot_auth.py
// Copyright 2025 Headroom Contributors. Licensed under the Apache License, Version 2.0.
package io.github.ghiloufibg.svigrum.copilot;

import io.github.ghiloufibg.svigrum.core.Settings;
import io.github.ghiloufibg.svigrum.core.json.Json;
import java.net.URI;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;

/** The GitHub addresses to use, for github.com and for GitHub Enterprise. */
public final class GitHubEndpoints {
  static final String DEFAULT_API_URL = "https://api.githubcopilot.com";
  static final String DEFAULT_HOST = "github.com";
  private static final int HTTPS_PORT = 443;
  private static final int HTTP_PORT = 80;
  private static final List<String> API_PREFIXES = List.of("copilot-api.", "api.");
  private static final Set<String> GENERIC_API_HOSTS =
      Set.of("api.githubcopilot.com", "api.individual.githubcopilot.com");
  private static final Set<String> PLAN_API_HOSTS =
      Set.of("api.business.githubcopilot.com", "api.enterprise.githubcopilot.com");

  private final Settings settings;
  private final Optional<String> enterpriseHost;
  private final Optional<String> apiUrlOverride;

  GitHubEndpoints(final Settings settings) {
    this(settings, settings.environment("GITHUB_COPILOT_API_URL"));
  }

  private GitHubEndpoints(final Settings settings, final Optional<String> apiUrl) {
    this.settings = settings;
    this.enterpriseHost =
        settings
            .environment("GITHUB_COPILOT_ENTERPRISE_URL")
            .or(() -> settings.environment("GITHUB_COPILOT_ENTERPRISE_DOMAIN"))
            .flatMap(GitHubEndpoints::enterpriseHost);
    this.apiUrlOverride =
        apiUrl
            .map(GitHubEndpoints::withoutTrailingSlash)
            .or(() -> enterpriseHost.map(host -> "https://copilot-api." + host));
  }

  /** The same endpoints, with the models served from the given address. */
  GitHubEndpoints withApiUrl(final String apiUrl) {
    return new GitHubEndpoints(settings, Optional.of(apiUrl));
  }

  /** The host whose saved credentials apply. */
  String gitHubHost() {
    return settings
        .environment("GITHUB_COPILOT_HOST")
        .map(host -> host.strip().toLowerCase(Locale.ROOT))
        .or(() -> enterpriseHost)
        .or(() -> settings.environment("GITHUB_COPILOT_API_URL").flatMap(this::hostBehindApi))
        .orElse(DEFAULT_HOST);
  }

  private Optional<String> hostBehindApi(final String apiUrl) {
    final String host = withoutApiPrefix(host(apiUrl));
    final boolean generic =
        host.isEmpty()
            || isPublicApiHost(host(apiUrl))
            || Set.of(DEFAULT_HOST, "api.github.com", "githubcopilot.com").contains(host);
    return generic ? Optional.empty() : Optional.of(host);
  }

  String loginHost() {
    return enterpriseHost.orElse(DEFAULT_HOST);
  }

  /** The base address of the login pages. The setting exists so that tests can replace GitHub. */
  URI loginUrl(final String domain) {
    return URI.create(
        settings
            .get("GITHUB_LOGIN_URL")
            .map(GitHubEndpoints::withoutTrailingSlash)
            .orElseGet(() -> "https://" + loginHost(domain)));
  }

  static String loginHost(final String domain) {
    final String host = host("https://" + domain.strip().replaceFirst("^https?://", ""));
    return host.isEmpty() ? DEFAULT_HOST : host;
  }

  URI tokenExchangeUrl() {
    return internalUrl("GITHUB_COPILOT_TOKEN_EXCHANGE_URL", "/copilot_internal/v2/token");
  }

  URI userInfoUrl() {
    return internalUrl("GITHUB_COPILOT_USER_INFO_URL", "/copilot_internal/user");
  }

  private URI internalUrl(final String override, final String path) {
    return URI.create(
        settings
            .environment(override)
            .orElseGet(() -> "https://api." + enterpriseHost.orElse(DEFAULT_HOST) + path));
  }

  String apiUrl() {
    return apiUrlOverride.orElse(DEFAULT_API_URL);
  }

  /** Chooses the model host from the {@code endpoints} that GitHub advertises for an account. */
  String apiUrl(final Json.Obj account) {
    if (apiUrlOverride.isPresent()) {
      return apiUrlOverride.get();
    }
    final Optional<String> advertised = advertisedUrl(account);
    final String host = advertised.map(GitHubEndpoints::host).orElse("");
    if (PLAN_API_HOSTS.contains(host)) {
      return isPlanHostRefused() ? DEFAULT_API_URL : advertised.orElseThrow();
    }
    final boolean dedicated = host.endsWith(".githubcopilot.com");
    return dedicated && !GENERIC_API_HOSTS.contains(host)
        ? advertised.orElseThrow()
        : DEFAULT_API_URL;
  }

  static Optional<String> advertisedUrl(final Json.Obj account) {
    return account.get("endpoints") instanceof final Json.Obj endpoints
        ? Optional.ofNullable(endpoints.text("api"))
            .map(String::strip)
            .filter(url -> !url.isEmpty())
            .map(GitHubEndpoints::withoutTrailingSlash)
        : Optional.empty();
  }

  private boolean isPlanHostRefused() {
    return settings
        .environment("GITHUB_COPILOT_USE_ADVERTISED_HOST")
        .map(value -> value.strip().toLowerCase(Locale.ROOT))
        .filter(List.of("0", "false", "no", "off")::contains)
        .isPresent();
  }

  /** Whether an address serves GitHub's hosted models. */
  boolean isApi(final URI url) {
    if (url.getHost() == null) {
      return false;
    }
    final String host = url.getHost().toLowerCase(Locale.ROOT);
    return url.getAuthority().equalsIgnoreCase(URI.create(apiUrl()).getAuthority())
        || isPublicApiHost(host)
        || host.equals("copilot-api.ghe.com")
        || (host.startsWith("copilot-api.") && host.endsWith(".ghe.com"));
  }

  /** Whether the user's token may be sent there: the configured address, or HTTPS on its port. */
  boolean isTrusted(final URI url) {
    final URI configured = URI.create(apiUrl());
    final boolean sameOrigin =
        url.getScheme().equalsIgnoreCase(configured.getScheme())
            && url.getHost().equalsIgnoreCase(configured.getHost())
            && port(url) == port(configured);
    return sameOrigin || ("https".equalsIgnoreCase(url.getScheme()) && port(url) == HTTPS_PORT);
  }

  private static int port(final URI url) {
    if (url.getPort() >= 0) {
      return url.getPort();
    }
    return "https".equalsIgnoreCase(url.getScheme()) ? HTTPS_PORT : HTTP_PORT;
  }

  private static boolean isPublicApiHost(final String host) {
    return host.equals("githubcopilot.com") || host.endsWith(".githubcopilot.com");
  }

  /** Addresses such as {@code github.com/enterprises/acme} name an account, not a host. */
  private static Optional<String> enterpriseHost(final String url) {
    final String host =
        withoutApiPrefix(host("https://" + url.strip().replaceFirst("^https?://", "")));
    final boolean own =
        !host.isEmpty()
            && !Set.of(DEFAULT_HOST, "www.github.com", "api.github.com").contains(host)
            && !isPublicApiHost(host);
    return own ? Optional.of(host) : Optional.empty();
  }

  private static String withoutApiPrefix(final String host) {
    return API_PREFIXES.stream()
        .filter(host::startsWith)
        .findFirst()
        .map(prefix -> host.substring(prefix.length()))
        .orElse(host);
  }

  private static String host(final String url) {
    try {
      final String host = URI.create(url.strip()).getHost();
      return host == null ? "" : host.toLowerCase(Locale.ROOT);
    } catch (final IllegalArgumentException e) {
      return "";
    }
  }

  private static String withoutTrailingSlash(final String url) {
    return url.strip().replaceAll("/+$", "");
  }
}
