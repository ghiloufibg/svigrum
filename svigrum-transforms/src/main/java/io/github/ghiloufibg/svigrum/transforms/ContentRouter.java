// Ported from Headroom 0.46.0: headroom/transforms/content_router.py
// Copyright 2025 Headroom Contributors. Licensed under the Apache License, Version 2.0.
package io.github.ghiloufibg.svigrum.transforms;

import io.github.ghiloufibg.svigrum.compressors.Compressed;
import io.github.ghiloufibg.svigrum.compressors.Crushed;
import io.github.ghiloufibg.svigrum.compressors.DiffCompressor;
import io.github.ghiloufibg.svigrum.compressors.LogCompressor;
import io.github.ghiloufibg.svigrum.compressors.SearchCompressor;
import io.github.ghiloufibg.svigrum.compressors.SmartCrusher;
import io.github.ghiloufibg.svigrum.core.json.Json;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

/** Finds out what a text is and compresses it accordingly. */
public final class ContentRouter {
  private static final double SURE_IT_IS_CODE = 0.8;
  private static final double MIN_EXTRA_SAVINGS = 0.05;
  private static final int MAX_MODEL_TOKENS = 50_000;
  private static final Set<Strategy> NEEDS_MARKER =
      Set.of(Strategy.KOMPRESS, Strategy.TEXT, Strategy.CODE_AWARE, Strategy.HTML);
  private static final Set<Strategy> MAY_BE_DENSE =
      Set.of(
          Strategy.HTML,
          Strategy.LOG,
          Strategy.TEXT,
          Strategy.CODE_AWARE,
          Strategy.SEARCH,
          Strategy.PASSTHROUGH);
  private static final Set<Strategy> NEVER_PROSE =
      Set.of(Strategy.DIFF, Strategy.CODE_AWARE, Strategy.PASSTHROUGH);
  private static final Set<Strategy> HAVE_OWN_FOLD =
      Set.of(Strategy.SEARCH, Strategy.LOG, Strategy.DIFF, Strategy.CONFIG);
  private static final List<LosslessFolds.Kind> FOLDS =
      List.of(
          LosslessFolds.Kind.SEARCH,
          LosslessFolds.Kind.PATHS,
          LosslessFolds.Kind.LOG,
          LosslessFolds.Kind.DIFF,
          LosslessFolds.Kind.TEXT);
  private static final Pattern HTML_DOCUMENT =
      PythonText.regex("^\\s*(?:<!doctype\\s+html|<html[\\s>])", Pattern.CASE_INSENSITIVE);

  private final boolean withMarkers;
  private final Models models;
  private final TokenEstimator tokens;
  private final SmartCrusher crusher;
  private final SearchCompressor search;
  private final LogCompressor log;
  private final DiffCompressor diff;
  private final TableCompressor table = new TableCompressor();
  private final ConfigCompressor config;

  /**
   * @param withMarkers whether the agent can retrieve originals, so that more may be left out
   * @param grouped whether search results are listed by file
   */
  public ContentRouter(
      final boolean withMarkers,
      final boolean grouped,
      final Models models,
      final TokenEstimator tokens) {
    this.withMarkers = withMarkers;
    this.models = models;
    this.tokens = tokens;
    crusher = new SmartCrusher(withMarkers, false);
    search = new SearchCompressor(grouped, withMarkers);
    log = new LogCompressor(withMarkers);
    diff = new DiffCompressor(withMarkers);
    config = new ConfigCompressor(withMarkers);
  }

  /**
   * The result of the router.
   *
   * @param steps what was done, by the reference's names
   * @param originals what the markers in the text stand for; the caller must store them
   * @param isRecoverable false if something was left out without a marker
   */
  public record Routed(
      String text,
      Strategy strategy,
      List<String> steps,
      int tokensBefore,
      int tokensAfter,
      Map<String, String> originals,
      boolean isRecoverable) {

    public double ratio() {
      return tokensBefore == 0 ? 1 : (double) tokensAfter / tokensBefore;
    }

    /** Whether only folds were applied, which can be undone. */
    public boolean isLossless() {
      return !steps.isEmpty() && steps.stream().allMatch(ContentRouter::isFold);
    }

    boolean hasFold() {
      return steps.stream().anyMatch(ContentRouter::isFold);
    }
  }

