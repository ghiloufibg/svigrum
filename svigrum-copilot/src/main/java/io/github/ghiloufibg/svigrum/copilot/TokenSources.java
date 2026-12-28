// Ported from Headroom 0.46.0: headroom/copilot_auth.py
// Copyright 2025 Headroom Contributors. Licensed under the Apache License, Version 2.0.
package io.github.ghiloufibg.svigrum.copilot;

import io.github.ghiloufibg.svigrum.core.Settings;
import io.github.ghiloufibg.svigrum.core.SvigrumException;
import io.github.ghiloufibg.svigrum.core.json.Json;
import io.github.ghiloufibg.svigrum.core.json.JsonReader;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.TimeUnit;

/**
 * Finds GitHub tokens in order of trust: our own login, dedicated variables, the files of other
 * GitHub tools, generic variables, and the GitHub command line. Operating system secret stores are
 * not read.
 */
final class TokenSources {
  private static final System.Logger LOG = System.getLogger(TokenSources.class.getName());
  private static final List<String> DEDICATED =
      List.of("GITHUB_COPILOT_GITHUB_TOKEN", "GITHUB_COPILOT_TOKEN", "COPILOT_GITHUB_TOKEN");
  private static final List<String> GENERIC = List.of("GH_TOKEN", "GITHUB_TOKEN");
  private static final List<String> TOKEN_KEYS =
      List.of("oauth_token", "oauthToken", "token", "access_token", "accessToken");
  private static final List<String> EXPIRY_KEYS =
      List.of("expires_at", "expiresAt", "expiry", "expires");
  private static final int GH_TIMEOUT_SECONDS = 10;

  /** A token and the place it came from. */
  record Found(String token, String source) {
    @Override
    public String toString() {
      return source;
    }
  }

  private final Settings settings;
  private final String host;

  TokenSources(final Settings settings, final GitHubEndpoints endpoints) {
    this.settings = settings;
    this.host = endpoints.gitHubHost();
  }

  List<Found> all() {
    final Map<String, Found> found = new LinkedHashMap<>();
    new LoginFile(settings).read().ifPresent(token -> add(found, token, "saved login"));
    addVariables(found, DEDICATED);
    toolFiles().forEach(path -> addFile(found, path));
    addVariables(found, GENERIC);
    gitHubCommand().ifPresent(token -> add(found, token, "gh auth token"));
    return List.copyOf(found.values());
  }

  private static void add(final Map<String, Found> found, final String token, final String source) {
    found.putIfAbsent(token, new Found(token, source));
  }

  private void addVariables(final Map<String, Found> found, final List<String> names) {
    for (final String name : names) {
      settings.environment(name).ifPresent(token -> add(found, token.strip(), name));
    }
  }

  private List<Path> toolFiles() {
    final Optional<String> override = settings.environment("GITHUB_COPILOT_TOKEN_FILE");
    if (override.isPresent()) {
      return List.of(Path.of(override.get()));
    }
    final List<Path> folders = new ArrayList<>();
    settings
        .environment("LOCALAPPDATA")
        .ifPresent(folder -> folders.add(Path.of(folder, "github-copilot")));
    final String home =
        settings.environment("HOME").orElseGet(() -> System.getProperty("user.home"));
    folders.add(Path.of(home, ".config", "github-copilot"));
    return folders.stream()
        .flatMap(folder -> List.of("apps.json", "hosts.json").stream().map(folder::resolve))
        .toList();
  }

  private void addFile(final Map<String, Found> found, final Path path) {
    if (!Files.isRegularFile(path)) {
      return;
    }
    try {
      entries(JsonReader.read(Files.readString(path)))
          .forEach(
              (key, entry) -> {
                if (key.toLowerCase(Locale.ROOT).contains(host)) {
                  token(entry).ifPresent(token -> add(found, token, path.toString()));
                }
              });
    } catch (final IOException | SvigrumException e) {
      LOG.log(System.Logger.Level.DEBUG, "Cannot read the credentials file {0}", path);
    }
  }

  private static Map<String, Json.Obj> entries(final Json content) {
    final Map<String, Json.Obj> entries = new LinkedHashMap<>();
    if (content instanceof Json.Obj(final Map<String, Json> members)) {
      members.forEach(
          (key, value) -> {
            if (value instanceof final Json.Obj entry) {
              entries.put(key, entry);
            }
          });
    } else if (content instanceof Json.Arr(final List<Json> items)) {
      for (final Json item : items) {
        if (item instanceof final Json.Obj entry) {
          final String name = entry.text("host") == null ? "githubHost" : "host";
          entries.put(entries.size() + ":" + entry.text(name), entry);
        }
      }
    }
    return entries;
  }

  private static Optional<String> token(final Json.Obj entry) {
    if (isExpired(entry)) {
      return Optional.empty();
    }
    for (final String key : TOKEN_KEYS) {
      final String value = entry.text(key);
      if (value != null && !value.isBlank()) {
        return Optional.of(value.strip());
      }
    }
    return entry.members().values().stream()
        .filter(Json.Obj.class::isInstance)
        .map(value -> token((Json.Obj) value))
        .flatMap(Optional::stream)
        .findFirst();
  }

  private static boolean isExpired(final Json.Obj entry) {
    return EXPIRY_KEYS.stream()
        .map(key -> Tokens.expiry(entry.get(key)))
        .flatMap(Optional::stream)
        .findFirst()
        .filter(expiry -> !Instant.now().isBefore(expiry.minus(ApiToken.EXPIRY_BUFFER)))
        .isPresent();
  }

  private Optional<String> gitHubCommand() {
    final List<String> command =
        new ArrayList<>(List.of(settings.environment("GH_PATH").orElse("gh"), "auth", "token"));
    if (!host.equals(GitHubEndpoints.DEFAULT_HOST)) {
      command.addAll(List.of("--hostname", host));
    }
    final ProcessBuilder builder =
        new ProcessBuilder(command).redirectError(ProcessBuilder.Redirect.DISCARD);
    builder.environment().clear();
    builder.environment().putAll(settings.environment());
    try {
      final Process process = builder.start();
      process.getOutputStream().close();
      if (!process.waitFor(GH_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
        process.destroyForcibly();
        return Optional.empty();
      }
      final String token = new String(process.getInputStream().readAllBytes()).strip();
      return process.exitValue() == 0 && !token.isEmpty() ? Optional.of(token) : Optional.empty();
    } catch (final IOException e) {
      return Optional.empty();
    } catch (final InterruptedException e) {
      Thread.currentThread().interrupt();
      return Optional.empty();
    }
  }
}
