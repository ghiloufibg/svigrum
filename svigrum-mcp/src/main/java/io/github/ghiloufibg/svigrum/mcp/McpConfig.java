package io.github.ghiloufibg.svigrum.mcp;

import io.github.ghiloufibg.svigrum.core.SvigrumConfigException;
import io.github.ghiloufibg.svigrum.core.SvigrumWireFormatException;
import io.github.ghiloufibg.svigrum.core.json.Json;
import io.github.ghiloufibg.svigrum.core.json.JsonReader;
import io.github.ghiloufibg.svigrum.core.json.JsonWriter;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.Objects;

/** The agent's list of MCP servers. Only the entry for Svigrúm ever changes. */
public final class McpConfig {
  private static final String SERVERS = "mcpServers";
  private static final String NAME = "svigrum";

  private final Path path;

  /**
   * @param agentHome the agent's own directory, usually {@code ~/.copilot}
   */
  public McpConfig(final Path agentHome) {
    path = agentHome.resolve("mcp-config.json");
  }

  public Path path() {
    return path;
  }

  /**
   * Adds or updates the entry.
   *
   * @param command the program to start, with its arguments
   * @return whether the file changed
   */
  public boolean install(final List<String> command) {
    final Json.Obj entry =
        Json.object(
            "tools",
            Json.array(Json.of("*")),
            "type",
            Json.of("local"),
            "command",
            Json.of(command.getFirst()),
            "args",
            new Json.Arr(command.subList(1, command.size()).stream().<Json>map(Json::of).toList()));
    final Json.Obj config = read();
    final Json.Obj servers = servers(config);
    return write(config, config.with(SERVERS, servers.with(NAME, entry)));
  }

  /**
   * Removes the entry.
   *
   * @return whether the file changed
   */
  public boolean uninstall() {
    final Json.Obj config = read();
    final Json.Obj servers = servers(config);
    return servers.get(NAME) != null && write(config, config.with(SERVERS, servers.without(NAME)));
  }

  private Json.Obj servers(final Json.Obj config) {
    return switch (config.get(SERVERS)) {
      case null -> Json.object();
      case final Json.Obj servers -> servers;
      default -> throw notUsable();
    };
  }

  private SvigrumConfigException notUsable() {
    return new SvigrumConfigException(
        path + " is not a valid list of MCP servers, so it was left as it is");
  }

  private Json.Obj read() {
    try {
      return Files.exists(path) ? JsonReader.readObject(Files.readAllBytes(path)) : Json.object();
    } catch (final SvigrumWireFormatException e) {
      throw notUsable();
    } catch (final IOException e) {
      throw new SvigrumConfigException("Cannot read " + path + ": " + e, e);
    }
  }

  private boolean write(final Json.Obj before, final Json.Obj after) {
    if (Objects.equals(before, after)) {
      return false;
    }
    try {
      // A link must keep pointing to the file, which some people keep in a repository.
      final Path target = Files.exists(path) ? path.toRealPath() : path;
      Files.createDirectories(target.toAbsolutePath().getParent());
      final Path draft = target.resolveSibling(target.getFileName() + ".svigrum");
      try {
        if (Files.exists(target)) {
          // This keeps the permissions: entries of other servers may hold secrets.
          Files.copy(
              target,
              draft,
              StandardCopyOption.COPY_ATTRIBUTES,
              StandardCopyOption.REPLACE_EXISTING);
        }
        Files.writeString(draft, JsonWriter.pretty(after) + "\n");
        Files.move(draft, target, StandardCopyOption.REPLACE_EXISTING);
      } finally {
        Files.deleteIfExists(draft);
      }
      return true;
    } catch (final IOException e) {
      throw new SvigrumConfigException("Cannot change " + path + ": " + e, e);
    }
  }
}
