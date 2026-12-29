package io.github.ghiloufibg.svigrum.transforms;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.ghiloufibg.svigrum.compressors.Crushed;
import io.github.ghiloufibg.svigrum.core.json.Json;
import io.github.ghiloufibg.svigrum.core.json.JsonWriter;
import io.github.ghiloufibg.svigrum.parity.Corpus;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.function.Function;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

class TransformParityTest {
  @Test
  void content_is_understood_like_the_reference_does() throws IOException {
    assertThat(Corpus.differences("content", in -> content(in.text("input")))).isEmpty();
  }

  private static Json.Obj content(final String text) {
    final ProtectedTags tags = ProtectedTags.of(text);
    final Optional<DenseLines.Shortened> dense = DenseLines.shorten(text);
    return Json.object(
        "regex",
        described(ContentDetector.detect(text)),
        "unwrapped",
        described(ContentDetector.detectUnwrapped(text, Models.NONE.kinds())),
        "folds",
        list(
            Stream.concat(
                    Stream.of(
                            LosslessFolds.Kind.SEARCH,
                            LosslessFolds.Kind.PATHS,
                            LosslessFolds.Kind.LOG,
                            LosslessFolds.Kind.DIFF,
                            LosslessFolds.Kind.TEXT,
                            LosslessFolds.Kind.CONFIG)
                        .map(kind -> LosslessFolds.fold(text, kind)),
                    Stream.of(LosslessFolds.foldListing(text)))
                .toList(),
            Json::of),
        "mixed",
        Json.of(MixedContent.isMixed(text)),
        "sections",
        list(MixedContent.split(text, List.of()), TransformParityTest::section),
        "tokens",
        Json.of(TokenEstimator.estimate(text)),
        "json",
        list(
            EmbeddedJson.protectedSpans(text),
            span ->
                list(
                    List.of(span.start(), span.end()),
                    offset -> Json.of(text.codePointCount(0, offset)))),
        "cleaned",
        Json.of(tags.text()),
        "restored",
        Json.of(tags.restore(new StringBuilder(tags.text()).reverse() + tags.text())),
        "dense",
        new Json.Arr(
            List.of(
                Json.of(dense.map(DenseLines.Shortened::text).orElse(text)),
                Json.of(dense.map(DenseLines.Shortened::count).orElse(0)))),
        "errors",
        Json.of(ErrorSigns.areStrong(text)));
  }

  static Json described(final Detection detection) {
    return new Json.Arr(
        List.of(
            Json.of(detection.type().id()),
            new Json.Num(PythonNumber.repr(Math.rint(detection.confidence() * 1e9) / 1e9))));
  }

  private static Json section(final MixedContent.Section section) {
    return new Json.Arr(
        List.of(
            Json.of(section.type().id()),
            section.language() == null ? Json.NULL : Json.of(section.language()),
            Json.of(section.firstLine()),
            Json.of(section.lastLine()),
            Json.of(section.content())));
  }

  private static <T> Json list(final List<T> items, final Function<T, Json> toJson) {
    return new Json.Arr(items.stream().map(toJson).toList());
  }

  @Test
  void tables_are_compressed_like_the_reference_does() throws IOException {
    final TableCompressor compressor = new TableCompressor();
    assertThat(
            Corpus.differences(
                "table",
                in -> result(compressor.compress(in.text("input"), in.text("query"), bias(in)))))
        .isEmpty();
  }

  @Test
  void config_files_are_compressed_like_the_reference_does() throws IOException {
    final ConfigCompressor compressor = new ConfigCompressor(true);
    assertThat(
            Corpus.differences(
                "config",
                in -> result(compressor.compress(in.text("input"), in.text("query"), bias(in)))))
        .isEmpty();
  }

  @Test
  void tokens_are_counted_like_the_reference_does() throws IOException {
    assertThat(
            Corpus.differences(
                "tokens",
                in ->
                    Json.object(
                        "counts",
                        list(
                            List.of("gpt-4", "gpt-5"),
                            model -> Json.of(ModelTokens.of(model).count(in.text("input")))))))
        .isEmpty();
  }

  @Test
  void tools_are_compacted_like_the_reference_does() throws IOException {
    assertThat(
            Corpus.differences(
                "tools",
                in -> Json.object("tools", ToolSchemas.compact((Json.Arr) in.get("tools")))))
        .isEmpty();
  }

  @Test
  void changing_text_in_prompts_is_found_like_the_reference_does() throws IOException {
    assertThat(
            Corpus.differences(
                "volatile",
                in -> Json.object("kinds", list(VolatileText.kinds(in.text("input")), Json::of))))
        .isEmpty();
  }

  private static double bias(final Json.Obj in) {
    return ((Json.Num) in.get("bias")).asDouble();
  }

