package io.github.ghiloufibg.svigrum.cli;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.ghiloufibg.svigrum.core.Settings;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class BannerTest {
  @TempDir private Path home;

  @Test
  void rules_by_choice_need_no_models() {
    final Settings settings =
        Settings.of(Map.of("SVIGRUM_HOME", home.toString(), "SVIGRUM_DETECT_BACKEND", "regex"));
    assertThat(ProxyCommand.recognition(settings)).isEqualTo("by rules");
  }

  @Test
  void missing_models_are_named_in_the_line() {
    final Settings settings =
        Settings.of(Map.of("SVIGRUM_HOME", home.toString(), "SVIGRUM_DETECT_BACKEND", "magika"));
    assertThat(ProxyCommand.recognition(settings))
        .contains("until the models are installed")
        .contains("svigrum doctor");
  }
}