  private static boolean isFold(final String step) {
    return step.startsWith("lossless_");
  }

  /** Compresses a text; {@code context} is what the agent is looking for. */
  public Routed compress(final String content, final String context, final double bias) {
    if (PythonText.isBlank(content)) {
      return new Routed(content, Strategy.PASSTHROUGH, List.of(), 0, 0, Map.of(), true);
    }
    final Run run = new Run(context, bias);
    final Strategy strategy = strategy(content);
    final Routed routed =
        strategy == Strategy.MIXED ? run.mixed(content) : run.pure(content, strategy);
    return PythonText.isBlank(routed.text())
        ? new Routed(
            content,
            routed.strategy(),
            routed.steps(),
            routed.tokensBefore(),
            routed.tokensAfter(),
            Map.of(),
            true)
        : routed;
  }

  /** Whether a text can be made shorter without leaving anything out. */
  boolean hasFold(final String content) {
    return fold(content, Strategy.PASSTHROUGH).isPresent();
  }

  Detection detect(final String content) {
    return ContentDetector.detectUnwrapped(content, models.kinds());
  }

  private Strategy strategy(final String content) {
    final Detection detection = detect(content);
    final Strategy strategy = Strategy.of(detection.type());
    if (detection.format() == Detection.Format.GIT_STATUS || !MixedContent.isMixed(content)) {
      return strategy;
    }
    return switch (detection.type()) {
      case SOURCE_CODE -> detection.confidence() >= SURE_IT_IS_CODE ? strategy : Strategy.MIXED;
      case HTML ->
          HTML_DOCUMENT.matcher(ContentDetector.withoutEnvelope(content)).lookingAt()
              ? strategy
              : Strategy.MIXED;
      default -> Strategy.MIXED;
    };
  }

  private record Fold(String text, LosslessFolds.Kind kind) {
    String step() {
      return "lossless_" + kind.name().toLowerCase(Locale.ROOT);
    }
  }

  private static Optional<Fold> fold(final String content, final Strategy strategy) {
    final Set<LosslessFolds.Kind> kinds = new LinkedHashSet<>();
    if (HAVE_OWN_FOLD.contains(strategy)) {
      kinds.add(LosslessFolds.Kind.valueOf(strategy.name()));
    }
    kinds.addAll(FOLDS);
    if (strategy != Strategy.DIFF && !looksLikeDiff(content)) {
      kinds.remove(LosslessFolds.Kind.DIFF);
    }
    Fold best = null;
    int length = PythonText.length(content);
    for (final LosslessFolds.Kind kind : kinds) {
      final String folded = LosslessFolds.fold(content, kind);
      if (PythonText.length(folded) < length) {
        best = new Fold(folded, kind);
        length = PythonText.length(folded);
      }
    }
    return Optional.ofNullable(best);
  }

  private static boolean looksLikeDiff(final String content) {
    return content.contains("diff --git ")
        || content.contains("\n@@ ")
        || content.startsWith("@@ ")
        || content.startsWith("--- ");
  }

  private static Strategy executed(final Strategy strategy, final List<String> steps) {
    if (steps.equals(List.of(Strategy.JSON_MINIFIER.id()))) {
      return Strategy.JSON_MINIFIER;
    }
    if (steps.equals(List.of(Strategy.PASSTHROUGH.id()))) {
      return Strategy.PASSTHROUGH;
    }
    if (steps.isEmpty() || !steps.stream().allMatch(ContentRouter::isFold)) {
      return strategy;
    }
    return HAVE_OWN_FOLD.contains(strategy) && steps.equals(List.of("lossless_" + strategy.id()))
        ? strategy
        : Strategy.LOSSLESS;
  }

  /** The compression of one text. */
  private final class Run {
    private static final String EMBEDDED_JSON = "embedded_json";
    private static final String DENSE_LINES = "dense_elide";

