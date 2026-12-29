package io.github.ghiloufibg.svigrum.metrics;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.LongStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class RequestLogTest {
  @TempDir private Path home;

  private static RequestRecord entry(final String time, final long micros) {
    return new RequestRecord(
        Instant.parse(time),
        "gpt-5",
        "abc",
        1000,
        400,
        500,
        100,
        micros,
        Map.of("log", 2),
        "shop",
        Optional.of(new Usage(1, 2, 3, 4, 5)),
        Optional.of(new RequestRecord.Answer(true, "gpt|x", 7)));
  }

  @Test
  void entries_can_be_read_back_from_a_point_in_time() throws IOException {
    final RequestLog log = new RequestLog(home);
    final RequestRecord november = entry("2025-11-30T23:59:59Z", 1);
    final RequestRecord december = entry("2025-12-01T00:00:00Z", 2);
    log.append(november);
    log.append(december);
    Files.writeString(
        home.resolve("requests/2025-12.jsonl"), "{\"time\":", StandardOpenOption.APPEND);

    assertThat(log.since(Instant.EPOCH)).containsExactly(november, december);
    assertThat(log.since(december.time())).containsExactly(december);
    log.clear();
    assertThat(log.since(Instant.EPOCH)).isEmpty();
  }

  @Test
  void entries_are_kept_for_a_year() {
    final RequestLog log = new RequestLog(home);
    log.append(entry("2024-11-30T00:00:00Z", 1));
    log.append(entry("2024-12-01T00:00:00Z", 1));
    log.append(entry("2025-12-01T00:00:00Z", 1));
    assertThat(log.since(Instant.EPOCH)).hasSize(2);
  }

  @Test
  void a_folder_that_cannot_be_written_does_no_harm() throws IOException {
    Files.writeString(home.resolve("requests"), "a file");
    new RequestLog(home).append(entry("2025-12-01T00:00:00Z", 1));
  }

  @Test
  void totals_and_latencies_are_computed() {
    final List<RequestRecord> entries =
        LongStream.rangeClosed(1, 100)
            .mapToObj(i -> entry("2025-12-01T00:00:00Z", i * 1000))
            .toList();
    assertThat(Totals.of(entries).percent()).isEqualTo(40);
    assertThat(Totals.of(entries).newPercent()).isEqualTo(20);
    assertThat(Latency.of(entries)).isEqualTo(new Latency(100, 50, 95, 99, 100));
    assertThat(Latency.of(List.of()).requests()).isZero();
  }

  @Test
  void output_tokens_are_found_at_the_end_of_an_answer() {
    final AnswerTokens tokens = new AnswerTokens();
    final byte[] text =
        "x \\\"output_tokens\\\": 99 ".repeat(9000).getBytes(StandardCharsets.UTF_8);
    for (int i = 0; i < text.length; i += 1000) {
      tokens.add(text, i, Math.min(1000, text.length - i));
    }
    assertThat(tokens.visible()).isEmpty();
    final byte[] end =
        "\"usage\": {\"output_tokens\": 50, \"output_tokens_details\": {\"reasoning_tokens\": 8}}"
            .getBytes(StandardCharsets.UTF_8);
    tokens.add(end, 0, end.length);
    assertThat(tokens.visible()).hasValue(42);
  }
}
