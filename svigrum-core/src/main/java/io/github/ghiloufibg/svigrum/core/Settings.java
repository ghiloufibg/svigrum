package io.github.ghiloufibg.svigrum.core;

import java.io.IOException;
import java.io.Reader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;
import java.util.Set;

/**
 * Looks settings up in the environment, first as {@code SVIGRUM_X}, then as {@code HEADROOM_X}, and
 * finally in the config file.
 */
public final class Settings {
  private static final String PREFIX = "SVIGRUM_";
  private static final String FALLBACK_PREFIX = "HEADROOM_";

  private final Map<String, String> environment;
  private final Map<String, String> file;

  private Settings(final Map<String, String> environment, final Map<String, String> file) {
    this.environment = Map.copyOf(environment);
    this.file = Map.copyOf(file);
  }

  public static Settings of(final Map<String, String> environment) {
    return new Settings(environment, Map.of());
  }

  public static Settings load(final Map<String, String> environment) {
    final Path path = of(environment).home().resolve("config.properties");
    return new Settings(environment, readFile(path));
  }

  private static Map<String, String> readFile(final Path path) {
    if (!Files.isRegularFile(path)) {
      return Map.of();
    }
    final Properties properties = new Properties();
    try (Reader reader = Files.newBufferedReader(path)) {
      properties.load(reader);
    } catch (final IOException | IllegalArgumentException e) {
      throw new SvigrumConfigException("Cannot read " + path + ": " + e.getMessage(), e);
    }
    final Map<String, String> values = new HashMap<>();
    properties.forEach((key, value) -> values.put(key.toString(), value.toString()));
    return values;
  }

  /** The value of a prefixed setting; {@code name} is given without its prefix. */
  public Optional<String> get(final String name) {
    return environment(PREFIX + name)
        .or(() -> environment(FALLBACK_PREFIX + name))
        .or(() -> Optional.ofNullable(file.get(name)).filter(value -> !value.isBlank()));
  }

  /** The value of a variable that has no Svigrúm prefix, such as {@code HTTPS_PROXY}. */
  public Optional<String> environment(final String name) {
    return Optional.ofNullable(environment.get(name)).filter(value -> !value.isBlank());
  }

  public Map<String, String> environment() {
    return environment;
  }

  public int integer(final String name, final int defaultValue) {
    final Optional<String> value = get(name);
    if (value.isEmpty()) {
      return defaultValue;
    }
    try {
      return Integer.parseInt(value.get().strip());
    } catch (final NumberFormatException e) {
      throw new SvigrumConfigException(name + " must be a whole number, not '" + value.get() + "'");
    }
  }

  /** Whether a switch is on: {@code 1}, {@code true}, {@code yes} or {@code on}. */
  public boolean isOn(final String name) {
    return get(name).filter(Settings::isTrue).isPresent();
  }

  /** Whether a value means yes. */
  public static boolean isTrue(final String value) {
    return Set.of("1", "true", "yes", "on").contains(value.strip().toLowerCase(Locale.ROOT));
  }

  /** Svigrúm's own directory, the only place outside the CLI's configuration it writes to. */
  public Path home() {
    return environment(PREFIX + "HOME")
        .map(Path::of)
        .orElseGet(() -> Path.of(System.getProperty("user.home"), ".svigrum"));
  }
}
