package io.github.ghiloufibg.svigrum.transforms;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.ghiloufibg.svigrum.core.ApiFormat;
import io.github.ghiloufibg.svigrum.core.json.Json;
import io.github.ghiloufibg.svigrum.core.json.JsonWriter;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class RequestCompressorTest {
  private static final Json.Obj RETRIEVAL = Json.object("name", Json.of("headroom_retrieve"));

  private final Map<String, String> stored = new HashMap<>();
  private final Set<String> renewed = new HashSet<>();
  private final AtomicLong clock = new AtomicLong();
  private final RequestCompressor.Originals originals =
      new RequestCompressor.Originals() {
        @Override
        public void store(final Map<String, String> added) {
          stored.putAll(added);
        }

        @Override
        public Optional<String> original(final String key) {
          return Optional.ofNullable(stored.get(key));
        }

        @Override
        public void renew(final Set<String> keys) {
          renewed.addAll(keys);
        }
      };

  private RequestCompressor compressor(final CompressionMode mode) {
    return compressor(mode, RequestCompressor.routers(mode, Features.DEFAULT, Models.NONE));
  }

  private RequestCompressor compressor(
      final CompressionMode mode, final RequestCompressor.Step step) {
    return new RequestCompressor(
        mode,
        Features.DEFAULT,
        new RequestCompressor.Limits(1, Duration.ofMillis(5000), 2, Duration.ofMinutes(1)),
        step,
        originals,
        clock::get);
  }

  private static String log(final int seed) {
    return IntStream.range(0, 300)
        .mapToObj(
            i ->
                i == 150
                    ? "ERROR module " + seed + " failed to link"
                    : "INFO [" + seed + "] compiled module number " + i + " without problems")
        .collect(Collectors.joining("\n"));
  }

  /** One turn: the model calls a tool, and its output comes back. */
  private static List<Json> turn(final ApiFormat format, final int number) {
    final String id = "call_" + number;
    final Json arguments = Json.object("command", Json.of("make step" + number));
    final String text = JsonWriter.COMPACT.write(arguments);
    return switch (format) {
      case CHAT ->
          List.of(
              Json.object(
                  "role",
                  Json.of("assistant"),
                  "content",
                  Json.NULL,
                  "tool_calls",
                  Json.array(
                      Json.object(
                          "id",
                          Json.of(id),
                          "type",
                          Json.of("function"),
                          "function",
                          Json.object("name", Json.of("bash"), "arguments", Json.of(text))))),
              Json.object(
                  "role",
                  Json.of("tool"),
                  "tool_call_id",
                  Json.of(id),
                  "content",
                  Json.of(log(number))));
      case RESPONSES ->
          List.of(
              Json.object(
                  "type",
                  Json.of("function_call"),
                  "call_id",
                  Json.of(id),
                  "name",
                  Json.of("bash"),
                  "arguments",
                  Json.of(text)),
              Json.object(
                  "type",
                  Json.of("function_call_output"),
                  "call_id",
                  Json.of(id),
                  "output",
                  Json.of(log(number))));
      case ANTHROPIC ->
          List.of(
              Json.object(
                  "role",
                  Json.of("assistant"),
                  "content",
                  Json.array(
                      Json.object(
                          "type",
                          Json.of("tool_use"),
                          "id",
                          Json.of(id),
                          "name",
                          Json.of("bash"),
                          "input",
                          arguments))),
              Json.object(
                  "role",
                  Json.of("user"),
                  "content",
                  Json.array(
                      Json.object(
                          "type",
                          Json.of("tool_result"),
                          "tool_use_id",
                          Json.of(id),
                          "content",
                          Json.of(log(number))))));
    };
  }

  private static Json question(final ApiFormat format) {
    final Json text = Json.of("Build it");
    return format == ApiFormat.RESPONSES
        ? Json.object("type", Json.of("message"), "role", Json.of("user"), "content", text)
        : Json.object("role", Json.of("user"), "content", text);
  }

  private static List<Json> conversation(final ApiFormat format, final int turns) {
    final List<Json> messages = new ArrayList<>(List.of(question(format)));
    IntStream.range(0, turns).forEach(number -> messages.addAll(turn(format, number)));
    return messages;
  }

  private static Json.Obj request(final ApiFormat format, final List<Json> messages) {
    return Json.object(
        "model",
        Json.of("gpt-5"),
        format.history(),
        new Json.Arr(messages),
        "tools",
        Json.array(Json.object("name", Json.of("bash"))));
  }

  private static List<Json> compress(
      final RequestCompressor compressor, final ApiFormat format, final List<Json> messages) {
    return compressor
        .compress(
            format, request(format, messages), Optional.of(RETRIEVAL), call -> Optional.empty())
        .request()
        .list(format.history());
  }

  private static int length(final Json message) {
    return JsonWriter.COMPACT.write(message).length();
  }

  @ParameterizedTest
  @EnumSource
  void messages_that_were_sent_never_change(final ApiFormat format) {
    try (RequestCompressor compressor = compressor(CompressionMode.CACHE)) {
      List<Json> last = List.of();
      for (int turns = 1; turns <= 30; turns++) {
        final List<Json> messages = conversation(format, turns);
        final List<Json> outgoing = compress(compressor, format, messages);
        assertThat(outgoing.subList(0, last.size())).isEqualTo(last);
        assertThat(length(outgoing.getLast())).isLessThan(length(messages.getLast()) / 2);
        assertThat(JsonWriter.COMPACT.write(outgoing.getLast()))
            .contains("ERROR module " + (turns - 1) + " failed to link");
        last = outgoing;
      }
    }
    assertThat(stored.values())
        .containsExactlyInAnyOrderElementsOf(
            IntStream.range(0, 30).mapToObj(RequestCompressorTest::log).toList());
    assertThat(renewed).hasSize(29).isSubsetOf(stored.keySet());
  }

  @ParameterizedTest
  @EnumSource
  void cache_mode_only_compresses_the_last_turn_of_an_unknown_conversation(final ApiFormat format) {
    final List<Json> messages = conversation(format, 3);
    try (RequestCompressor compressor = compressor(CompressionMode.CACHE)) {
      final List<Json> outgoing = compress(compressor, format, messages);
      assertThat(outgoing.subList(0, 6)).isEqualTo(messages.subList(0, 6));
      assertThat(outgoing.get(6)).isNotEqualTo(messages.get(6));
    }
  }

  @ParameterizedTest
  @EnumSource
  void token_mode_compresses_all_of_an_unknown_conversation(final ApiFormat format) {
    final List<Json> messages = conversation(format, 3);
    try (RequestCompressor compressor = compressor(CompressionMode.TOKEN)) {
      final List<Json> outgoing = compress(compressor, format, messages);
      for (int i = 2; i <= 6; i += 2) {
        assertThat(length(outgoing.get(i))).isLessThan(length(messages.get(i)) / 2);
      }
    }
  }

  @Test
  void a_failed_compression_changes_nothing_and_stops_after_repeated_failures() {
    final AtomicInteger attempts = new AtomicInteger();
    final RequestCompressor.Step broken =
        (format, messages, start, canRetrieve, tokens) -> {
          attempts.incrementAndGet();
          throw new StackOverflowError();
        };
    try (RequestCompressor compressor = compressor(CompressionMode.CACHE, broken)) {
      for (int turns = 1; turns <= 4; turns++) {
        final List<Json> messages = conversation(ApiFormat.CHAT, turns);
        assertThat(compress(compressor, ApiFormat.CHAT, messages)).isEqualTo(messages);
      }
      assertThat(attempts).hasValue(2);
      clock.addAndGet(Duration.ofSeconds(61).toNanos());
      compress(compressor, ApiFormat.CHAT, conversation(ApiFormat.CHAT, 5));
      assertThat(attempts).hasValue(3);
    }
  }

  @Test
  void a_failure_keeps_what_was_already_compressed() {
    final RequestCompressor.Step real =
        RequestCompressor.routers(CompressionMode.CACHE, Features.DEFAULT, Models.NONE);
    final RequestCompressor.Step fragile =
        (format, messages, start, canRetrieve, tokens) -> {
          if (messages.size() > 3) {
            throw new IllegalStateException();
          }
          return real.rewrite(format, messages, start, canRetrieve, tokens);
        };
    try (RequestCompressor compressor = compressor(CompressionMode.CACHE, fragile)) {
      final List<Json> first =
          compress(compressor, ApiFormat.CHAT, conversation(ApiFormat.CHAT, 1));
      final List<Json> messages = conversation(ApiFormat.CHAT, 2);
      final List<Json> second = compress(compressor, ApiFormat.CHAT, messages);
      assertThat(second.subList(0, 3)).isEqualTo(first);
      assertThat(second.subList(3, 5)).isEqualTo(messages.subList(3, 5));
    }
  }

  @Test
  void the_cache_marks_of_the_agent_may_move() {
    try (RequestCompressor compressor = compressor(CompressionMode.CACHE)) {
      final List<Json> messages = conversation(ApiFormat.ANTHROPIC, 1);
      final Json mark = Json.object("type", Json.of("ephemeral"));
      final Json.Obj result = (Json.Obj) messages.get(2);
      final Json.Obj block = (Json.Obj) result.list("content").getFirst();
      final List<Json> marked = new ArrayList<>(messages);
      marked.set(2, result.with("content", Json.array(block.with("cache_control", mark))));
      final Json.Obj first = (Json.Obj) compress(compressor, ApiFormat.ANTHROPIC, marked).get(2);
      final Json.Obj second =
          (Json.Obj)
              compress(compressor, ApiFormat.ANTHROPIC, conversation(ApiFormat.ANTHROPIC, 2))
                  .get(2);
      final Json.Obj sent = (Json.Obj) first.list("content").getFirst();
      assertThat(sent.get("cache_control")).isEqualTo(mark);
      assertThat(second.list("content").getFirst()).isEqualTo(sent.without("cache_control"));
      assertThat(length(sent)).isLessThan(length(block) / 2);
    }
  }

  @Test
  void a_plain_text_and_a_block_with_that_text_are_the_same_message() {
    final Json text = Json.of("hello");
    final Json block = Json.object("type", Json.of("text"), "text", text);
    final Json plain = Json.object("role", Json.of("tool"), "content", text);
    final Json blocks = Json.object("role", Json.of("tool"), "content", Json.array(block));
    assertThat(SentMessages.hashes("", List.of(plain)))
        .isEqualTo(SentMessages.hashes("", List.of(blocks)));

    final Json shorter = Json.object("role", Json.of("tool"), "content", Json.of("hi"));
    final Json shorterBlocks =
        Json.object(
            "role",
            Json.of("tool"),
            "content",
            Json.array(Json.object("type", Json.of("text"), "text", Json.of("hi"))));
    assertThat(Edit.apply(Edit.between(plain, shorter), blocks)).isEqualTo(shorterBlocks);
    assertThat(Edit.apply(Edit.between(blocks, shorterBlocks), plain)).isEqualTo(shorter);
  }

  @Test
  void token_mode_replaces_stale_reads_once_the_cache_of_the_provider_has_expired() {
    final List<Json> messages = new ArrayList<>();
    messages.add(question(ApiFormat.CHAT));
    messages.addAll(fileTurn(1, "view", "class A {}\n".repeat(100)));
    try (RequestCompressor compressor = compressor(CompressionMode.TOKEN)) {
      assertThat(compress(compressor, ApiFormat.CHAT, messages)).isEqualTo(messages);
      messages.addAll(fileTurn(2, "edit", "Done"));
      messages.addAll(fileTurn(3, "view", "class B {}\n".repeat(100)));
      assertThat(compress(compressor, ApiFormat.CHAT, messages)).isEqualTo(messages);

      clock.addAndGet(Duration.ofMinutes(61).toNanos());
      messages.add(question(ApiFormat.CHAT));
      final List<Json> outgoing = compress(compressor, ApiFormat.CHAT, messages);
      assertThat(((Json.Obj) outgoing.get(2)).text("content"))
          .isEqualTo(
              "[Read content stale: /a/A.java was modified after this read — re-read the file for"
                  + " current content. Retrieve original: hash="
                  + OriginalKey.of("class A {}\n".repeat(100))
                  + "]");
      assertThat(outgoing.subList(3, 8)).isEqualTo(messages.subList(3, 8));
    }
  }

  private static List<Json> fileTurn(final int number, final String tool, final String output) {
    final String id = "file_" + number;
    return List.of(
        Json.object(
            "role",
            Json.of("assistant"),
            "tool_calls",
            Json.array(
                Json.object(
                    "id",
                    Json.of(id),
                    "function",
                    Json.object(
                        "name", Json.of(tool), "arguments", Json.of("{\"path\":\"/a/A.java\"}"))))),
        Json.object(
            "role", Json.of("tool"), "tool_call_id", Json.of(id), "content", Json.of(output)));
  }

  @Test
  void reads_are_replaced_once_the_model_has_not_used_the_file_for_five_turns() {
    final String text = "class A {}\n".repeat(200);
    final List<Json> messages = new ArrayList<>(fileTurn(0, "view", text));
    for (int i = 1; i <= 4; i++) {
      messages.addAll(fileTurn(i, "bash", "Done"));
    }
    assertThat(StaleReads.replace(messages, 0, true, true).steps()).isEmpty();
    messages.addAll(fileTurn(5, "bash", "Done"));
    final Rewritten rewritten = StaleReads.replace(messages, 0, true, true);
    assertThat(rewritten.steps()).containsEntry("unused_read", 1);
    assertThat(rewritten.originals()).containsEntry(OriginalKey.of(text), text);
    assertThat(((Json.Obj) rewritten.messages().get(1)).text("content"))
        .startsWith("[Read of /a/A.java compressed after use")
        .contains("hash=" + OriginalKey.of(text));
    assertThat(StaleReads.replace(messages, 2, true, true).steps()).isEmpty();
    assertThat(StaleReads.replace(messages, 0, false, true).steps()).isEmpty();
    assertThat(StaleReads.replace(messages, 0, true, false).steps()).isEmpty();
  }

  @Test
  void originals_come_back_behind_the_cache_mark_when_the_question_is_about_them() {
    final Json result =
        Json.object(
            "role", Json.of("user"),
            "content",
                Json.array(
                    Json.object(
                        "type", Json.of("tool_result"),
                        "tool_use_id", Json.of("1"),
                        "content",
                            Json.of(
                                "src/login.py\n[9 lines left out. Retrieve more: hash="
                                    + "0123456789abcdef01234567]"))));
    final List<Json> related = List.of(result, asked("Explain login.py to me"));
    final List<Json> longer = Expansions.add(related, key -> Optional.of("all of it"));
    assertThat(longer.getFirst()).isEqualTo(result);
    final List<Json> blocks = ((Json.Obj) longer.getLast()).list("content");
    assertThat(blocks).hasSize(2);
    assertThat(blocks.getFirst())
        .isEqualTo(((Json.Obj) related.getLast()).list("content").getFirst());
    assertThat(((Json.Obj) blocks.getLast()).text("text"))
        .startsWith("<headroom_proactive_expansion>")
        .contains("all of it");

    final List<Json> unrelated = List.of(result, asked("Thanks, now write a poem"));
    assertThat(Expansions.add(unrelated, key -> Optional.of("all"))).isEqualTo(unrelated);
    assertThat(Expansions.add(related, key -> Optional.empty())).isEqualTo(related);
    assertThat(Expansions.add(List.of(related.getLast(), result), key -> Optional.of("all")))
        .hasSize(2)
        .last()
        .isEqualTo(result);
  }

  private static Json asked(final String text) {
    return Json.object(
        "role",
        Json.of("user"),
        "content",
        Json.array(
            Json.object(
                "type", Json.of("text"),
                "text", Json.of(text),
                "cache_control", Json.object("type", Json.of("ephemeral")))));
  }

  @Test
  void a_patch_makes_reads_stale() {
    final Json read =
        Json.object(
            "type",
            Json.of("function_call"),
            "call_id",
            Json.of("1"),
            "name",
            Json.of("view"),
            "arguments",
            Json.of("{\"path\":\"/work/src/A.java\"}"));
    final Json output =
        Json.object(
            "type",
            Json.of("function_call_output"),
            "call_id",
            Json.of("1"),
            "output",
            Json.of("text ".repeat(200)));
    final Json patch =
        Json.object(
            "type",
            Json.of("custom_tool_call"),
            "call_id",
            Json.of("2"),
            "name",
            Json.of("apply_patch"),
            "input",
            Json.of("*** Begin Patch\n*** Update File: src/A.java\n@@\n-a\n+b\n*** End Patch"));
    final Rewritten rewritten = StaleReads.replace(List.of(read, output, patch), 0, false, false);
    assertThat(((Json.Obj) rewritten.messages().get(1)).text("output"))
        .startsWith("[Read content stale: /work/src/A.java")
        .doesNotContain("hash=");
  }

  @ParameterizedTest
  @EnumSource
  void withheld_text_is_added_once_and_then_repeated(final ApiFormat format) {
    try (RequestCompressor compressor = compressor(CompressionMode.CACHE)) {
      final List<Json> messages = conversation(format, 1);
      final List<Json> first =
          compressor
              .compress(
                  format,
                  request(format, messages),
                  Optional.of(RETRIEVAL),
                  call -> call.equals("call_0") ? Optional.of("the original") : Optional.empty())
              .request()
              .list(format.history());
      assertThat(JsonWriter.COMPACT.write(first.getLast())).contains("\\n\\nthe original");
      assertThat(compress(compressor, format, conversation(format, 2)).subList(0, 3))
          .isEqualTo(first);
    }
  }

  @Test
  void savings_are_counted_for_the_whole_request() {
    try (RequestCompressor compressor = compressor(CompressionMode.CACHE)) {
      final Json.Obj request = request(ApiFormat.CHAT, conversation(ApiFormat.CHAT, 2));
      final RequestCompressor.Result first =
          compressor.compress(
              ApiFormat.CHAT, request, Optional.of(RETRIEVAL), call -> Optional.empty());
      final RequestCompressor.Result again =
          compressor.compress(
              ApiFormat.CHAT, request, Optional.of(RETRIEVAL), call -> Optional.empty());
      assertThat(first.saved()).isPositive().isLessThan(first.tokens());
      assertThat(again.saved()).isEqualTo(first.saved());
      assertThat(first.steps()).containsEntry("log", 1);
      assertThat(again.steps()).isEmpty();
    }
  }
}
