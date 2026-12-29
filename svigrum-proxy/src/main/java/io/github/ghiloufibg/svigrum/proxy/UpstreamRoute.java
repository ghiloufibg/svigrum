// Ported from Headroom 0.46.0: headroom/copilot_auth.py (build_copilot_upstream_url)
// Copyright 2025 Headroom Contributors. Licensed under the Apache License, Version 2.0.
package io.github.ghiloufibg.svigrum.proxy;

import java.net.URI;
import java.util.regex.Pattern;

/** Chooses the upstream for a request path and builds the address to call. */
final class UpstreamRoute {
  private static final Pattern VERSIONED_BASE = Pattern.compile("/v[0-9]+$");
  private static final Pattern INLINE_COMPLETIONS =
      Pattern.compile("/v1/engines/[^/]+/completions/*");
  private static final String VERSION_PREFIX = "/v1/";

  private UpstreamRoute() {}

  static URI resolve(
      final ProxyConfig config,
      final String rawPath,
      final String query,
      final boolean anthropic,
      final boolean gitHub) {
    final URI base = anthropic ? config.anthropicUrl() : config.openAiUrl();
    // A path such as "@other.example/x" would turn the host of the base into a user name.
    if (!rawPath.startsWith("/")) {
      throw new IllegalArgumentException("The path of a request has to start with a slash");
    }
    final String address = join(base, rawPath, gitHub);
    final URI target = URI.create(query == null ? address : address + "?" + query);
    if (!base.getRawAuthority().equalsIgnoreCase(target.getRawAuthority())) {
      throw new IllegalArgumentException("A request cannot choose its own upstream");
    }
    return target;
  }

  private static String join(final URI base, final String path, final boolean gitHub) {
    final boolean dropVersion =
        gitHub
            ? !path.startsWith("/v1/messages") && !INLINE_COMPLETIONS.matcher(path).matches()
            : VERSIONED_BASE.matcher(base.getPath()).find();
    final boolean versioned = path.startsWith(VERSION_PREFIX);
    return base + (dropVersion && versioned ? path.substring(VERSION_PREFIX.length() - 1) : path);
  }
}
