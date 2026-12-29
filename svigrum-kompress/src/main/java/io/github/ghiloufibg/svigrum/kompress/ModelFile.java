package io.github.ghiloufibg.svigrum.kompress;

import java.net.URI;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * A file that is downloaded on first use.
 *
 * @param name where it is kept, below the models folder
 * @param entry its name in the archive that {@code source} is, or nothing if that is no archive
 * @param size its size in bytes, for messages
 */
record ModelFile(String name, URI source, Optional<String> entry, String sha256, long size) {

  private static final String SENTENCES = "Qdrant/all-MiniLM-L6-v2-onnx";
  private static final String SENTENCES_REVISION = "d13954661f83248295ba75c1ed411eef3b7b936e";

  private record Wheel(
      String os, String arch, String path, String entry, String sha256, long size) {}

  /** ONNX Runtime 1.26.0, the version that the reference pins. */
  private static final List<Wheel> RUNTIMES =
      List.of(
          new Wheel(
              "linux",
              "amd64",
              "3d/26/4d09ddc755a84fc8d5e192991626b0e0680e8f6c5d58f4f1d05c42bc48cf/"
                  + "onnxruntime-1.26.0-cp313-cp313-manylinux_2_27_x86_64.manylinux_2_28_x86_64.whl",
              "libonnxruntime.so.1.26.0",
              "50775d390eb55e7abd9f6d734da103a04f0e5342ef0a76b1c6ec795544439295",
              23_031_768),
          new Wheel(
              "linux",
              "aarch64",
              "e2/64/0492c0b1db04e29b2630c87cfa36f9d6872b1ca8614b90c5cad58fac7d76/"
                  + "onnxruntime-1.26.0-cp313-cp313-manylinux_2_27_aarch64.manylinux_2_28_aarch64.whl",
              "libonnxruntime.so.1.26.0",
              "8cac3d595f13c6c87c7d9b0590083f299bdd654def63960a58c8407b8b112328",
              19_543_040),
          new Wheel(
              "mac",
              "aarch64",
              "cf/a2/c801242685e0ce48a4ca51dfafbb588765e0446397e123be53ba5598f3f5/"
                  + "onnxruntime-1.26.0-cp313-cp313-macosx_14_0_arm64.whl",
              "libonnxruntime.1.26.0.dylib",
              "c7a4a20c70fac71a6a5aaf8241880d73617833ebb163015c7c3caa7323a99fe6",
              28_800_472),
          new Wheel(
              "windows",
              "amd64",
              "77/89/3e52249aa08fa301e217ecba07b5246a8338fa2b401e109326e3fc5be0f9/"
                  + "onnxruntime-1.26.0-cp313-cp313-win_amd64.whl",
              "onnxruntime.dll",
              "dcb8de70be82e7ae6dea71f2b010bb09ec7a19a7a992271d11cb443b1aabb9da",
              16_783_712),
          new Wheel(
              "windows",
              "aarch64",
              "06/b3/c1c8782b14af6797c303de132d6eef26a9fb80dfacd3750ce57911d11c6b/"
                  + "onnxruntime-1.26.0-cp313-cp313-win_arm64.whl",
              "onnxruntime.dll",
              "12a6e7331008d5d3c4188b3223e5ca4d5b3dba524c31bb6c9a863d300b4e3092",
              16_600_376));

  /** ONNX Runtime for a system, if it is published for it. */
  static Optional<ModelFile> runtime(final URI packages, final String osName, final String osArch) {
    final String os = osName.toLowerCase(Locale.ROOT);
    final String arch =
        switch (osArch.toLowerCase(Locale.ROOT)) {
          case "x86_64", "amd64" -> "amd64";
          case "arm64", "aarch64" -> "aarch64";
          default -> "";
        };
    return RUNTIMES.stream()
        .filter(wheel -> os.startsWith(wheel.os()) && arch.equals(wheel.arch()))
        .findFirst()
        .map(
            wheel ->
                new ModelFile(
                    "onnxruntime-1.26.0/" + wheel.entry(),
                    packages.resolve("/packages/" + wheel.path()),
                    Optional.of("onnxruntime/capi/" + wheel.entry()),
                    wheel.sha256(),
                    wheel.size()));
  }

  /** The model of Kompress, with weights of 8 bits. */
  static ModelFile kompress(final URI models) {
    return new ModelFile(
        "kompress-v2-base/kompress-int8-wo.onnx",
        file(
            models,
            "chopratejas/kompress-v2-base",
            "b1563631b35bfdcee37587ad530147497d820d4c",
            "onnx/kompress-int8-wo.onnx"),
        Optional.empty(),
        "c47ddd764dec5cf91fd1f10cf69e5538dd2a49d913828da7f6a993931cc7904f",
        274_049_435);
  }

  static ModelFile kompressTokenizer(final URI models) {
    return new ModelFile(
        "kompress-v2-base/tokenizer.json",
        file(
            models,
            "answerdotai/ModernBERT-base",
            "8949b909ec900327062f0ebf497f51aef5e6f0c8",
            "tokenizer.json"),
        Optional.empty(),
        "9fd55248d51d33976b324fc11592e28071da7d41e0e9401dfb7082e30574b7b1",
        2_132_967);
  }

  /** The model all-MiniLM-L6-v2, which compares the meaning of texts. */
  static ModelFile sentences(final URI models) {
    return new ModelFile(
        "all-MiniLM-L6-v2/model.onnx",
        file(models, SENTENCES, SENTENCES_REVISION, "model.onnx"),
        Optional.empty(),
        "bbd7b466f6d58e646fdc2bd5fd67b2f5e93c0b687011bd4548c420f7bd46f0c5",
        90_387_630);
  }

  static ModelFile sentencesTokenizer(final URI models) {
    return new ModelFile(
        "all-MiniLM-L6-v2/tokenizer.json",
        file(models, SENTENCES, SENTENCES_REVISION, "tokenizer.json"),
        Optional.empty(),
        "851ca67100d372ca3ae031a6abd168f53489eebfd7d89523f35c5c9b4d372c3c",
        711_649);
  }

  private static URI file(
      final URI models, final String repository, final String revision, final String path) {
    final String base = models.toString().replaceFirst("/+$", "");
    return URI.create(base + "/" + repository + "/resolve/" + revision + "/" + path);
  }

  /** Google's model that recognizes kinds of files. */
  static ModelFile magika(final URI packages) {
    return new ModelFile(
        "magika-3.3/model.onnx",
        packages.resolve(
            "/packages/93/eb/24d94db0530029649b266ec3ca8221c07f2754f56046181f13237d2518f5/"
                + "magika-1.0.3-py3-none-any.whl"),
        Optional.of("magika/models/standard_v3_3/model.onnx"),
        "fe2d2eb49c5f88a9e0a6c048e15d6ffdf86235519c2afc535044de433169ec8c",
        3_163_737);
  }
}
