package io.github.ghiloufibg.svigrum.proxy;

import io.github.ghiloufibg.svigrum.core.Settings;
import io.github.ghiloufibg.svigrum.core.json.Json;
import io.github.ghiloufibg.svigrum.metrics.Steering;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/** The settings for shorter answers. They can change while the proxy runs. */
final class SteeringSettings {
  static final String SWITCH = "OUTPUT_SHAPER";
  static final String LEVEL = "VERBOSITY_LEVEL";
  static final String HOLDOUT = "OUTPUT_HOLDOUT";
  private static final List<String> NAMES = List.of(SWITCH, LEVEL, HOLDOUT);
  private static final List<String> PREFIXES = List.of("SVIGRUM_", "HEADROOM_");

  private final Settings settings;
  private final Map<String, String> changed = new ConcurrentHashMap<>();

  SteeringSettings(final Settings settings) {
    this.settings = settings;
  }

  /**
   * Changes settings, given with their prefix. Names that cannot change while the proxy runs are
   * left out of the result.
   */
  Json.Obj change(final Json.Obj values) {
    final Map<String, Json> applied = new LinkedHashMap<>();
    values
        .members()
        .forEach(
            (name, value) -> {
              if (value instanceof Json.Str(final String text)) {
                unprefixed(name)
                    .ifPresent(
                        known -> {
                          changed.put(known, text);
                          applied.put(name, value);
                        });
              }
            });
    return new Json.Obj(applied);
  }

  private static Optional<String> unprefixed(final String name) {
    return PREFIXES.stream()
        .filter(name::startsWith)
        .map(prefix -> name.substring(prefix.length()))
        .filter(NAMES::contains)
        .findFirst();
  }

  Json.Obj toJson() {
    final Map<String, Json> values = new LinkedHashMap<>();
    NAMES.forEach(
        name ->
            values.put(
                PREFIXES.getFirst() + name, value(name).<Json>map(Json::of).orElse(Json.NULL)));
    return new Json.Obj(values);
  }

  private Optional<String> value(final String name) {
    return Optional.ofNullable(changed.get(name)).or(() -> settings.get(name)).map(String::strip);
  }

  boolean isOn() {
    return value(SWITCH)
        .filter(value -> Set.of("1", "true", "yes").contains(value.toLowerCase()))
        .isPresent();
  }

  int level() {
    try {
      final int level = value(LEVEL).map(Integer::parseInt).orElse(Steering.DEFAULT_LEVEL);
      return Math.clamp(level, 0, Steering.MAX_LEVEL);
    } catch (final NumberFormatException e) {
      return Steering.DEFAULT_LEVEL;
    }
  }

  /** The share of conversations to leave alone. */
  double holdout() {
    try {
      return value(HOLDOUT).map(Double::parseDouble).orElse(0.0);
    } catch (final NumberFormatException e) {
      return 0;
    }
  }
}
