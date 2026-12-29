package io.github.ghiloufibg.svigrum.kompress;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.ghiloufibg.svigrum.core.json.Json;
import io.github.ghiloufibg.svigrum.parity.Corpus;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

/** Needs the tokenizer's vocabulary, which is downloaded into the given folder if it is missing. */
@EnabledIfSystemProperty(named = "svigrum.models", matches = ".+")
class TokenizerParityTest {
  private static final int LIMIT = 512;
  private static final URI MODELS = URI.create("https://huggingface.co");
  private static final double TOLERANCE = 0.0005;
  private static final ModelStore STORE =
      new ModelStore(
          Path.of(System.getProperty("svigrum.models", "unused"), "models"),
          source -> true,
          () -> HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NORMAL).build());

  @Test
  void sentences_become_the_same_vectors_as_in_the_reference() throws IOException {
    final BertTokenizer tokenizer =
        BertTokenizer.read(STORE.get(ModelFile.sentencesTokenizer(MODELS)));
    final OnnxRuntime runtime =
        OnnxRuntime.load(
            STORE.get(
                ModelFile.runtime(
                        URI.create("https://files.pythonhosted.org"),
                        System.getProperty("os.name"),
                        System.getProperty("os.arch"))
                    .orElseThrow()));
    try (SentenceModel model =
        new SentenceModel(tokenizer, runtime.open(STORE.get(ModelFile.sentences(MODELS)), 1))) {
      assertThat(
              Corpus.roughDifferences(
                  "sentences",
                  (in, out) ->
                      Json.object(
                          "tokens",
                          numbers(tokenizer.encode(in.text("text"), 256)),
                          "vector",
                          sameOr(out.list("vector"), model.embed(in.text("text"))))))
          .isEmpty();
    }
  }

  /** The expected vector if this one is so close to it that only rounding can be the reason. */
  private static Json sameOr(final List<Json> expected, final float... actual) {
    for (int i = 0; i < actual.length; i++) {
      if (Math.abs(((Json.Num) expected.get(i)).asDouble() - actual[i]) > TOLERANCE) {
        return Json.of("differs at " + i + ": " + actual[i] + " for " + expected.get(i));
      }
    }
    return new Json.Arr(expected);
  }

  private static Json numbers(final long... values) {
    return new Json.Arr(Arrays.stream(values).mapToObj(value -> (Json) Json.of(value)).toList());
  }

  @Test
  void words_become_the_same_tokens_as_in_the_reference() throws IOException {
    final WordTokenizer tokenizer =
        WordTokenizer.read(STORE.get(ModelFile.kompressTokenizer(MODELS)));
    assertThat(Corpus.differences("words", in -> encoded(tokenizer, in))).isEmpty();
  }

  private static Json.Obj encoded(final WordTokenizer tokenizer, final Json.Obj in) {
    final List<String> words =
        in.list("words").stream().map(word -> ((Json.Str) word).value()).toList();
    final WordTokenizer.Encoded encoded = tokenizer.encode(words, LIMIT);
    return Json.object(
        "tokens",
        new Json.Arr(
            Arrays.stream(encoded.tokens()).mapToObj(token -> (Json) Json.of(token)).toList()),
        "words",
        new Json.Arr(
            Arrays.stream(encoded.words()).mapToObj(word -> (Json) Json.of(word)).toList()));
  }
}
