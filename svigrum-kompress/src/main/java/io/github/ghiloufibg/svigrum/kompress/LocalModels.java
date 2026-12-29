package io.github.ghiloufibg.svigrum.kompress;

import io.github.ghiloufibg.svigrum.compressors.Crushed;
import io.github.ghiloufibg.svigrum.core.Settings;
import io.github.ghiloufibg.svigrum.core.SvigrumCompressionException;
import io.github.ghiloufibg.svigrum.core.SvigrumConfigException;
import io.github.ghiloufibg.svigrum.memory.Embedder;
import io.github.ghiloufibg.svigrum.transforms.ContentType;
import io.github.ghiloufibg.svigrum.transforms.Models;
import io.github.ghiloufibg.svigrum.transforms.ProseCompressor;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.stream.Stream;

/** Sets the models up as the settings ask for. */
public final class LocalModels {
  private static final System.Logger LOG = System.getLogger(LocalModels.class.getName());
  private static final String PACKAGES = "https://files.pythonhosted.org";
  private static final String MODELS = "https://huggingface.co";
  private static final Set<String> PUBLIC_HOSTS =
      Set.of(URI.create(PACKAGES).getHost(), URI.create(MODELS).getHost());
  private static final Duration MAX_TIME = Duration.ofSeconds(15);
  private static final int MAX_FAILURES = 3;

  /**
   * The same on every machine, because the split of the work between threads can change the last
   * digits of a result, and so which words are kept. Fewer cores than this only share the work.
   */
  private static final int KOMPRESS_THREADS = 4;

  /** More threads hardly make this small model faster. */
  private static final int DETECTION_THREADS = 4;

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
  private final URI models;
  private OnnxRuntime runtime;

  private LocalModels(final Settings settings, final Supplier<HttpClient> client) {
    this.settings = settings;
    store = new ModelStore(settings.home().resolve("models"), mayDownload(settings), client);
    packages = URI.create(settings.get("PACKAGES_URL").orElse(PACKAGES));
    models = URI.create(settings.environment("HF_ENDPOINT").orElse(MODELS));
  }

  /**
   * Nothing is loaded or downloaded before it is needed.
   *
   * @param client makes the client for downloads, which must follow redirects
   */
  public static Models open(final Settings settings, final Supplier<HttpClient> client) {
    return new LocalModels(settings, client).models();
  }

  /**
   * A file that the settings need, with where it has to be and where it can be had. When {@code
   * entry} is present, the source is a zip archive, and the file is that entry inside it, which is
   * what the size and checksum are about.
   */
  public record Need(
      String purpose,
      Path path,
      URI source,
      Optional<String> entry,
      long size,
      String sha256,
      boolean isInstalled) {}

  /**
   * The files that the settings need, and whether each is there. A network without access to the
   * public hosts can fetch them elsewhere and put them where {@link Need#path()} says.
   */
  public static List<Need> needs(final Settings settings) {
    final LocalModels models =
        new LocalModels(
            settings,
            () -> {
              throw new SvigrumCompressionException("Nothing is downloaded to list the files");
            });
    final List<ModelFile> files = new ArrayList<>();
    final List<String> purposes = new ArrayList<>();
    if (usesMagika(settings)) {
      if (settings.environment("ORT_DYLIB_PATH").isEmpty()
          && !"system".equalsIgnoreCase(settings.environment("ORT_STRATEGY").orElse(""))) {
        ModelFile.runtime(
                models.packages, System.getProperty("os.name"), System.getProperty("os.arch"))
            .ifPresent(
                file -> {
                  files.add(file);
                  purposes.add("ONNX Runtime");
                });
      }
      files.add(ModelFile.magika(models.packages));
      purposes.add("Magika, which recognizes the kind of content");
    }
    if (settings.isOn("KOMPRESS")) {
      files.add(ModelFile.kompress(models.models));
      purposes.add("Kompress, which shortens prose");
      files.add(ModelFile.kompressTokenizer(models.models));
      purposes.add("The tokenizer of Kompress");
    }
    final List<Need> needs = new ArrayList<>();
    for (int i = 0; i < files.size(); i++) {
      final ModelFile file = files.get(i);
      needs.add(
          new Need(
              purposes.get(i),
              models.store.path(file),
              file.source(),
              file.entry(),
              file.size(),
              file.sha256(),
              models.store.has(file)));
    }
    return List.copyOf(needs);
  }

