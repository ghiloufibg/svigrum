// Ported from Headroom 0.46.0: headroom/copilot_auth.py (build_copilot_upstream_url)
// Copyright 2025 Headroom Contributors. Licensed under the Apache License, Version 2.0.
package io.github.ghiloufibg.svigrum.proxy;

import java.net.URI;
import java.util.Locale;
import java.util.regex.Pattern;

/** Chooses the upstream for a request path and builds the address to call. */
final class UpstreamRoute {
  private static final Pattern VERSIONED_BASE = Pattern.compile("/v[0-9]+$");
  private static final Pattern INLINE_COMPLETIONS =
      Pattern.compile("/v1/engines/[^/]+/completions/*");
  private static final String VERSION_PREFIX = "/v1/";

  private UpstreamRoute() {}

  static URI resolve(
      final ProxyConfig config, final String rawPath, final String query, final boolean anthropic) {
    final URI base = anthropic ? config.anthropicUrl() : config.openAiUrl();
    final String address = join(base, rawPath);
    return URI.create(query == null ? address : address + "?" + query);
  }

  private static String join(final URI base, final String path) {
    final boolean dropVersion =
        isHostedByGitHub(base.getHost())
            ? !path.startsWith("/v1/messages") && !INLINE_COMPLETIONS.matcher(path).matches()
            : VERSIONED_BASE.matcher(base.getPath()).find();
    final boolean versioned = path.startsWith(VERSION_PREFIX);
    return base + (dropVersion && versioned ? path.substring(VERSION_PREFIX.length() - 1) : path);
  }

  static boolean isHostedByGitHub(final String host) {
    final String name = host.toLowerCase(Locale.ROOT);
    return name.equals("githubcopilot.com")
        || name.endsWith(".githubcopilot.com")
        || name.equals("copilot-api.ghe.com")
        || (name.startsWith("copilot-api.") && name.endsWith(".ghe.com"));
  }
}
