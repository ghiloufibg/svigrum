// Ported from Headroom 0.46.0: headroom/transforms/content_router.py
// Copyright 2025 Headroom Contributors. Licensed under the Apache License, Version 2.0.
package io.github.ghiloufibg.svigrum.transforms;

import io.github.ghiloufibg.svigrum.core.SvigrumWireFormatException;
import io.github.ghiloufibg.svigrum.core.json.JsonReader;
import io.github.ghiloufibg.svigrum.core.json.JsonWriter;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;

/** Decides for the texts of one request whether their compression is worth using. */
final class TextRouter {
  private static final int MIN_FOLD_LENGTH = 200;
  private static final int MAX_ERROR_LENGTH = 8000;

  /** Strategies that summarize without leaving a marker. */
  private static final Set<Strategy> UNMARKED =
      Set.of(Strategy.KOMPRESS, Strategy.TEXT, Strategy.CODE_AWARE, Strategy.HTML);

  private final ContentRouter router;
  private final Map<String, String> originals = new HashMap<>();
  private final Map<String, Integer> steps = new TreeMap<>();

  TextRouter(final ContentRouter router) {
    this.router = router;
  }

  Map<String, String> originals() {
    return Map.copyOf(originals);
  }

  /** How often each step was used, for the statistics. */
  Map<String, Integer> steps() {
    return Map.copyOf(steps);
  }

  void did(final String step) {
    steps.merge(step, 1, Integer::sum);
  }

  boolean hasFold(final String text) {
    return router.hasFold(text);
  }

  /**
   * Whether an output reports a failure that the agent must see in full.
   *
   * @param isMarked whether the agent already marked it as an error
   */
  static boolean isError(final String output, final boolean isMarked) {
    return PythonText.length(output) <= MAX_ERROR_LENGTH
        && (isMarked || ErrorSigns.areStrong(output));
  }

  /** Shortens the output of a search or file tool, without leaving anything out. */
  Optional<String> folded(final String output) {
    if (PythonText.length(output) < MIN_FOLD_LENGTH) {
      return Optional.empty();
    }
    final Optional<String> shorter;
    if (ContentDetector.search(output).isPresent()) {
      shorter = shorter(output, LosslessFolds.fold(output, LosslessFolds.Kind.SEARCH));
    } else if (ContentDetector.log(output).isPresent()) {
      shorter = shorter(output, LosslessFolds.fold(output, LosslessFolds.Kind.LOG));
    } else {
      shorter = compactJson(output).flatMap(text -> shorter(output, text));
    }
    shorter.ifPresent(text -> did("fold"));
    return shorter;
  }

  /** Also writes escaped letters as themselves, which takes fewer tokens. */
  private static Optional<String> compactJson(final String output) {
    final String text = PythonText.strip(output);
    if (!text.startsWith("{") && !text.startsWith("[")) {
      return Optional.empty();
    }
    try {
      return JsonReader.hasDuplicateNames(text)
          ? JsonMinifier.minify(text)
          : Optional.of(JsonWriter.COMPACT.write(JsonReader.read(text)));
    } catch (final SvigrumWireFormatException e) {
      return Optional.empty();
    }
  }

  /** Shortens what a search or listing in a shell printed, without leaving anything out. */
  Optional<String> foldedShellOutput(final ToolCalls.Call call, final String output) {
    if (PythonText.length(output) < MIN_FOLD_LENGTH
        || call.command().isEmpty()
        || !ToolNames.isShell(call.name())) {
      return Optional.empty();
    }
    final Optional<String> search =
        ShellCommands.searches(call.command())
            ? shorter(output, LosslessFolds.fold(output, LosslessFolds.Kind.SEARCH))
            : Optional.empty();
    final Optional<String> shorter =
        search.or(
            () ->
                output.indexOf('\\') >= 0 && ShellCommands.listsFiles(call.command())
                    ? shorter(output, LosslessFolds.foldListing(output))
                    : Optional.empty());
    shorter.ifPresent(text -> did("fold"));
    return shorter;
  }

  private static Optional<String> shorter(final String text, final String candidate) {
    return PythonText.length(candidate) < PythonText.length(text)
        ? Optional.of(candidate)
        : Optional.empty();
  }

  /** Decides whether a compressed text replaces the original. */
  interface Rule {
    boolean accepts(String original, ContentRouter.Routed routed);
  }

  /**
   * Compresses one text.
   *
   * @param isToolOutput whether nothing may be lost that the agent cannot retrieve
   */
  Optional<String> compressed(
      final String text,
      final String question,
      final double bias,
      final boolean isToolOutput,
      final Rule rule) {
    final ContentRouter.Routed routed = router.compress(text, question, bias);
    if (routed.text().equals(text)
        || !rule.accepts(text, routed)
        || (isToolOutput && !routed.isLossless() && losesText(routed))) {
      return Optional.empty();
    }
    originals.putAll(routed.originals());
    did(routed.strategy().id());
    return Optional.of(routed.text());
  }

  private static boolean losesText(final ContentRouter.Routed routed) {
    return !routed.isRecoverable()
        || (UNMARKED.contains(routed.strategy()) && !Markers.isPresent(routed.text()));
  }

  /** Accepts what has fewer tokens; {@code tokens} decides about texts that were only folded. */
  static Rule fewerTokens(final TokenCounter tokens) {
    return (original, routed) ->
        routed.hasFold()
            ? tokens.count(routed.text()) < tokens.count(original)
            : routed.ratio() < 1;
  }

  /** Accepts folds that make the text shorter, and other steps only if there are fewer tokens. */
  static Rule shorterFoldOrFewerTokens() {
    return (original, routed) ->
        (routed.isLossless() && PythonText.length(routed.text()) < PythonText.length(original))
            || routed.ratio() < 1;
  }
}