    private final String context;
    private final double bias;
    private final Map<String, String> originals = new HashMap<>();

    Run(final String context, final double bias) {
      this.context = context;
      this.bias = bias;
    }

    private record Result(String text, int tokens, List<String> steps, boolean isReversible) {}

    Routed pure(final String content, final Strategy strategy) {
      final Result result = apply(content, strategy, true);
      return new Routed(
          result.text(),
          executed(strategy, result.steps()),
          result.steps(),
          count(content),
          result.tokens(),
          originals,
          (result.isReversible() || !result.steps().contains(EMBEDDED_JSON))
              && !losesText(strategy, result));
    }

    /** Whether something is missing that no marker stands for. */
    private boolean losesText(final Strategy strategy, final Result result) {
      return NEEDS_MARKER.contains(executed(strategy, result.steps()))
          && !Markers.isPresent(result.text());
    }

    Routed mixed(final String content) {
      final ProtectedTags tags = ProtectedTags.of(content);
      final List<MixedContent.Section> sections =
          MixedContent.split(tags.text(), tags.originals().keySet());
      final List<String> out = new ArrayList<>();
      final Set<Strategy> strategies = new LinkedHashSet<>();
      int before = 0;
      int after = 0;
      boolean recoverable = true;
      for (final MixedContent.Section section : sections) {
        final int size = count(section.content());
        before += size;
        if (tags.originals().keySet().stream().anyMatch(section.content()::contains)) {
          after += size;
          strategies.add(Strategy.PASSTHROUGH);
          out.add(section.source());
          continue;
        }
        final Result result = apply(section.content(), Strategy.of(section.type()), true);
        final Strategy strategy = executed(Strategy.of(section.type()), result.steps());
        after += result.tokens();
        strategies.add(strategy);
        recoverable &=
            result.text().equals(section.content())
                || result.isReversible()
                || !(NEEDS_MARKER.contains(strategy) || result.steps().contains(EMBEDDED_JSON));
        out.add(rewrapped(section, result.text()));
      }
      final Strategy strategy =
          sections.isEmpty()
              ? Strategy.PASSTHROUGH
              : strategies.size() == 1 ? strategies.iterator().next() : Strategy.MIXED;
      final String text = sections.isEmpty() ? content : tags.restore(String.join("\n\n", out));
      return new Routed(
          text,
          strategy,
          List.of(),
          before,
          after,
          originals,
          recoverable && (!NEEDS_MARKER.contains(strategy) || Markers.isPresent(text)));
    }

    private static String rewrapped(final MixedContent.Section section, final String text) {
      if (section.isCodeBlock()) {
        return "```" + section.language() + "\n" + text + "\n```";
      }
      return section.type() == ContentType.JSON_ARRAY && text.startsWith("\"")
          ? PythonJson.parse(text)
              .filter(Json.Str.class::isInstance)
              .map(value -> ((Json.Str) value).value())
              .orElse(text)
          : text;
    }

    private Result apply(final String content, final Strategy strategy, final boolean mayHoldJson) {
      if (ContentDetector.gitStatus(ContentDetector.withoutEnvelope(content)).isPresent()) {
        return new Result(content, count(content), List.of(Strategy.TABULAR.id()), true);
      }
      if (mayHoldJson && strategy != Strategy.HTML) {
        final Optional<Result> replaced = embeddedJson(content, List.of());
        if (replaced.isPresent()) {
          return replaced.get();
        }
      }
      final Optional<Fold> fold = fold(content, strategy);
      if (strategy == Strategy.LOG || strategy == Strategy.SEARCH) {
        final Optional<Result> split =
            relevantParts(content, strategy)
                .filter(result -> result.tokens() < count(fold.map(Fold::text).orElse(content)));
        if (split.isPresent()) {
          return split.get();
        }
      }
      if (fold.isPresent()) {
        return folded(content, strategy, fold.get());
      }
      return strategy == Strategy.CODE_AWARE || strategy == Strategy.HTML
          ? withoutCompressor(content, strategy, mayHoldJson)
          : compressed(content, strategy);
    }

