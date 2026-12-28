// Ported from Headroom 0.46.0: headroom/providers/copilot/wrap.py
// Copyright 2025 Headroom Contributors. Licensed under the Apache License, Version 2.0.
package io.github.ghiloufibg.svigrum.copilot;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Builds the environment for using GitHub's hosted models through the proxy. */
public final class GitHubLaunch {
  private static final String OWN_KEY_PREFIX = "COPILOT_PROVIDER_";
  private static final List<String> TOKEN_VARIABLES =
      List.of(
          "GITHUB_COPILOT_API_TOKEN",
          "GITHUB_COPILOT_REFRESH_OAUTH_TOKEN",
          "GITHUB_COPILOT_API_TOKEN_EXPIRES_AT");

  private GitHubLaunch() {}

  /**
   * Presents the hosted models as an own-key provider. The agent only gets a placeholder key: the
   * proxy adds the real token.
   */
  public static Map<String, String> subscription(
      final Map<String, String> inherited,
      final String wireApi,
      final int port,
      final String project) {
    final Map<String, String> environment = withoutProvider(inherited);
    environment.put("COPILOT_PROVIDER_TYPE", "openai");
    environment.put("COPILOT_PROVIDER_BASE_URL", ByokLaunch.root(port, project) + "/v1");
    environment.put("COPILOT_PROVIDER_WIRE_API", wireApi);
    environment.put("COPILOT_PROVIDER_BEARER_TOKEN", SubscriptionAuth.PLACEHOLDER);
    return Map.copyOf(environment);
  }

  /** Redirects the agent's own GitHub connection, which keeps its login and model choice. */
  public static Map<String, String> nativeMode(
      final Map<String, String> inherited, final int port, final String project) {
    final Map<String, String> environment = withoutProvider(inherited);
    environment.put("COPILOT_API_URL", ByokLaunch.root(port, project));
    return Map.copyOf(environment);
  }

  private static Map<String, String> withoutProvider(final Map<String, String> inherited) {
    final Map<String, String> environment = new HashMap<>(inherited);
    environment.keySet().removeIf(name -> name.startsWith(OWN_KEY_PREFIX));
    TOKEN_VARIABLES.forEach(environment::remove);
    return environment;
  }

  /** Drops {@code --model auto}, which the API refuses; without it the agent chooses a model. */
  public static List<String> withoutAutoModel(final List<String> arguments) {
    final List<String> kept = new ArrayList<>();
    for (int i = 0; i < arguments.size(); i++) {
      final String argument = arguments.get(i);
      final boolean hasValue = argument.equals("--model") && i + 1 < arguments.size();
      if (hasValue && ByokLaunch.isAuto(arguments.get(i + 1))) {
        i++;
      } else if (!argument.startsWith("--model=")
          || !ByokLaunch.isAuto(argument.substring("--model=".length()))) {
        kept.add(argument);
      }
    }
    return List.copyOf(kept);
  }
}
