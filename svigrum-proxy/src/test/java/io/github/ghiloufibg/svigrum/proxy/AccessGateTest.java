package io.github.ghiloufibg.svigrum.proxy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.Headers;
import io.github.ghiloufibg.svigrum.core.Settings;
import io.github.ghiloufibg.svigrum.core.SvigrumConfigException;
import java.net.InetAddress;
import java.util.Map;
import org.junit.jupiter.api.Test;

class AccessGateTest {
  private static final InetAddress HERE = InetAddress.ofLiteral("127.0.0.1");
  private static final InetAddress ELSEWHERE = InetAddress.ofLiteral("192.168.0.7");
  private static final InetAddress EVERYWHERE = InetAddress.ofLiteral("0.0.0.0");

  private static AccessGate gate(final String... settings) {
    return new AccessGate(
        Settings.of(settings.length == 0 ? Map.of() : Map.of(settings[0], settings[1])));
  }

  private static Headers headers(final String... entries) {
    final Headers headers = new Headers();
    for (int i = 0; i < entries.length; i += 2) {
      headers.add(entries[i], entries[i + 1]);
    }
    return headers;
  }

  @Test
  void an_address_that_others_can_reach_needs_a_token_or_consent() {
    assertThatThrownBy(() -> gate().checkListening(EVERYWHERE))
        .isInstanceOf(SvigrumConfigException.class)
        .hasMessageContaining("SVIGRUM_PROXY_TOKEN");
    assertThatCode(
            () -> {
              gate().checkListening(HERE);
              gate("HEADROOM_PROXY_TOKEN", "t").checkListening(EVERYWHERE);
              gate("SVIGRUM_ALLOW_UNAUTHENTICATED_BIND", "1").checkListening(EVERYWHERE);
            })
        .doesNotThrowAnyException();
  }

  @Test
  void others_must_send_the_token() {
    final AccessGate gate = gate("SVIGRUM_PROXY_TOKEN", "secret");
    final String path = "/v1/responses";
    assertThat(gate.allows(ELSEWHERE, "POST", path, headers("Host", "localhost"))).isFalse();
    for (final String wrong :
        new String[] {"Bearer secrets", "Bearer ", "secret", "Basic secret"}) {
      assertThat(gate.allows(ELSEWHERE, "POST", path, headers("Authorization", wrong))).isFalse();
    }
    assertThat(gate.allows(ELSEWHERE, "POST", path, headers("Authorization", "bearer secret")))
        .isTrue();
    assertThat(gate.allows(ELSEWHERE, "POST", path, headers("X-Svigrum-Proxy-Token", "secret")))
        .isTrue();
    assertThat(gate.allows(ELSEWHERE, "GET", "/health", headers())).isTrue();
    assertThat(gate.allows(ELSEWHERE, "POST", "/health", headers())).isFalse();
  }

  @Test
  void this_machine_needs_no_token_unless_a_web_page_borrows_its_address() {
    final AccessGate gate = gate("SVIGRUM_PROXY_TOKEN", "secret");
    assertThat(gate.allows(HERE, "GET", "/stats", headers("Host", "localhost:8787"))).isTrue();
    assertThat(gate.allows(HERE, "GET", "/stats", headers("Host", "evil.example"))).isFalse();
    assertThat(AccessGate.isLocal(HERE, headers("Host", "evil.example"))).isFalse();
  }

  @Test
  void only_the_own_token_is_kept_from_the_provider() {
    final AccessGate gate = gate("SVIGRUM_PROXY_TOKEN", "secret");
    assertThat(gate.isOwnCredential("Bearer secret")).isTrue();
    assertThat(gate.isOwnCredential("Bearer sk-1")).isFalse();
    assertThat(gate.isOwnCredential(null)).isFalse();
  }
}
