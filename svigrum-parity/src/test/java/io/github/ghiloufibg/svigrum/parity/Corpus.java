package io.github.ghiloufibg.svigrum.parity;

import static java.nio.charset.StandardCharsets.UTF_8;

import io.github.ghiloufibg.svigrum.core.json.Json;
import io.github.ghiloufibg.svigrum.core.json.JsonReader;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BinaryOperator;
import java.util.function.Function;
import java.util.zip.GZIPInputStream;

/** The recorded answers of Headroom, made by {@code generate.py}. */
public final class Corpus {
  private static final Path FOLDER = Path.of(System.getProperty("svigrum.corpus", "corpus"));

  private Corpus() {}

  /** Runs our code on every case and returns the cases whose output differs. */
  public static List<String> differences(final String name, final Function<Json.Obj, Json.Obj> ours)
      throws IOException {
    return roughDifferences(name, (in, expected) -> ours.apply(in));
  }

  /** The same for outputs that may differ a little, which our code gets to see. */
  public static List<String> roughDifferences(
      final String name, final BinaryOperator<Json.Obj> ours) throws IOException {
    final List<String> differences = new ArrayList<>();
    try (BufferedReader reader =
        new BufferedReader(
            new InputStreamReader(
                new GZIPInputStream(Files.newInputStream(FOLDER.resolve(name + ".jsonl.gz"))),
                UTF_8))) {
      int number = 0;
      for (String line = reader.readLine(); line != null; line = reader.readLine()) {
        number++;
        final Json.Obj recorded = JsonReader.readObject(line.getBytes(UTF_8));
        final Json.Obj actual =
            ours.apply((Json.Obj) recorded.get("in"), (Json.Obj) recorded.get("out"));
        if (!recorded.get("out").equals(actual)) {
          differences.add(describe(number, (Json.Obj) recorded.get("out"), actual));
        }
      }
      if (number == 0) {
        differences.add("The corpus is empty");
      }
    }
    return differences;
  }

  private static String describe(final int number, final Json.Obj expected, final Json.Obj actual) {
    final StringBuilder text = new StringBuilder("Case " + number);
    expected
        .members()
        .forEach(
            (key, value) -> {
              final String left = String.valueOf(value);
              final String right = String.valueOf(actual.get(key));
              int same = 0;
              while (same < Math.min(left.length(), right.length())
                  && left.charAt(same) == right.charAt(same)) {
                same++;
              }
              if (!left.equals(right)) {
                text.append("\n  ").append(key).append(" differs at ").append(same);
                text.append("\n    expected: ").append(around(left, same));
                text.append("\n    actual:   ").append(around(right, same));
              }
            });
    return text.toString();
  }

  private static String around(final String text, final int position) {
    final int start = Math.max(0, position - 80);
    return text.substring(start, Math.min(text.length(), position + 120)).replace("\n", "\\n");
  }
}
