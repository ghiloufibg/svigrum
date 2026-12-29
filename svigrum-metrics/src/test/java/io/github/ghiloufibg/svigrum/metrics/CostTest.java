package io.github.ghiloufibg.svigrum.metrics;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import io.github.ghiloufibg.svigrum.core.ApiFormat;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class CostTest {
  private static RequestRecord request(
      final String model,
      final int tokens,
      final int saved,
      final int newTokens,
      final int newSaved,
      final Optional<Usage> usage) {
    return new RequestRecord(
        Instant.EPOCH,
        model,
        "",
        tokens,
        saved,
        newTokens,
        newSaved,
        0,
        Map.of(),
        "",
        usage,
        Optional.empty());
  }

  @Test
  void costs_are_those_of_the_reference() throws IOException {
    final String[] lines =
        new String(
                CostTest.class.getResourceAsStream("/costs.tsv").readAllBytes(),
                StandardCharsets.UTF_8)
            .split("\n");
    assertThat(lines).hasSizeGreaterThan(300);
    for (final String line : lines) {
      final String[] row = line.split("\t");
      final int[] numbers = new int[9];
      for (int i = 1; i < 9; i++) {
        numbers[i] = Integer.parseInt(row[i]);
      }
      final Usage usage = new Usage(numbers[5], numbers[6], numbers[7], numbers[8], 0);
      final Cost cost =
          Cost.of(
                  request(
                      row[0],
                      numbers[1],
                      numbers[2],
                      numbers[3],
                      numbers[4],
                      usage.input() == 0 ? Optional.empty() : Optional.of(usage)))
              .orElseThrow();
      assertThat(cost.saved()).as(line).isCloseTo(Double.parseDouble(row[9]), within(1e-9));
      assertThat(cost.paid()).as(line).isCloseTo(Double.parseDouble(row[10]), within(1e-9));
    }
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "claude-sonnet-4.5",
        "claude-sonnet-4-5-20250929",
        "claude-sonnet-4-5@20250929",
        "anthropic/claude-sonnet-4-5",
        "claude-3-5-sonnet-20241022"
      })
  void models_are_found_under_all_their_names(final String name) {
    assertThat(Prices.of(name).orElseThrow().usual().input()).isEqualTo(3 / 1e6);
  }

  @Test
  void a_model_without_a_price_costs_nothing_but_is_counted() {
    final Totals totals = Totals.of(List.of(request("mine", 9, 1, 9, 1, Optional.empty())));
    assertThat(totals.paid()).isZero();
    assertThat(totals.unpriced()).isEqualTo(1);
  }

  private static Optional<Usage> usage(final ApiFormat format, final String answer) {
    final AnswerTokens tokens = new AnswerTokens();
    final byte[] bytes = answer.getBytes(StandardCharsets.UTF_8);
    tokens.add(bytes, 0, bytes.length);
    return tokens.usage(format);
  }

  @Test
  void usage_is_read_in_each_format() {
    assertThat(
            usage(
                ApiFormat.ANTHROPIC,
                "data: {\"usage\":{\"input_tokens\":5,\"cache_creation_input_tokens\":70,"
                    + "\"cache_read_input_tokens\":900,\"cache_creation\":{"
                    + "\"ephemeral_5m_input_tokens\":50,\"ephemeral_1h_input_tokens\":20},"
                    + "\"output_tokens\":1}}\n"
                    + "x".repeat(200_000)
                    + "\ndata: {\"usage\":{\"output_tokens\":33}}"))
        .contains(new Usage(5, 900, 50, 20, 33));
    assertThat(
            usage(
                ApiFormat.CHAT,
                "{\"usage\":{\"prompt_tokens\":100,\"completion_tokens\":7,"
                    + "\"prompt_tokens_details\":{\"cached_tokens\":64}}}"))
        .contains(new Usage(36, 64, 0, 0, 7));
    assertThat(usage(ApiFormat.RESPONSES, "{\"output\":[]}")).isEmpty();
  }
}
