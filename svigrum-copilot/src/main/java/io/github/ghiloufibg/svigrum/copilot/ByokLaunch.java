// Ported from Headroom 0.46.0: headroom/providers/copilot/wrap.py
// Copyright 2025 Headroom Contributors. Licensed under the Apache License, Version 2.0.
package io.github.ghiloufibg.svigrum.copilot;

import io.github.ghiloufibg.svigrum.core.SvigrumAuthException;
import io.github.ghiloufibg.svigrum.core.SvigrumConfigException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/** Builds the environment that points Copilot CLI's own-key mode at the proxy. */
public final class ByokLaunch {
  private static final String KEY = "COPILOT_PROVIDER_API_KEY";
  private static final int MAX_PROJECT_NAME = 128;

  private ByokLaunch() {}

  public static Map<String, String> environment(
      final Map<String, String> inherited,
      final ProviderType provider,
      final Optional<String> wireApi,
      final int port,
      final String project) {
    final Map<String, String> environment = new HashMap<>(inherited);
    environment.putIfAbsent(KEY, "");
    if (environment.get(KEY).isBlank()) {
      environment.put(KEY, providerKey(inherited, provider));
    }
    environment.put("COPILOT_PROVIDER_TYPE", provider.name().toLowerCase(Locale.ROOT));
    environment.remove("COPILOT_PROVIDER_WIRE_API");
    final String root = root(port, project);
    if (provider == ProviderType.ANTHROPIC) {
      environment.put("COPILOT_PROVIDER_BASE_URL", root);
    } else {
      environment.put("COPILOT_PROVIDER_BASE_URL", root + "/v1");
      environment.put("COPILOT_PROVIDER_WIRE_API", wireApi.orElse("completions"));
    }
    return Map.copyOf(environment);
  }

  static String root(final int port, final String project) {
    return "http://127.0.0.1:" + port + projectPrefix(project);
  }

  static boolean isAuto(final String model) {
    return model.strip().equalsIgnoreCase("auto");
  }

  /** Whether the environment holds a key for the given provider. */
  public static boolean hasKey(final Map<String, String> environment, final ProviderType provider) {
    return !environment.getOrDefault(KEY, "").isBlank()
        || !environment.getOrDefault(keyVariable(provider), "").isBlank();
  }

  private static String keyVariable(final ProviderType provider) {
    return provider == ProviderType.ANTHROPIC ? "ANTHROPIC_API_KEY" : "OPENAI_API_KEY";
  }

  private static String providerKey(
      final Map<String, String> environment, final ProviderType provider) {
    final String name = keyVariable(provider);
    final String key = environment.getOrDefault(name, "");
    if (key.isBlank()) {
      throw new SvigrumAuthException("No provider API key found. Set " + name + " or " + KEY + ".");
    }
    return key;
  }

  private static String projectPrefix(final String project) {
    final StringBuilder name = new StringBuilder();
    project.codePoints().filter(c -> !Character.isISOControl(c)).forEach(name::appendCodePoint);
    final String clean = name.toString().strip();
    if (clean.isEmpty()) {
      return "";
    }
    final String bounded =
        clean.codePointCount(0, clean.length()) > MAX_PROJECT_NAME
            ? clean.substring(0, clean.offsetByCodePoints(0, MAX_PROJECT_NAME))
            : clean;
    return "/p/" + URLEncoder.encode(bounded, StandardCharsets.UTF_8).replace("+", "%20");
  }

  /** The model chosen on the command line, or else in the environment. */
  public static Optional<String> model(
      final List<String> arguments, final Map<String, String> environment) {
    for (int i = 0; i < arguments.size(); i++) {
      final String argument = arguments.get(i);
      if (argument.startsWith("--model=")) {
        return Optional.of(argument.substring("--model=".length()));
      }
      if (argument.equals("--model") && i + 1 < arguments.size()) {
        return Optional.of(arguments.get(i + 1));
      }
    }
    return Optional.ofNullable(environment.get("COPILOT_MODEL"))
        .or(() -> Optional.ofNullable(environment.get("COPILOT_PROVIDER_MODEL_ID")))
        .filter(model -> !model.isBlank());
  }

  public static void requireConcreteModel(final Optional<String> model) {
    if (model.filter(ByokLaunch::isAuto).isPresent()) {
      throw new SvigrumConfigException(
          "'--model auto' does not work with your own provider key. Name a model, for example"
              + " --model gpt-4o, or use --subscription.");
    }
  }
}
