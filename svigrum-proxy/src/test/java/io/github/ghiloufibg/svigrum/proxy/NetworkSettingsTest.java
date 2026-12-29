package io.github.ghiloufibg.svigrum.proxy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.ghiloufibg.svigrum.core.Settings;
import io.github.ghiloufibg.svigrum.core.SvigrumConfigException;
import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class NetworkSettingsTest {
  @TempDir private Path folder;

  @ParameterizedTest
  @CsvSource({
    "https://api.openai.com, true",
    "http://api.openai.com, false",
    "https://llm.corp.example, false",
    "https://corp.example, false",
    "https://notcorp.example, true",
    "https://exact.test:8443, false",
    "https://127.0.0.1:9, false"
  })
  void proxy_variables_select_the_route(final String target, final boolean proxied) {
    final NetworkProxy network =
        NetworkProxy.from(
            Settings.of(
                Map.of(
                    "HTTPS_PROXY", "http://user:p%40ss@proxy.test:3128",
                    "NO_PROXY", ".corp.example, exact.test:8443")));
    assertThat(network.select(URI.create(target)).getFirst().address() != null).isEqualTo(proxied);
    assertThat(network.authenticator()).isPresent();
  }

  @Test
  void an_invalid_proxy_is_refused_without_showing_its_password() {
    final Settings settings = Settings.of(Map.of("HTTPS_PROXY", "socks5://u:hunter2@h:1"));
    assertThatThrownBy(() -> NetworkProxy.from(settings))
        .isInstanceOf(SvigrumConfigException.class)
        .hasMessageNotContaining("hunter2");
  }

  @ParameterizedTest
  @CsvSource({
    "https://api.githubcopilot.com, /v1/chat/completions, https://api.githubcopilot.com/chat/completions",
    "https://api.githubcopilot.com, /v1/messages, https://api.githubcopilot.com/v1/messages",
    "https://copilot-api.acme.ghe.com, /v1/responses, https://copilot-api.acme.ghe.com/responses",
    "https://gateway.test/openai/v1, /v1/models, https://gateway.test/openai/v1/models",
    "https://gateway.test/api, /v1/models, https://gateway.test/api/v1/models"
  })
  void upstream_addresses_follow_the_reference(
      final String base, final String path, final String expected) {
    final boolean gitHub = base.contains("copilot");
    final ProxyConfig config =
        ProxyConfig.from(Settings.of(Map.of())).withOpenAiUrl(base).withAnthropicUrl(base);
    assertThat(UpstreamRoute.resolve(config, path, null, false, gitHub)).hasToString(expected);
  }

  @ParameterizedTest
  @CsvSource({"@other.example/v1/models", ":80@other.example/x", "other.example/x", "''"})
  void a_request_cannot_choose_its_upstream(final String path) {
    final ProxyConfig config = ProxyConfig.from(Settings.of(Map.of()));
    assertThatThrownBy(() -> UpstreamRoute.resolve(config, path, null, false, false))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void a_path_with_two_slashes_stays_on_the_upstream() {
    final ProxyConfig config = ProxyConfig.from(Settings.of(Map.of()));
    assertThat(UpstreamRoute.resolve(config, "//other.example/x", null, false, false).getHost())
        .isEqualTo("api.openai.com");
  }

  @Test
  void an_invalid_upstream_is_refused() {
    final ProxyConfig config = ProxyConfig.from(Settings.of(Map.of()));
    assertThatThrownBy(() -> config.withOpenAiUrl("ftp://x"))
        .isInstanceOf(SvigrumConfigException.class);
    assertThatThrownBy(() -> config.withOpenAiUrl("not a url"))
        .isInstanceOf(SvigrumConfigException.class);
  }

  @Test
  void a_bad_ca_bundle_is_reported() throws IOException {
    final Path empty = Files.writeString(folder.resolve("ca.pem"), "nothing here");
    for (final Path path : new Path[] {empty, folder.resolve("missing.pem")}) {
      final Settings settings = Settings.of(Map.of("SVIGRUM_CA_BUNDLE", path.toString()));
      assertThatThrownBy(() -> TlsTrust.context(settings))
          .isInstanceOf(SvigrumConfigException.class)
          .hasMessageContaining(path.toString());
    }
  }
}
