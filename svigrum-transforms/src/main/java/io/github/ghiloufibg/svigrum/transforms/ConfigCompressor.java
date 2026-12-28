// Ported from Headroom 0.46.0: headroom/transforms/config_compressor.py
// Copyright 2025 Headroom Contributors. Licensed under the Apache License, Version 2.0.
package io.github.ghiloufibg.svigrum.transforms;

import io.github.ghiloufibg.svigrum.compressors.Crushed;
import io.github.ghiloufibg.svigrum.compressors.SmartCrusher;
import io.github.ghiloufibg.svigrum.core.json.JsonWriter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;

/** Shortens TOML, INI and YAML files by leaving out comments and folding what repeats. */
public final class ConfigCompressor {
  private static final Pattern YAML_BLOCK_SCALAR =
      PythonText.regex("(?:^|[ \\t:])[|>][1-9+-]*[ \\t]*(?:#[^\\r\\n]*)?\\r?$", Pattern.MULTILINE);
  private static final Pattern YAML_OPEN_QUOTE =
      PythonText.regex(
          "(?:^|[\\s\\[{,:?])(?:\"(?:[^\"\\\\\\n]++|\\\\.)*+\\\\?|'(?:[^'\\n]++|'')*+)$",
          Pattern.MULTILINE);

  private final SmartCrusher crusher = new SmartCrusher(true, false);
  private final boolean withMarker;

  /** Without a marker, nothing is left out. */
  public ConfigCompressor(final boolean withMarker) {
    this.withMarker = withMarker;
  }

  public Crushed compress(final String content, final String question, final double bias) {
    final Detection detection = ContentDetector.detect(content);
    if (!detection.is(ContentType.STRUCTURED_CONFIG)) {
      return new Crushed(content, Map.of());
    }
    final Optional<Crushed> table =
        withMarker && detection.format() == Detection.Format.TOML && content.contains("[[")
            ? asTable(content, question, bias)
            : Optional.empty();
    final Crushed folded = folded(content, detection.format());
    if (table.isPresent()
        && PythonText.length(table.get().text()) < PythonText.length(folded.text())) {
      return table.get();
    }
    return PythonText.length(folded.text()) < PythonText.length(content)
        ? folded
        : new Crushed(content, Map.of());
  }

  private Optional<Crushed> asTable(
      final String content, final String question, final double bias) {
    return Toml.read(content)
        .map(JsonWriter.SPACED::write)
        .flatMap(
            json -> {
              final Crushed crushed = crusher.crush(json, question, bias);
              if (crushed.text().equals(json)) {
                return Optional.empty();
              }
              final String key = OriginalKey.of(content);
              final Map<String, String> originals = new HashMap<>(crushed.originals());
              originals.put(key, content);
              final String text =
                  crushed.text()
                      + "\n[config folded to schema. Retrieve original: hash="
                      + key
                      + "]";
              return PythonText.length(text) < PythonText.length(content)
                  ? Optional.of(new Crushed(text, originals))
                  : Optional.empty();
            });
  }

  private Crushed folded(final String content, final Detection.Format format) {
    final Rows rows = Rows.of(content);
    final List<String> kept = new ArrayList<>();
    for (final String row : rows.rows()) {
      if (!isComment(row, format)) {
        kept.add(row);
      }
    }
    final int leftOut = rows.rows().size() - kept.size();
    final String stripped = new Rows(kept, rows.endsLine()).join();
    if (!withMarker || leftOut == 0 || !mayDropLines(content, stripped, format)) {
      return new Crushed(LosslessFolds.fold(content, LosslessFolds.Kind.CONFIG), Map.of());
    }
    final String key = OriginalKey.of(content);
    final String text =
        stripped
            + (stripped.endsWith("\n") ? "" : "\n")
            + "["
            + leftOut
            + " comment/blank lines elided. Retrieve original: hash="
            + key
            + "]";
    return new Crushed(LosslessFolds.fold(text, LosslessFolds.Kind.CONFIG), Map.of(key, content));
  }

  private static boolean isComment(final String row, final Detection.Format format) {
    return format == Detection.Format.INI
        ? row.startsWith("#") || row.startsWith(";")
        : PythonText.isBlank(row) || PythonText.stripStart(row).startsWith("#");
  }

  /** Whether no line can be part of a text that spans several lines. */
  private static boolean mayDropLines(
      final String content, final String stripped, final Detection.Format format) {
    return switch (format) {
      case YAML ->
          !YAML_BLOCK_SCALAR.matcher(content).find() && !YAML_OPEN_QUOTE.matcher(stripped).find();
      case TOML -> !content.contains("\"\"\"") && !content.contains("'''");
      default -> true;
    };
  }
}
