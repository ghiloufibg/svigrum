// Ported from Headroom 0.46.0: headroom/copilot_auth.py
// Copyright 2025 Headroom Contributors. Licensed under the Apache License, Version 2.0.
package io.github.ghiloufibg.svigrum.copilot;

import io.github.ghiloufibg.svigrum.core.Settings;
import io.github.ghiloufibg.svigrum.core.SvigrumAuthException;
import io.github.ghiloufibg.svigrum.core.SvigrumException;
import io.github.ghiloufibg.svigrum.core.json.Json;
import io.github.ghiloufibg.svigrum.core.json.JsonReader;
import io.github.ghiloufibg.svigrum.core.json.JsonWriter;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclEntryPermission;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.AclFileAttributeView;
import java.time.Instant;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;

/** The file that holds the GitHub token of a login, readable by its owner only. */
public final class LoginFile {
  private static final System.Logger LOG = System.getLogger(LoginFile.class.getName());

  private final Path path;

  public LoginFile(final Settings settings) {
    this.path =
        settings
            .get("COPILOT_AUTH_FILE")
            .map(Path::of)
            .orElseGet(() -> settings.home().resolve("copilot_auth.json"))
            .toAbsolutePath();
  }

  public Path path() {
    return path;
  }

  public Optional<String> read() {
    if (!Files.exists(path)) {
      return Optional.empty();
    }
    try {
      final Json.Obj content = JsonReader.readObject(Files.readAllBytes(path));
      return "oauth".equals(content.text("type"))
          ? Optional.ofNullable(content.text("refresh"))
              .map(String::strip)
              .filter(token -> !token.isEmpty())
          : Optional.empty();
    } catch (final IOException | SvigrumException e) {
      LOG.log(System.Logger.Level.WARNING, "Cannot read the login file {0}", path);
      return Optional.empty();
    }
  }

  /** Writes a private temporary file first, so the token is never readable by others. */
  public void save(final String token, final String domain) {
    final Json.Obj content =
        Json.object(
            "type", Json.of("oauth"),
            "provider", Json.of("github-copilot"),
            "refresh", Json.of(token),
            "domain", Json.of(GitHubEndpoints.loginHost(domain)),
            "created_at", Json.of(Instant.now().getEpochSecond()));
    try {
      Files.createDirectories(path.getParent());
      final Path temporary = Files.createTempFile(path.getParent(), ".login", ".tmp");
      try {
        restrictToOwner(temporary);
        Files.write(temporary, JsonWriter.COMPACT.writeBytes(content));
        Files.move(temporary, path, StandardCopyOption.REPLACE_EXISTING);
      } finally {
        Files.deleteIfExists(temporary);
      }
    } catch (final IOException e) {
      throw new SvigrumAuthException("Cannot save the login to " + path + ": " + e.getMessage(), e);
    }
  }

  /** Removes the saved login and tells whether there was one. */
  public boolean delete() {
    try {
      return Files.deleteIfExists(path);
    } catch (final IOException e) {
      throw new SvigrumAuthException("Cannot delete " + path + ": " + e.getMessage(), e);
    }
  }

  // POSIX systems already create temporary files with mode 600.
  private static void restrictToOwner(final Path file) throws IOException {
    final AclFileAttributeView view = Files.getFileAttributeView(file, AclFileAttributeView.class);
    if (view != null) {
      view.setAcl(
          List.of(
              AclEntry.newBuilder()
                  .setType(AclEntryType.ALLOW)
                  .setPrincipal(view.getOwner())
                  .setPermissions(EnumSet.allOf(AclEntryPermission.class))
                  .build()));
    }
  }
}