    private Optional<Result> embeddedJson(final String content, final List<String> steps) {
      return EmbeddedJson.replace(
              content,
              json -> {
                final Result result = apply(json, Strategy.of(detect(json).type()), false);
                return result.text().equals(json)
                    ? Optional.empty()
                    : Optional.of(
                        new EmbeddedJson.Replacement(result.text(), result.isReversible()));
              },
              ContentRouter.this::count)
          .map(
              replaced ->
                  new Result(
                      replaced.text(),
                      count(replaced.text()),
                      plus(steps, EMBEDDED_JSON),
                      replaced.isReversible()));
    }

    private Result folded(final String content, final Strategy strategy, final Fold fold) {
      if (!NEVER_PROSE.contains(strategy)
          && fold.kind() != LosslessFolds.Kind.DIFF
          && !looksLikeDiff(content)) {
        final String shorter = shortenProse(fold.text());
        if (isWorthIt(shorter, fold.text())) {
          return new Result(
              shorter,
              count(shorter),
              List.of(fold.step(), Strategy.KOMPRESS.id()),
              Markers.isPresent(shorter));
        }
      }
      return new Result(fold.text(), count(fold.text()), List.of(fold.step()), true);
    }

    private boolean isWorthIt(final String shorter, final String text) {
      return count(shorter) <= count(text) * (1 - MIN_EXTRA_SAVINGS)
          && PythonText.length(shorter) < PythonText.length(text);
    }

    /** Folds the parts that matter for the question and shortens the others. */
    private Optional<Result> relevantParts(final String content, final Strategy strategy) {
      if (PythonText.isBlank(context) || splitsJson(content)) {
        return Optional.empty();
      }
      final List<RelevantParts.Part> parts = RelevantParts.split(content, context);
      if (parts.stream().allMatch(RelevantParts.Part::isRelevant)) {
        return Optional.empty();
      }
      final LosslessFolds.Kind kind = LosslessFolds.Kind.valueOf(strategy.name());
      final StringBuilder out = new StringBuilder();
      for (final RelevantParts.Part part : parts) {
        out.append(
            part.isRelevant() ? LosslessFolds.fold(part.text(), kind) : shortenProse(part.text()));
      }
      final String text = out.toString();
      return PythonText.length(text) < PythonText.length(LosslessFolds.fold(content, kind))
          ? Optional.of(
              new Result(
                  text,
                  count(text),
                  List.of(strategy.id(), "relevance_split"),
                  Markers.isPresent(text)))
          : Optional.empty();
    }

    private Result withoutCompressor(
        final String content, final Strategy strategy, final boolean mayHoldJson) {
      if (strategy == Strategy.HTML && mayHoldJson) {
        final Optional<Result> replaced = embeddedJson(content, List.of(strategy.id()));
        if (replaced.isPresent()) {
          return replaced.get();
        }
      }
      return withoutDenseLines(new Result(content, count(content), List.of(strategy.id()), true))
          .orElseGet(
              () ->
                  new Result(
                      content,
                      count(content),
                      List.of(strategy.id(), Strategy.PASSTHROUGH.id()),
                      true));
    }

