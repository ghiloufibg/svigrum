package io.github.ghiloufibg.svigrum.copilot;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.ghiloufibg.svigrum.core.SvigrumAuthException;
import io.github.ghiloufibg.svigrum.core.SvigrumConfigException;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class ByokLaunchTest {
  @Test
  void anthropic_uses_the_proxy_root() {
    final Map<String, String> environment =
        ByokLaunch.environment(
            Map.of("ANTHROPIC_API_KEY", "k", "COPILOT_PROVIDER_WIRE_API", "responses", "A", "b"),
            ProviderType.ANTHROPIC,
            Optional.empty(),
            8787,
            "my app");
    assertThat(environment)
        .containsEntry("COPILOT_PROVIDER_TYPE", "anthropic")
        .containsEntry("COPILOT_PROVIDER_BASE_URL", "http://127.0.0.1:8787/p/my%20app")
        .containsEntry("COPILOT_PROVIDER_API_KEY", "k")
        .containsEntry("A", "b")
        .doesNotContainKey("COPILOT_PROVIDER_WIRE_API");
  }

  @Test
  void openai_uses_the_versioned_path_and_a_wire_api() {
    final Map<String, String> environment =
        ByokLaunch.environment(
            Map.of("COPILOT_PROVIDER_API_KEY", "own", "OPENAI_API_KEY", "other"),
            ProviderType.OPENAI,
            Optional.empty(),
            1,
            "");
    assertThat(environment)
        .containsEntry("COPILOT_PROVIDER_BASE_URL", "http://127.0.0.1:1/v1")
        .containsEntry("COPILOT_PROVIDER_WIRE_API", "completions")
        .containsEntry("COPILOT_PROVIDER_API_KEY", "own");
  }

  @Test
  void a_missing_key_is_explained() {
    assertThatThrownBy(
            () -> ByokLaunch.environment(Map.of(), ProviderType.OPENAI, Optional.empty(), 1, "app"))
        .isInstanceOf(SvigrumAuthException.class)
        .hasMessageContaining("OPENAI_API_KEY");
  }

  @Test
  void the_model_comes_from_arguments_then_environment() {
    final Map<String, String> environment = Map.of("COPILOT_MODEL", "from-env");
    assertThat(ByokLaunch.model(List.of("-p", "x", "--model", "a"), environment)).contains("a");
    assertThat(ByokLaunch.model(List.of("--model=b"), environment)).contains("b");
    assertThat(ByokLaunch.model(List.of("--model"), environment)).contains("from-env");
    assertThat(ByokLaunch.model(List.of(), Map.of())).isEmpty();
  }

  @Test
  void automatic_model_choice_is_refused() {
    assertThatThrownBy(() -> ByokLaunch.requireConcreteModel(Optional.of("Auto")))
        .isInstanceOf(SvigrumConfigException.class);
  }
}
