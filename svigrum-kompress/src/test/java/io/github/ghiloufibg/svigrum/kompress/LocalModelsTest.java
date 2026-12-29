package io.github.ghiloufibg.svigrum.kompress;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.ghiloufibg.svigrum.core.Settings;
import io.github.ghiloufibg.svigrum.core.SvigrumCompressionException;
import io.github.ghiloufibg.svigrum.transforms.Models;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class LocalModelsTest {
  @TempDir private Path folder;

  @Test
  void the_detector_depends_on_the_system_and_can_be_chosen() {
    final boolean isWindows = System.getProperty("os.name").startsWith("Windows");
    assertThat(LocalModels.usesMagika(Settings.of(Map.of()))).isEqualTo(!isWindows);
    for (final String name : new String[] {"magika", "rust", " RUST "}) {
      assertThat(LocalModels.usesMagika(Settings.of(Map.of("HEADROOM_DETECT_BACKEND", name))))
          .isTrue();
    }
    assertThat(LocalModels.usesMagika(Settings.of(Map.of("SVIGRUM_DETECT_BACKEND", "regex"))))
        .isFalse();
  }

  @Test
  void nothing_is_downloaded_from_a_public_host_unless_it_is_allowed() {
    final URI packages = URI.create("https://files.pythonhosted.org/packages/a.whl");
    final URI models = URI.create("https://huggingface.co/org/model/resolve/main/m.onnx");
    final URI mirror = URI.create("https://mirror.internal.example/m.onnx");

    final var byDefault = LocalModels.mayDownload(Settings.of(Map.of()));
    assertThat(byDefault.test(packages)).isFalse();
    assertThat(byDefault.test(models)).isFalse();
    assertThat(byDefault.test(mirror)).isTrue();

    final var allowed =
        LocalModels.mayDownload(Settings.of(Map.of("SVIGRUM_ALLOW_PUBLIC_DOWNLOADS", "1")));
    assertThat(allowed.test(packages)).isTrue();
    assertThat(allowed.test(models)).isTrue();

    final var offline =
        LocalModels.mayDownload(
            Settings.of(Map.of("SVIGRUM_ALLOW_PUBLIC_DOWNLOADS", "1", "SVIGRUM_OFFLINE", "1")));
    assertThat(offline.test(mirror)).isFalse();
    assertThat(offline.test(packages)).isFalse();
  }

  @Test
  void the_files_that_a_closed_network_has_to_bring_are_listed() throws Exception {
    final Map<String, String> home = Map.of("SVIGRUM_HOME", folder.toString());

    final var rules = new HashMap<>(home);
    rules.put("SVIGRUM_DETECT_BACKEND", "regex");
    assertThat(LocalModels.needs(Settings.of(rules))).isEmpty();

    final var magika = new HashMap<>(home);
    magika.put("SVIGRUM_DETECT_BACKEND", "magika");
    magika.put("ORT_DYLIB_PATH", folder.resolve("libonnxruntime").toString());
    final var needs = LocalModels.needs(Settings.of(magika));
    assertThat(needs).hasSize(1);
    assertThat(needs.getFirst().isInstalled()).isFalse();
    assertThat(needs.getFirst().path().toString()).startsWith(folder.resolve("models").toString());
    assertThat(needs.getFirst().sha256()).hasSize(64);
    assertThat(needs.getFirst().source()).hasHost("files.pythonhosted.org");

    final var kompress = new HashMap<>(rules);
    kompress.put("SVIGRUM_KOMPRESS", "1");
    assertThat(LocalModels.needs(Settings.of(kompress)))
        .extracting(need -> need.source().getHost())
        .containsOnly("huggingface.co")
        .hasSize(2);
  }

  @Test
  void downloads_can_be_switched_off() {
    assertThat(LocalModels.isOffline(Settings.of(Map.of()))).isFalse();
    assertThat(LocalModels.isOffline(Settings.of(Map.of("SVIGRUM_OFFLINE", "1")))).isTrue();
    assertThat(LocalModels.isOffline(Settings.of(Map.of("HF_HUB_OFFLINE", "TRUE")))).isTrue();
  }

  @Test
  void the_runtime_fits_the_system() {
    final URI mirror = URI.create("https://mirror.example/");
    assertThat(ModelFile.runtime(mirror, "Windows 11", "amd64").orElseThrow().name())
        .endsWith("onnxruntime.dll");
    assertThat(ModelFile.runtime(mirror, "Mac OS X", "aarch64").orElseThrow().source())
        .hasHost("mirror.example")
        .asString()
        .endsWith("arm64.whl");
    assertThat(ModelFile.runtime(mirror, "Linux", "x86_64")).isPresent();
    assertThat(ModelFile.runtime(mirror, "Mac OS X", "x86_64")).isEmpty();
  }

  @Test
  void a_library_that_is_none_is_refused() throws Exception {
    final Path fake = Files.writeString(folder.resolve("library"), "not a library");
    assertThatThrownBy(() -> OnnxRuntime.load(fake))
        .isInstanceOf(SvigrumCompressionException.class)
        .hasMessageContaining("library");
  }

  @Test
  void a_model_that_cannot_be_loaded_is_tried_once_and_does_no_harm() throws Exception {
    final AtomicInteger attempts = new AtomicInteger();
    final Settings settings =
        Settings.of(
            Map.of(
                "SVIGRUM_ALLOW_PUBLIC_DOWNLOADS",
                "1",
                "SVIGRUM_HOME",
                folder.toString(),
                "SVIGRUM_DETECT_BACKEND",
                "magika",
                "SVIGRUM_KOMPRESS",
                "1"));
    try (Models models =
        LocalModels.open(
            settings,
            () -> {
              attempts.incrementAndGet();
              throw new SvigrumCompressionException("no network");
            })) {
      assertThat(attempts).hasValue(0);
      for (int i = 0; i < 100; i++) {
        assertThat(models.kinds().kind("text")).isEmpty();
        assertThat(models.prose().compress("a word ".repeat(50), "", "")).isEmpty();
        Thread.sleep(5);
      }
    }
    assertThat(attempts).hasValue(2);
  }

  @Test
  void kompress_is_only_loaded_if_switched_on_and_for_long_texts() throws Exception {
    assertThat(downloads(Map.of(), "a word ".repeat(50), false)).isZero();
    assertThat(downloads(Map.of("SVIGRUM_KOMPRESS", "0"), "a word ".repeat(50), false)).isZero();
    assertThat(downloads(Map.of("SVIGRUM_KOMPRESS", "1"), "a few words", false)).isZero();
    assertThat(downloads(Map.of("SVIGRUM_KOMPRESS", "1"), "a word ".repeat(50), true)).isPositive();
  }

  private int downloads(
      final Map<String, String> switches, final String text, final boolean expectsLoading)
      throws Exception {
    final AtomicInteger attempts = new AtomicInteger();
    final Map<String, String> settings = new HashMap<>(switches);
    settings.put("SVIGRUM_HOME", folder.toString());
    settings.put("SVIGRUM_ALLOW_PUBLIC_DOWNLOADS", "1");
    try (Models models =
        LocalModels.open(
            Settings.of(settings),
            () -> {
              attempts.incrementAndGet();
              throw new SvigrumCompressionException("no network");
            })) {
      assertThat(models.prose().compress(text, "", "")).isEmpty();
      // Loading starts in the background: wait for it when it is expected, and long enough to
      // have seen it when it is not.
      final long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
      while (expectsLoading && attempts.get() == 0 && System.nanoTime() < deadline) {
        Thread.sleep(20);
      }
      Thread.sleep(expectsLoading ? 0 : 300);
    }
    return attempts.get();
  }

  @Test
  void the_model_can_come_from_a_mirror() {
    assertThat(ModelFile.kompress(URI.create("https://mirror.example/hf/")).source())
        .asString()
        .startsWith("https://mirror.example/hf/chopratejas/kompress-v2-base/resolve/b1563631");
  }

  @Test
  void loading_happens_in_the_background() throws Exception {
    final CountDownLatch gate = new CountDownLatch(1);
    try (Lazy<HttpClient> lazy =
        new Lazy<>(
            "test",
            () -> {
              try {
                gate.await();
              } catch (final InterruptedException e) {
                throw new IllegalStateException(e);
              }
              return HttpClient.newHttpClient();
            })) {
      assertThat(lazy.get()).isEmpty();
      gate.countDown();
      while (lazy.get().isEmpty()) {
        Thread.sleep(1);
      }
      assertThat(lazy.get()).isPresent();
    }
  }
}
