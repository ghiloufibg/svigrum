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

  @Test
  void words_become_the_same_tokens_as_in_the_reference() throws IOException {
    final ModelStore store =
        new ModelStore(
            Path.of(System.getProperty("svigrum.models"), "models"),
            false,
            () -> HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NORMAL).build());
    final WordTokenizer tokenizer =
        WordTokenizer.read(
            store.get(ModelFile.kompressTokenizer(URI.create("https://huggingface.co"))));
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
