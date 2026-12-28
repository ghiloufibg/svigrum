package io.github.ghiloufibg.svigrum.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SettingsTest {
  @TempDir private Path home;

  @Test
  void own_prefix_wins_over_headroom_prefix() {
    final Settings settings =
        Settings.of(Map.of("SVIGRUM_PORT", "1", "HEADROOM_PORT", "2", "HEADROOM_MODE", "token"));
    assertThat(settings.get("PORT")).contains("1");
    assertThat(settings.get("MODE")).contains("token");
  }

  @Test
  void environment_wins_over_the_config_file() throws IOException {
    Files.writeString(home.resolve("config.properties"), "PORT=3\nMODE=cache\n");
    final Settings settings =
        Settings.load(Map.of("SVIGRUM_HOME", home.toString(), "SVIGRUM_PORT", "1"));
    assertThat(settings.get("PORT")).contains("1");
    assertThat(settings.get("MODE")).contains("cache");
  }

  @Test
  void blank_values_count_as_unset() {
    assertThat(Settings.of(Map.of("SVIGRUM_PORT", " ")).integer("PORT", 9)).isEqualTo(9);
  }

  @Test
  void a_malformed_number_names_the_setting() {
    final Settings settings = Settings.of(Map.of("SVIGRUM_PORT", "abc"));
    assertThatThrownBy(() -> settings.integer("PORT", 9))
        .isInstanceOf(SvigrumConfigException.class)
        .hasMessageContaining("PORT");
  }
}
