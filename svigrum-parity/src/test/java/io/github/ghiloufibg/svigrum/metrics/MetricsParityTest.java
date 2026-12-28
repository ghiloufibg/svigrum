package io.github.ghiloufibg.svigrum.metrics;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.ghiloufibg.svigrum.core.ApiFormat;
import io.github.ghiloufibg.svigrum.core.json.Json;
import io.github.ghiloufibg.svigrum.parity.Corpus;
import java.io.IOException;
import java.util.Locale;
import java.util.stream.DoubleStream;
import org.junit.jupiter.api.Test;

class MetricsParityTest {
  private static double number(final Json.Obj in, final String name) {
    return ((Json.Num) in.get(name)).asDouble();
  }

  @Test
  void requests_are_steered_like_the_reference_does() throws IOException {
    assertThat(Corpus.differences("steering", MetricsParityTest::steered)).isEmpty();
  }

  private static Json.Obj steered(final Json.Obj in) {
    final ApiFormat format = ApiFormat.valueOf(in.text("format").toUpperCase(Locale.ROOT));
    final Json.Obj body = (Json.Obj) in.get("body");
    final String key = Conversation.key(body);
    return Json.object(
        "key", Json.of(key),
        "group", Json.of(Conversation.group(format, body, (int) number(in, "tokens"))),
        "held", Json.of(Conversation.isHeldOut(key, number(in, "share"))),
        "body", Steering.apply(format, body, (int) number(in, "level")));
  }

  @Test
  void output_savings_are_estimated_like_the_reference_does() throws IOException {
    assertThat(Corpus.differences("outputs", MetricsParityTest::estimated)).isEmpty();
  }

  private static Json.Obj estimated(final Json.Obj in) {
    final OutputSavings savings = new OutputSavings();
    for (final Json item : in.list("answers")) {
      final Json.Obj answer = (Json.Obj) item;
      savings.add(
          answer.isTrue("held"),
          answer.text("group"),
          (int) number(answer, "tokens"),
          answer.text("conversation"));
    }
    return Json.object(
        "estimate",
        savings
            .estimate()
            .map(
                estimate ->
                    new Json.Arr(
                        DoubleStream.of(
                                estimate.saved(),
                                estimate.percent(),
                                estimate.low(),
                                estimate.high())
                            .<Json>mapToObj(
                                value -> Json.of(String.valueOf((long) Math.rint(value * 1000))))
                            .toList()))
            .orElse(Json.array()));
  }
}