    private Result compressed(final String content, final Strategy strategy) {
      Strategy used = strategy;
      String text =
          switch (strategy) {
            case SMART_CRUSHER -> keep(crusher.crush(content, context, bias));
            case SEARCH -> keep(search.compress(content, context, bias), content);
            case LOG -> keep(log.compress(content, bias), content);
            case TABULAR -> keep(table.compress(content, context, bias));
            case CONFIG -> keep(config.compress(content, context, bias));
            case DIFF -> keep(diff.compress(content, context), content);
            default -> shortenProse(content);
          };
      if (strategy == Strategy.SMART_CRUSHER && text.equals(content)) {
        final Optional<String> minified = JsonMinifier.minify(content);
        if (minified.isPresent()) {
          return new Result(
              minified.get(), count(minified.get()), List.of(Strategy.JSON_MINIFIER.id()), true);
        }
      }
      final List<String> steps = new ArrayList<>(List.of(strategy.id()));
      if ((strategy == Strategy.SMART_CRUSHER || strategy == Strategy.CONFIG)
          && (text.equals(content) || count(text) >= count(content))) {
        steps.add(Strategy.KOMPRESS.id());
        final String shorter = shortenProse(content);
        if (count(shorter) < count(text)) {
          text = shorter;
          used = Strategy.KOMPRESS;
        } else if (strategy == Strategy.SMART_CRUSHER && isJson(content)) {
          steps.add(Strategy.LOG.id());
          final String shortLog = keep(log.compress(content, bias), content);
          if (count(shortLog) < count(text)) {
            text = shortLog;
            used = Strategy.LOG;
          }
        }
      }
      if ((strategy == Strategy.SEARCH || strategy == Strategy.LOG) && !looksLikeDiff(content)) {
        final String shorter = shortenProse(text);
        if (isWorthIt(shorter, text)) {
          text = shorter;
          used = Strategy.KOMPRESS;
          steps.add(Strategy.KOMPRESS.id());
        }
      }
      final Result result =
          new Result(text, count(text), steps, text.equals(content) || Markers.isPresent(text));
      return MAY_BE_DENSE.contains(used) ? withoutDenseLines(result).orElse(result) : result;
    }

    private Optional<Result> withoutDenseLines(final Result result) {
      return DenseLines.shorten(result.text())
          .map(
              shortened -> {
                if (!withMarkers) {
                  return shortened.text();
                }
                final String key = OriginalKey.of(result.text());
                originals.put(key, result.text());
                return shortened.text()
                    + "\n["
                    + shortened.count()
                    + (shortened.count() == 1
                        ? " dense machine-generated line"
                        : " dense machine-generated lines")
                    + " elided. Retrieve original: hash="
                    + key
                    + "]";
              })
          .filter(text -> count(text) < result.tokens())
          .map(
              text ->
                  new Result(
                      text,
                      count(text),
                      plus(result.steps(), DENSE_LINES),
                      Markers.isPresent(text)));
    }

    /** Returns the text unchanged when the model is not ready or the text must stay as it is. */
    private String shortenProse(final String text) {
      if (!EmbeddedJson.protectedSpans(text).isEmpty()) {
        return text;
      }
      final ProtectedTags tags = ProtectedTags.of(text);
      if (!tags.originals().isEmpty() && PythonText.isBlank(tags.text())) {
        return text;
      }
      if (count(tags.text()) > MAX_MODEL_TOKENS) {
        return tags.originals().isEmpty() ? keep(log.compress(text, 1), text) : text;
      }
      return models
          .prose()
          .compress(tags.text(), context, text)
          .map(this::keep)
          .map(tags::restore)
          .orElse(text);
    }

    private String keep(final Crushed crushed) {
      originals.putAll(crushed.originals());
      return crushed.text();
    }

    private String keep(final Compressed compressed, final String original) {
      compressed.retrievalKey().ifPresent(key -> originals.put(key, original));
      return compressed.text();
    }

    private static List<String> plus(final List<String> steps, final String step) {
      final List<String> more = new ArrayList<>(steps);
      more.add(step);
      return more;
    }
  }

  private int count(final String text) {
    return tokens.countAtLeastOne(text);
  }

  private static boolean isJson(final String text) {
    try {
      return PythonJson.isValid(text);
    } catch (final PythonJson.TooDeepException e) {
      return false;
    }
  }

  /** Whether a JSON document belongs to more than one part of a text. */
  private static boolean splitsJson(final String content) {
    final List<EmbeddedJson.Span> documents = EmbeddedJson.protectedSpans(content);
    if (documents.isEmpty()) {
      return false;
    }
    final List<String> segments = RelevantParts.segments(content);
    int offset = 0;
    for (final String segment : segments.subList(0, segments.size() - 1)) {
      offset += segment.length();
      final int cut = offset;
      if (documents.stream().anyMatch(json -> json.start() < cut && cut < json.end())) {
        return true;
      }
    }
    return false;
  }
}
