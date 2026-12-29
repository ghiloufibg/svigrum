package io.github.ghiloufibg.svigrum.kompress;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.HttpServer;
import io.github.ghiloufibg.svigrum.core.SvigrumCompressionException;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ModelStoreTest {
  private static final String CONTENT = "the model";

  @TempDir private Path folder;
  private final HttpClient client = HttpClient.newHttpClient();
  private final AtomicInteger downloads = new AtomicInteger();
  private HttpServer server;
  private byte[] served = CONTENT.getBytes(UTF_8);
  private int status = 200;

  @BeforeEach
  void startServer() throws IOException {
    server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
    server.createContext(
        "/",
        exchange -> {
          downloads.incrementAndGet();
          exchange.sendResponseHeaders(status, served.length);
          exchange.getResponseBody().write(served);
          exchange.close();
        });
    server.start();
  }

  @AfterEach
  void stopServer() {
    server.stop(0);
  }

  private ModelStore store(final boolean isOffline) {
    return new ModelStore(folder, source -> !isOffline, () -> client);
  }

  private ModelFile file(final Optional<String> entry) throws Exception {
    final byte[] sum = MessageDigest.getInstance("SHA-256").digest(CONTENT.getBytes(UTF_8));
    return new ModelFile(
        "a/model.onnx",
        URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/file"),
        entry,
        HexFormat.of().formatHex(sum),
        CONTENT.length());
  }

  @Test
  void a_file_is_downloaded_once() throws Exception {
    final Path path = store(false).get(file(Optional.empty()));
    assertThat(path).hasContent(CONTENT);
    assertThat(store(false).get(file(Optional.empty()))).isEqualTo(path);
    assertThat(store(true).get(file(Optional.empty()))).isEqualTo(path);
    assertThat(downloads).hasValue(1);
    assertThat(path.getParent()).isDirectoryNotContaining(other -> !other.equals(path));
  }

  @Test
  void a_file_is_taken_out_of_its_archive() throws Exception {
    final ByteArrayOutputStream archive = new ByteArrayOutputStream();
    try (ZipOutputStream zip = new ZipOutputStream(archive)) {
      zip.putNextEntry(new ZipEntry("../evil"));
      zip.write(1);
      zip.putNextEntry(new ZipEntry("in/model"));
      zip.write(CONTENT.getBytes(UTF_8));
    }
    served = archive.toByteArray();
    assertThat(store(false).get(file(Optional.of("in/model")))).hasContent(CONTENT);
    assertThat(folder.getParent().resolve("evil")).doesNotExist();
    Files.delete(folder.resolve("a/model.onnx"));
    assertThatThrownBy(() -> store(false).get(file(Optional.of("in/other"))))
        .isInstanceOf(SvigrumCompressionException.class);
  }

  @Test
  void a_damaged_file_is_replaced() throws Exception {
    final Path path = store(false).get(file(Optional.empty()));
    Files.writeString(path, "the modem");
    assertThat(store(false).get(file(Optional.empty()))).hasContent(CONTENT);
    assertThat(downloads).hasValue(2);
  }

  @Test
  void nothing_unexpected_is_kept() throws Exception {
    for (final String wrong : new String[] {"the modem", "much more than expected", ""}) {
      served = wrong.getBytes(UTF_8);
      assertThatThrownBy(() -> store(false).get(file(Optional.empty())))
          .isInstanceOf(SvigrumCompressionException.class);
    }
    status = 404;
    assertThatThrownBy(() -> store(false).get(file(Optional.empty()))).hasMessageContaining("404");
    assertThat(folder.resolve("a")).isEmptyDirectory();
  }

  @Test
  void nothing_is_downloaded_offline() throws Exception {
    assertThatThrownBy(() -> store(true).get(file(Optional.empty())))
        .isInstanceOf(SvigrumCompressionException.class)
        .hasMessageContaining("missing");
    assertThat(downloads).hasValue(0);
  }
}
