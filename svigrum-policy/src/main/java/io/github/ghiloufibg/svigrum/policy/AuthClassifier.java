// Ported from Headroom 0.46.0: headroom/proxy/auth_policy.py
// Copyright 2025 Headroom Contributors. Licensed under the Apache License, Version 2.0.
package io.github.ghiloufibg.svigrum.policy;

import java.util.List;
import java.util.Locale;
import java.util.function.Function;

public final class AuthClassifier {
  private static final List<String> SUBSCRIPTION_AGENTS =
      List.of(
          "claude-cli/",
          "claude-code/",
          "codex-cli/",
          "cursor/",
          "claude-vscode/",
          "github-copilot/",
          "anthropic-cli/",
          "antigravity/");
  private static final int JWT_SEGMENTS = 3;

  private AuthClassifier() {}

  /** Classifies a request; {@code header} returns a header's value, or {@code null}. */
  public static AuthMode classify(final Function<String, String> header) {
    final String agent = value(header, "user-agent").toLowerCase(Locale.ROOT);
    if (SUBSCRIPTION_AGENTS.stream().anyMatch(agent::contains)) {
      return AuthMode.SUBSCRIPTION;
    }
    final String authorization = value(header, "authorization");
    final int space = authorization.indexOf(' ');
    final boolean bearer =
        space >= 0 && authorization.substring(0, space).equalsIgnoreCase("bearer");
    if (bearer) {
      return classifyToken(authorization.substring(space).stripLeading());
    }
    return authorization.isEmpty() ? AuthMode.PAYG : AuthMode.OAUTH;
  }

  private static AuthMode classifyToken(final String token) {
    if (token.startsWith("sk-ant-oat")) {
      return AuthMode.OAUTH;
    }
    if (token.startsWith("sk-")) {
      return AuthMode.PAYG;
    }
    return token.split("\\.", -1).length >= JWT_SEGMENTS ? AuthMode.OAUTH : AuthMode.PAYG;
  }

  private static String value(final Function<String, String> header, final String name) {
    final String value = header.apply(name);
    return value == null ? "" : value;
  }
}
