package io.github.ghiloufibg.svigrum.kompress;

import io.github.ghiloufibg.svigrum.core.SvigrumCompressionException;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

/**
 * Runs the Magika model on a fixed input and compares the scores with those of the Python runtime.
 * CI also compiles it to a native executable, to prove that ONNX Runtime works there.
 */
final class OnnxProbe {
  private static final int INPUT_SIZE = 2048;
  private static final int LABELS = 214;
  private static final Map<Integer, Float> EXPECTED =
      Map.of(0, 7.061956e-05f, 100, 3.4151864e-05f, LABELS - 1, 0.0025330596f);
  private static final float TOLERANCE = 1e-3f;

  private OnnxProbe() {}

  public static void main(final String[] arguments) throws IOException {
    check(Path.of(arguments[0]), Path.of(arguments[1]));
    System.out.println("ONNX Runtime matches the reference");
  }

  static void check(final Path library, final Path model) throws IOException {
    final int[] input = new int[INPUT_SIZE];
    for (int i = 0; i < INPUT_SIZE; i++) {
      input[i] = i * 7 % 257;
    }
    final OnnxSession.Tensor tensor = new OnnxSession.Ints(input, 1, INPUT_SIZE);
    try (OnnxSession session = OnnxRuntime.load(library).open(Files.readAllBytes(model), 1)) {
      final float[] scores = session.run(Map.of("bytes", tensor), "target_label");
      require(scores.length == LABELS, "label count " + scores.length);
      EXPECTED.forEach(
          (index, expected) ->
              require(
                  Math.abs(scores[index] - expected) <= expected * TOLERANCE,
                  "score " + index + " is " + scores[index] + ", expected " + expected));
      requireRefusal(session, tensor);
    }
  }

  private static void requireRefusal(final OnnxSession session, final OnnxSession.Tensor tensor) {
    try {
      session.run(Map.of("unknown", tensor), "target_label");
    } catch (final SvigrumCompressionException e) {
      require(e.getMessage().contains("unknown"), e.getMessage());
      return;
    }
    throw new IllegalStateException("An unknown input name was accepted");
  }

  private static void require(final boolean condition, final String message) {
    if (!condition) {
      throw new IllegalStateException(message);
    }
  }
}
