package io.github.ghiloufibg.svigrum.proxy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;
import io.github.ghiloufibg.svigrum.core.Settings;
import io.github.ghiloufibg.svigrum.core.SvigrumUpstreamException;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpRequest;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Uses a root certificate like those of companies that inspect TLS connections. */
class TlsTrustTest {
  private static final String PASSWORD = "changeit";

  @TempDir private static Path folder;
  private static HttpsServer server;

  @BeforeAll
  static void startServer() throws Exception {
    // Such roots often do not mark their constraints as critical, which some libraries refuse.
    keytool("-genkeypair", "-alias", "root", "-dname", "CN=Company", "-ext", "bc=ca:true");
    keytool("-exportcert", "-rfc", "-alias", "root", "-file", "root.pem");
    keytool("-genkeypair", "-alias", "server", "-dname", "CN=localhost");
    keytool("-certreq", "-alias", "server", "-file", "server.csr");
    keytool(
        "-gencert",
        "-alias",
        "root",
        "-infile",
        "server.csr",
        "-outfile",
        "server.pem",
        "-ext",
        "san=dns:localhost");
    keytool("-importcert", "-noprompt", "-alias", "server", "-file", "server.pem");
    final KeyStore keys = KeyStore.getInstance("PKCS12");
    try (InputStream file = Files.newInputStream(folder.resolve("keys.p12"))) {
      keys.load(file, PASSWORD.toCharArray());
    }
    keys.deleteEntry("root");
    final KeyManagerFactory managers =
        KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
    managers.init(keys, PASSWORD.toCharArray());
    final SSLContext context = SSLContext.getInstance("TLS");
    context.init(managers.getKeyManagers(), null, null);
    server = HttpsServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
    server.setHttpsConfigurator(new HttpsConfigurator(context));
    server.createContext(
        "/",
        exchange -> {
          exchange.sendResponseHeaders(204, -1);
          exchange.close();
        });
    server.start();
  }

  @AfterAll
  static void stopServer() {
    server.stop(0);
  }

  private static void keytool(final String... arguments) throws IOException, InterruptedException {
    final List<String> command = new ArrayList<>();
    command.add(Path.of(System.getProperty("java.home"), "bin", "keytool").toString());
    command.addAll(List.of(arguments));
    command.addAll(List.of("-keystore", "keys.p12", "-storepass", PASSWORD));
    if (arguments[0].equals("-genkeypair")) {
      command.addAll(List.of("-keyalg", "RSA"));
    }
    final Process process =
        new ProcessBuilder(command)
            .directory(folder.toFile())
            .redirectErrorStream(true)
            .redirectOutput(folder.resolve("keytool.log").toFile())
            .start();
    assertThat(process.waitFor()).as(() -> read(folder.resolve("keytool.log"))).isZero();
  }

  private static String read(final Path file) {
    try {
      return Files.readString(file);
    } catch (final IOException e) {
      return e.toString();
    }
  }

  private static int call(final Map<String, String> settings, final String host) {
    try (UpstreamClient client = new UpstreamClient(Settings.of(settings), Duration.ofSeconds(5))) {
      return client
          .send(
              HttpRequest.newBuilder(
                      URI.create("https://" + host + ":" + server.getAddress().getPort() + "/"))
                  .build())
          .statusCode();
    }
  }

  private static Map<String, String> withBundle() {
    return Map.of("SVIGRUM_CA_BUNDLE", folder.resolve("root.pem").toString());
  }

  @Test
  void a_company_root_is_trusted_once_it_is_named() {
    assertThat(call(withBundle(), "localhost")).isEqualTo(204);
  }

  @Test
  void a_certificate_for_another_name_is_refused() {
    assertThatThrownBy(() -> call(withBundle(), "127.0.0.1"))
        .isInstanceOf(SvigrumUpstreamException.class);
  }

  /** Headroom's switch only relaxes a check that Java does not make. */
  @Test
  void unknown_certificates_are_refused_whatever_the_settings() {
    for (final String value : new String[] {"1", "0"}) {
      assertThatThrownBy(() -> call(Map.of("HEADROOM_TLS_STRICT", value), "localhost"))
          .isInstanceOf(SvigrumUpstreamException.class);
    }
  }
}