  /** The model that finds memories by their meaning. */
  public static Embedder embedder(final Settings settings, final Supplier<HttpClient> client) {
    return new LocalModels(settings, client).new Meanings();
  }

  private final class Meanings implements Embedder {
    private final Lazy<SentenceModel> model =
        new Lazy<>("Finding memories by meaning", LocalModels.this::sentenceModel);

    @Override
    public Optional<float[]> embed(final String text) {
      try {
        return model.get().map(loaded -> loaded.embed(text));
      } catch (final SvigrumCompressionException e) {
        LOG.log(System.Logger.Level.DEBUG, "The sentence model failed: {0}", e.getMessage());
        return Optional.empty();
      }
    }

    @Override
    public void close() {
      model.close();
    }
  }

  private SentenceModel sentenceModel() {
    final BertTokenizer tokenizer =
        BertTokenizer.read(store.get(ModelFile.sentencesTokenizer(models)));
    return new SentenceModel(tokenizer, runtime().open(store.get(ModelFile.sentences(models)), 1));
  }

  private Models models() {
    return new Models(
        settings.isOn("KOMPRESS") ? new Prose() : ProseCompressor.NONE,
        usesMagika(settings) ? new Kinds() : Models.NONE.kinds());
  }

  private final class Prose implements ProseCompressor {
    private final Lazy<Kompress> model =
        new Lazy<>("Text compression with Kompress", LocalModels.this::kompress);
    private final AtomicInteger failures = new AtomicInteger();

    @Override
    public Optional<Crushed> compress(
        final String text, final String context, final String original) {
      return compress(text, original, new TimeBudget(MAX_TIME));
    }

    private Optional<Crushed> compress(
        final String text, final String original, final TimeBudget budget) {
      if (failures.get() >= MAX_FAILURES || Kompress.isShort(text)) {
        return Optional.empty();
      }
      return model
          .get()
          .flatMap(
              kompress ->
                  budget.spend(text.length(), time -> compress(kompress, text, original, time)));
    }

    private Optional<Crushed> compress(
        final Kompress kompress, final String text, final String original, final Duration time) {
      try {
        final Optional<Crushed> result = kompress.compress(text, original, time);
        failures.set(0);
        return result;
      } catch (final SvigrumCompressionException e) {
        if (failures.incrementAndGet() == MAX_FAILURES) {
          LOG.log(
              System.Logger.Level.WARNING, "Kompress is not used any more: {0}", e.getMessage());
        }
        return Optional.empty();
      }
    }

    @Override
    public ProseCompressor forRequest() {
      final TimeBudget budget = new TimeBudget(MAX_TIME);
      return (text, context, original) -> compress(text, original, budget);
    }

    @Override
    public void close() {
      model.close();
    }
  }

  private Kompress kompress() {
    final WordTokenizer tokenizer =
        WordTokenizer.read(store.get(ModelFile.kompressTokenizer(models)));
    final Path model = store.get(ModelFile.kompress(models));
    return new Kompress(tokenizer, new ScoringModel(runtime().open(model, KOMPRESS_THREADS)))
        .probed();
  }

  /** The model of Kompress. */
  private record ScoringModel(OnnxSession session) implements Kompress.Scorer {
    @Override
    public float[] scores(final long... tokens) {
      final long[] mask = new long[tokens.length];
      Arrays.fill(mask, 1);
      return session.run(
          Map.of(
              "input_ids", new OnnxSession.Longs(tokens, 1, tokens.length),
              "attention_mask", new OnnxSession.Longs(mask, 1, tokens.length)),
          "final_scores");
    }

    @Override
    public void close() {
      session.close();
    }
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
    return new Magika(
        runtime()
            .open(model, Math.min(DETECTION_THREADS, Runtime.getRuntime().availableProcessors())));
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

  /**
   * Where files may be downloaded from. A company must allow the public hosts itself, or name a
   * mirror of its own: the proxy never reaches out to an address that nobody has chosen.
   */
  static Predicate<URI> mayDownload(final Settings settings) {
    if (isOffline(settings)) {
      return source -> false;
    }
    if (settings.isOn("ALLOW_PUBLIC_DOWNLOADS")) {
      return source -> true;
    }
    return source ->
        !PUBLIC_HOSTS.contains(String.valueOf(source.getHost()).toLowerCase(Locale.ROOT));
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
