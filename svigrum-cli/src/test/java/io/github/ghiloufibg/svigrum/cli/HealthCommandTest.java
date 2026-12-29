package io.github.ghiloufibg.svigrum.cli;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.ghiloufibg.svigrum.core.Settings;
import io.github.ghiloufibg.svigrum.proxy.ProxyConfig;
import io.github.ghiloufibg.svigrum.proxy.ProxyServer;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.util.Map;
import org.junit.jupiter.api.Test;

class HealthCommandTest {
  private static Settings settings(final int port) {
    return Settings.of(
        Map.of(
            "SVIGRUM_PORT", String.valueOf(port),
            "SVIGRUM_STATELESS", "1",
            "SVIGRUM_DETECT_BACKEND", "regex"));
  }

  @Test
  void a_proxy_that_answers_is_healthy() {
    final Settings start = settings(0);
    try (ProxyServer proxy = ProxyServer.start(ProxyConfig.from(start).withPort(0), start)) {
      assertThat(Main.commandLine(settings(proxy.port())).execute("health")).isZero();
    }
  }

  @Test
  void nothing_listening_is_not_healthy() throws IOException {
    final int free;
    try (ServerSocket socket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
      free = socket.getLocalPort();
    }
    assertThat(Main.commandLine(settings(free)).execute("health")).isEqualTo(1);
  }
}
