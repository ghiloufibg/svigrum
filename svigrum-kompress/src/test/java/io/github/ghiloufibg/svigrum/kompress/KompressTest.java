package io.github.ghiloufibg.svigrum.kompress;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.ghiloufibg.svigrum.compressors.Crushed;
import io.github.ghiloufibg.svigrum.core.json.Json;
import io.github.ghiloufibg.svigrum.core.json.JsonWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class KompressTest {
  private static final Duration LONG = Duration.ofMinutes(1);

  @TempDir private Path folder;
  private WordTokenizer tokenizer;

  /** A vocabulary of single bytes, in which only "a" and "b" can be joined. */
  @BeforeEach
  void createTokenizer() throws Exception {
    final Map<String, Json> vocabulary = new LinkedHashMap<>();
    int unprintable = 256;
    for (int b = 0; b < 256; b++) {
      final boolean isPrintable = b > ' ' && b < 0x7F || b > 0xA0 && b != 0xAD;
      vocabulary.put(String.valueOf((char) (isPrintable ? b : unprintable++)), Json.of(b));
    }
    vocabulary.put("ab", Json.of(256));
    final Json file =
        Json.object(
            "added_tokens",
            Json.array(
                added("[CLS]", 300, false), added("[SEP]", 301, false), added("|x|", 302, true)),
            "model",
            Json.object("vocab", new Json.Obj(vocabulary), "merges", Json.array(Json.of("a b"))));
    tokenizer =
        WordTokenizer.read(
            Files.writeString(folder.resolve("tokenizer.json"), JsonWriter.COMPACT.write(file)));
  }

  private static Json added(final String text, final int id, final boolean isNormalized) {
    return Json.object(
        "content", Json.of(text), "id", Json.of(id), "normalized", Json.of(isNormalized));
  }

  private Kompress kompress(final float score) {
    return new Kompress(
        tokenizer,
        tokens -> {
          final float[] scores = new float[tokens.length];
          Arrays.fill(scores, score);
          return scores;
        });
  }

  private static Optional<Crushed> compress(final Kompress kompress, final String text) {
    return kompress.compress(text, text, LONG);
  }

  private static String words(final int count) {
    return "word ".repeat(count).strip();
  }

  @Test
  void words_are_encoded_until_the_limit() {
    final WordTokenizer.Encoded all = tokenizer.encode(List.of("cab", "[SEP]", "|x|b"), 10);
    assertThat(all.tokens()).containsExactly(300, 'c', 256, 301, 302, 'b', 301);
    assertThat(all.words()).containsExactly(-1, 0, 0, 1, 2, 2, -1);
    assertThat(tokenizer.encode(List.of("cab", "xyz"), 4).tokens())
        .containsExactly(300, 'c', 256, 301);
  }

  @Test
  void short_texts_and_texts_that_would_not_shrink_stay_as_they_are() {
    assertThat(Kompress.isShort(words(63))).isTrue();
    assertThat(Kompress.isShort(words(64))).isFalse();
    assertThat(compress(kompress(1), words(500))).isEmpty();
    assertThat(compress(kompress(0), words(500))).isEmpty();
  }

  @Test
  void what_cannot_be_guessed_is_kept() {
    final String facts =
        "never 42 HTTP lib.so /usr/lib --force IndexError 0x1f OR don't Must\n\ncol  1  x\ncol  2  y\ncol  3  z\n";
    final Crushed result =
        compress(kompress(0), words(200) + "\n" + facts + words(200)).orElseThrow();
    assertThat(result.text())
        .startsWith(
            "never 42 HTTP lib.so /usr/lib --force IndexError 0x1f OR don't Must\ncol 1 x\ncol 2 y\ncol 3 z\n"
                + "[420 words compressed to 20 (from 7 source lines). Original content preserved. Retrieve more: hash=");
    assertThat(result.originals()).hasSize(1);
  }

  @Test
  void a_retrieval_returns_the_given_original() {
    final Crushed result =
        kompress(0).compress(words(200) + " 42", "the original", LONG).orElseThrow();
    assertThat(result.originals()).containsValue("the original");
    assertThat(result.text()).contains(result.originals().keySet()).contains("1 source line)");
  }

  /** Each word is rated once, and no word that the model saw in part. */
  @Test
  void long_texts_are_rated_in_parts() {
    final List<Integer> sizes = new ArrayList<>();
    final Kompress kompress =
        new Kompress(
            tokenizer,
            tokens -> {
              sizes.add(tokens.length);
              return new float[tokens.length];
            });
    // 200 words with 5 tokens each: 102 words fit into the 510 places.
    final String text = "words ".repeat(200) + "x".repeat(600) + " 42";
    assertThat(compress(kompress, text).orElseThrow().text())
        .startsWith("x".repeat(600) + " 42\n[202 words compressed to 2 ");
    assertThat(sizes).hasSize(3);
  }

  @Test
  void nothing_is_changed_when_time_runs_out() {
    final AtomicInteger calls = new AtomicInteger();
    final Kompress slow =
        new Kompress(
            tokenizer,
            tokens -> {
              calls.incrementAndGet();
              try {
                Thread.sleep(60);
              } catch (final InterruptedException e) {
                throw new IllegalStateException(e);
              }
              return new float[tokens.length];
            });
    final String text = words(5000);
    assertThat(slow.compress(text, text, Duration.ofMillis(50))).isEmpty();
    assertThat(calls).hasValue(1);
    assertThat(slow.compress(text, text, Duration.ZERO)).isEmpty();
    assertThat(calls).hasValue(1);
  }

  @Test
  void a_request_has_one_time_budget() {
    final TimeBudget budget = new TimeBudget(Duration.ofSeconds(20));
    assertThat(
            budget.spend(
                10,
                left -> {
                  try {
                    Thread.sleep(30);
                  } catch (final InterruptedException e) {
                    throw new IllegalStateException(e);
                  }
                  return Optional.of(left);
                }))
        .contains(Duration.ofSeconds(20));
    assertThat(budget.spend(10_000_000, Optional::of)).isEmpty();
    assertThat(budget.spend(1, Optional::of).orElseThrow()).isLessThan(Duration.ofMillis(19_971));
  }
}
