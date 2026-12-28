package io.github.ghiloufibg.svigrum.kompress;

import io.github.ghiloufibg.svigrum.core.Settings;
import io.github.ghiloufibg.svigrum.core.SvigrumCompressionException;
import io.github.ghiloufibg.svigrum.core.SvigrumConfigException;
import io.github.ghiloufibg.svigrum.transforms.ContentType;
import io.github.ghiloufibg.svigrum.transforms.Models;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.function.Supplier;
import java.util.stream.Stream;

/** Sets the models up as the settings ask for. */
public final class LocalModels {
  private static final System.Logger LOG = System.getLogger(LocalModels.class.getName());
  private static final String PACKAGES = "https://files.pythonhosted.org";
  private static final List<Path> SYSTEM_FOLDERS =
      Stream.of(
              "/usr/lib",
              "/usr/lib64",
              "/usr/local/lib",
              "/usr/lib/x86_64-linux-gnu",
              "/usr/lib/aarch64-linux-gnu",
              "/opt/homebrew/lib")
          .map(Path::of)
          .toList();

  private final Settings settings;
  private final ModelStore store;
  private final URI packages;
  private OnnxRuntime runtime;

  private LocalModels(final Settings settings, final Supplier<HttpClient> client) {
    this.settings = settings;
    store = new ModelStore(settings.home().resolve("models"), isOffline(settings), client);
    packages = URI.create(settings.get("PACKAGES_URL").orElse(PACKAGES));
  }

  /**
   * Nothing is loaded or downloaded before it is needed.
   *
   * @param client makes the client for downloads, which must follow redirects
   */
  public static Models open(final Settings settings, final Supplier<HttpClient> client) {
    return new LocalModels(settings, client).models();
  }

  private Models models() {
    return new Models(
        Models.NONE.prose(), usesMagika(settings) ? new Kinds() : Models.NONE.kinds());
  }

  private final class Kinds implements Models.KindModel {
    private final Lazy<Magika> model =
        new Lazy<>("Content detection with Magika", LocalModels.this::magika);

    @Override
    public Optional<ContentType> kind(final String text) {
      try {
        return model.get().map(magika -> magika.kind(text));
      } catch (final SvigrumCompressionException e) {
        LOG.log(System.Logger.Level.DEBUG, "Magika failed: {0}", e.getMessage());
        return Optional.empty();
      }
    }

    @Override
    public void close() {
      model.close();
    }
  }

  private Magika magika() {
    final Path model = store.get(ModelFile.magika(packages));
    return new Magika(runtime().open(model, 1));
  }

  static boolean usesMagika(final Settings settings) {
    return switch (settings.get("DETECT_BACKEND").orElse("").strip().toLowerCase(Locale.ROOT)) {
      case "rust", "magika" -> true;
      case "python", "regex" -> false;
      default -> !System.getProperty("os.name").startsWith("Windows");
    };
  }

  static boolean isOffline(final Settings settings) {
    return settings.isOn("OFFLINE")
        || Settings.isTrue(settings.environment("HF_HUB_OFFLINE").orElse(""));
  }

  private synchronized OnnxRuntime runtime() {
    if (runtime == null) {
      runtime = OnnxRuntime.load(library());
    }
    return runtime;
  }

  private Path library() {
    final Optional<Path> chosen = settings.environment("ORT_DYLIB_PATH").map(Path::of);
    if (chosen.isPresent()) {
      return chosen
          .filter(Files::isRegularFile)
          .orElseThrow(
              () -> new SvigrumConfigException("ORT_DYLIB_PATH names no file: " + chosen.get()));
    }
    if ("system".equalsIgnoreCase(settings.environment("ORT_STRATEGY").orElse(""))) {
      final String name = System.mapLibraryName("onnxruntime");
      return SYSTEM_FOLDERS.stream()
          .map(folder -> folder.resolve(name))
          .filter(Files::isRegularFile)
          .findFirst()
          .orElseThrow(() -> new SvigrumCompressionException("No " + name + " on this system"));
    }
    final String os = System.getProperty("os.name");
    final String arch = System.getProperty("os.arch");
    return store.get(
        ModelFile.runtime(packages, os, arch)
            .orElseThrow(
                () ->
                    new SvigrumCompressionException(
                        "ONNX Runtime is not published for "
                            + os
                            + " on "
                            + arch
                            + "; set ORT_DYLIB_PATH to use your own")));
  }
}