  private static Json.Obj result(final Crushed crushed) {
    final Map<String, Json> originals = new TreeMap<>();
    crushed.originals().forEach((key, text) -> originals.put(key, Json.of(text)));
    return Json.object("text", Json.of(crushed.text()), "originals", new Json.Obj(originals));
  }

  @Test
  void commands_are_recognised_like_the_reference_does() throws IOException {
    assertThat(
            Corpus.differences(
                "command",
                in ->
                    Json.object(
                        "reads",
                        Json.of(ShellCommands.readsFile(in.text("input"))),
                        "searches",
                        Json.of(ShellCommands.searches(in.text("input"))),
                        "lists",
                        Json.of(ShellCommands.listsFiles(in.text("input"))))))
        .isEmpty();
  }

  @Test
  void repeated_passages_are_replaced_like_the_reference_does() throws IOException {
    assertThat(Corpus.differences("passages", TransformParityTest::withoutRepetitions)).isEmpty();
  }

  private static Json.Obj withoutRepetitions(final Json.Obj in) {
    final RepeatedPassages.Result result =
        RepeatedPassages.replace(
            ((Json.Arr) in.get("passages"))
                .items().stream()
                    .map(Json.Obj.class::cast)
                    .map(
                        passage ->
                            new RepeatedPassages.Passage(
                                passage.text("text"),
                                (int) ((Json.Num) passage.get("message")).asDouble(),
                                passage.isTrue("fixed")))
                    .toList());
    return Json.object(
        "texts", list(result.texts(), Json::of), "replaced", Json.of(result.replaced()));
  }

  @Test
  void relevant_parts_are_found_like_the_reference_does() throws IOException {
    assertThat(
            Corpus.differences(
                "parts",
                in ->
                    Json.object(
                        "parts",
                        list(
                            RelevantParts.split(in.text("input"), in.text("query")),
                            part ->
                                new Json.Arr(
                                    List.of(Json.of(part.isRelevant()), Json.of(part.text())))))))
        .isEmpty();
  }

  @Test
  void texts_are_routed_like_the_reference_does() throws IOException {
    assertThat(Corpus.differences("route", TransformParityTest::routed)).isEmpty();
  }

  @Test
  void conversations_are_compressed_like_the_reference_does() throws IOException {
    assertThat(Corpus.differences("messages", TransformParityTest::rewritten)).isEmpty();
  }

  private static Json.Obj rewritten(final Json.Obj in) {
    final ContentRouter router = new ContentRouter(true, false, Models.NONE, new TokenEstimator());
    return result(
        "messages",
        new MessageRouter(router, ModelTokens.of("gpt-4o"))
            .rewrite(in.list("messages"), (int) ((Json.Num) in.get("start")).asDouble(), true));
  }

  @Test
  void input_items_are_compressed_like_the_reference_does() throws IOException {
    final ContentRouter router = new ContentRouter(true, false, Models.NONE, new TokenEstimator());
    final ItemRouter items = new ItemRouter(router, ModelTokens.of("gpt-5"));
    assertThat(
            Corpus.differences("items", in -> result("items", items.rewrite(in.list("items"), 0))))
        .isEmpty();
  }

  private static Json.Obj result(final String name, final Rewritten rewritten) {
    final Json.Arr messages = new Json.Arr(rewritten.messages());
    final String text = JsonWriter.COMPACT.write(messages);
    final Map<String, Json> originals = new TreeMap<>();
    rewritten
        .originals()
        .forEach(
            (key, original) -> {
              if (text.contains(key)) {
                originals.put(key, Json.of(original));
              }
            });
    return Json.object(name, messages, "originals", new Json.Obj(originals));
  }

  private static Json.Obj routed(final Json.Obj in) {
    return routed(in, Models.NONE);
  }

  static Json.Obj routed(final Json.Obj in, final Models models) {
    final String text = in.text("input");
    final ContentRouter.Routed routed =
        new ContentRouter(in.isTrue("marker"), in.isTrue("grouped"), models, new TokenEstimator())
            .compress(text, in.text("query"), bias(in));
    final Map<String, Json> originals = new TreeMap<>();
    routed
        .originals()
        .forEach(
            (key, original) -> {
              if (routed.text().contains(key)) {
                originals.put(key, Json.of(original));
              }
            });
    return Json.object(
        "text",
        Json.of(routed.text()),
        "strategy",
        Json.of(routed.strategy().id()),
        "steps",
        list(routed.steps(), Json::of),
        "tokens",
        list(List.of(routed.tokensBefore(), routed.tokensAfter()), Json::of),
        "lost",
        Json.of(!routed.text().equals(text) && !routed.isRecoverable()),
        "originals",
        new Json.Obj(originals));
  }
}
