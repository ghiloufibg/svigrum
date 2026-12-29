// Ported from Headroom 0.46.0: headroom/pricing/litellm_model_resolution.py,
// headroom/pricing/counterfactual.py
// Copyright 2025 Headroom Contributors. Licensed under the Apache License, Version 2.0.
package io.github.ghiloufibg.svigrum.metrics;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/** The providers' list prices, which are part of the program. */
final class Prices {
  private static final int LAST_FIELD = 13;
  private static final double MILLION = 1e6;
  private static final Pattern VERSION = Pattern.compile("[-@](?:\\d{8}|\\d{4}-\\d{2}-\\d{2})$");
  private static final String SONNET = "claude-sonnet-4-5";
  private static final Map<String, String> RETIRED =
      Map.of("claude-3-5-sonnet", SONNET, "claude-3-sonnet", SONNET);

  /** Dollars per token. */
  record Rates(double input, double read, double write, double longWrite, double output) {}

  /**
   * @param minCached the smallest prompt that the provider caches
   * @param isLong from which size on the higher prices apply to the whole prompt
   */
  record Model(int minCached, Rates usual, int isLong, Rates high) {
    Rates rates(final double input) {
      return input > isLong ? high : usual;
    }
  }

  private static final Map<String, Model> MODELS = load();

  private Prices() {}

  static Optional<Model> of(final String model) {
    final String name = model.substring(model.lastIndexOf('/') + 1).toLowerCase(Locale.ROOT);
    final String undated = VERSION.matcher(name).replaceFirst("");
    return Stream.of(name, undated, undated.replace('.', '-'), RETIRED.getOrDefault(undated, ""))
        .map(MODELS::get)
        .filter(found -> found != null)
        .findFirst();
  }

  private static Map<String, Model> load() {
    final Map<String, Model> models = new HashMap<>();
    try (InputStream source = Prices.class.getResourceAsStream("prices.tsv")) {
      new String(source.readAllBytes(), StandardCharsets.UTF_8)
          .lines()
          .filter(line -> !line.startsWith("#"))
          .map(line -> List.of(line.split("\t", -1)))
          .forEach(row -> models.put(row.getFirst(), model(row)));
    } catch (final IOException e) {
      throw new UncheckedIOException(e);
    }
    return Map.copyOf(models);
  }

  private static Model model(final List<String> row) {
    final Rates usual = rates(row.subList(2, 7), null);
    final boolean hasHigh = !row.get(7).isEmpty();
    return new Model(
        Integer.parseInt(row.get(1)),
        usual,
        hasHigh ? Integer.parseInt(row.get(7)) : Integer.MAX_VALUE,
        hasHigh ? rates(row.subList(8, LAST_FIELD), usual) : usual);
  }

  /** What is missing among the high prices costs as much as usual. */
  private static Rates rates(final List<String> row, final Rates usual) {
    final double input = price(row.get(0), usual == null ? 0 : usual.input());
    final double read = price(row.get(1), usual == null ? input : usual.read());
    final double write = price(row.get(2), usual == null ? input : usual.write());
    // Where writing costs extra, keeping it for an hour costs twice the input.
    final double longWrite = price(row.get(3), write > input ? 2 * input : write);
    return new Rates(
        input, read, write, longWrite, price(row.get(4), usual == null ? 0 : usual.output()));
  }

  private static double price(final String text, final double missing) {
    return text.isEmpty() ? missing : Double.parseDouble(text) / MILLION;
  }
}
