package io.github.ghiloufibg.svigrum.ccr;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.ghiloufibg.svigrum.core.ApiFormat;
import io.github.ghiloufibg.svigrum.core.json.Json;
import io.github.ghiloufibg.svigrum.core.json.JsonReader;
import io.github.ghiloufibg.svigrum.core.json.JsonWriter;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Queue;
import java.util.Random;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

class ToolLoopTest {
  private static final String KEY = "0123456789abcdef01234567";
  private static final String ORIGINAL = "all lines — even \"quoted\" ones\n";

  private final OriginalStore store =
      new OriginalStore(
          OriginalStore.DEFAULT_LIFETIME,
          OriginalStore.DEFAULT_ENTRIES,
          Clock.systemUTC(),
          Optional.empty());
  private final ToolLoop loop = new ToolLoop(store);
  private final Queue<ToolLoop.Answer> script = new ArrayDeque<>();
  private final List<Json.Obj> sent = new ArrayList<>();

  @BeforeEach
  void storeOriginal() {
    store.store(Map.of(KEY, ORIGINAL));
  }

  private static Json.Obj json(final String text) {
    return JsonReader.readObject(text.replace('\'', '"').getBytes(StandardCharsets.UTF_8));
  }

  private static String events(final String... data) {
    return List.of(data).stream()
        .map(
            text -> {
              if (text.startsWith("[")) {
                return "data: " + text + "\n\n";
              }
              final Json.Obj event = json(text);
              final String type = event.text("type");
              return (type == null ? "" : "event: " + type + "\n")
                  + "data: "
                  + text.replace('\'', '"')
                  + "\n\n";
            })
        .collect(Collectors.joining());
  }

  /** Hands out a stream in pieces of random size. */
  private static InputStream split(final String text, final int seed) {
    final Random random = new Random(seed);
    return new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8)) {
      @Override
      public synchronized int read(final byte[] target, final int offset, final int length) {
        return super.read(target, offset, Math.min(length, 1 + random.nextInt(9)));
      }
    };
  }

  private void willAnswer(final int status, final String text, final int seed) {
    script.add(new ToolLoop.Answer(status, split(text, seed)));
  }

  private String stream(final ApiFormat format, final String first, final int seed)
      throws IOException {
    final ByteArrayOutputStream agent = new ByteArrayOutputStream();
    loop.stream(format, request(format), loop.retrieval(), split(first, seed), agent, this::send);
    return agent.toString(StandardCharsets.UTF_8);
  }

  private ToolLoop.Answer send(final Json.Obj request) {
    sent.add(request);
    return script.remove();
  }

  private static Json.Obj request(final ApiFormat format) {
    return Json.object(
        "stream",
        Json.of(true),
        "store",
        Json.of(false),
        format.history(),
        Json.array(Json.object("role", Json.of("user"), "content", Json.of("Go"))));
  }

  private List<String> addedToHistory(final ApiFormat format) {
    final List<Json> history = sent.getLast().list(format.history());
    return history.subList(1, history.size()).stream().map(JsonWriter.COMPACT::write).toList();
  }

  private static String written(final String text) {
    return JsonWriter.COMPACT.write(json(text));
  }

  // Chat completions

  private static String chunk(final String delta, final String reason) {
    return "{'id':'a','model':'m','choices':[{'index':0,'delta':"
        + delta
        + ",'finish_reason':"
        + reason
        + "}]}";
  }

  private static String callChunk(
      final int index, final String id, final String name, final String arguments) {
    return chunk(
        "{'tool_calls':[{'index':"
            + index
            + ",'id':'"
            + id
            + "','type':'function','function':{'name':'"
            + name
            + "','arguments':'"
            + arguments
            + "'}}]}",
        "null");
  }

  private static String argumentsChunk(final int index, final String escaped) {
    return chunk(
        "{'tool_calls':[{'index':" + index + ",'function':{'arguments':'" + escaped + "'}}]}",
        "null");
  }

  @ParameterizedTest
  @ValueSource(ints = {1, 2, 3, 4, 5})
  void a_chat_goes_on_after_a_retrieval(final int seed) throws IOException {
    final String first =
        events(
            chunk("{'role':'assistant','content':'Let me look. '}", "null"),
            callChunk(0, "r", RetrievalTool.NAME, ""),
            argumentsChunk(0, "{\\'hash\\':"),
            argumentsChunk(0, "\\'" + KEY + "\\'}"),
            chunk("{}", "'tool_calls'"),
            "{'id':'a','choices':[],'usage':{'prompt_tokens':1}}",
            "[DONE]");
    willAnswer(
        200,
        events(
            "{'id':'b','model':'m','choices':[{'index':0,'delta':{'role':'assistant','content':'Found'},'finish_reason':null}]}",
            chunk("{}", "'stop'"),
            "{'id':'a','choices':[],'usage':{'prompt_tokens':2}}",
            "[DONE]"),
        seed + 100);

    assertThat(stream(ApiFormat.CHAT, first, seed))
        .isEqualTo(
            events(
                chunk("{'role':'assistant','content':'Let me look. '}", "null"),
                chunk("{'content':'Found'}", "null"),
                chunk("{}", "'stop'"),
                "{'id':'a','choices':[],'usage':{'prompt_tokens':2}}",
                "[DONE]"));
    assertThat(sent).hasSize(1);
    assertThat(addedToHistory(ApiFormat.CHAT))
        .containsExactly(
            written(
                "{'role':'assistant','content':'Let me look. ','tool_calls':[{'id':'r','type':'function','function':{'name':'headroom_retrieve','arguments':'{\\'hash\\':\\'"
                    + KEY
                    + "\\'}'}}]}"),
            JsonWriter.COMPACT.write(
                Json.object(
                    "role",
                    Json.of("tool"),
                    "tool_call_id",
                    Json.of("r"),
                    "content",
                    Json.of(ORIGINAL))));
  }

  @Test
  void a_chat_with_other_calls_is_left_to_the_agent() throws IOException {
    final String first =
        events(
            callChunk(0, "r", RetrievalTool.NAME, "{\\'hash\\':\\'" + KEY + "\\'}"),
            callChunk(1, "b", "bash", "{}"),
            chunk("{}", "'tool_calls'"),
            "[DONE]");
    assertThat(stream(ApiFormat.CHAT, first, 1))
        .isEqualTo(events(callChunk(0, "b", "bash", "{}"), chunk("{}", "'tool_calls'"), "[DONE]"));
    assertThat(sent).isEmpty();
    assertThat(loop.additions("b"))
        .hasValue("[Result of headroom_retrieve({\"hash\":\"" + KEY + "\"})]\n" + ORIGINAL);
    assertThat(loop.additions("c")).isEmpty();
  }

  @Test
  void a_call_that_changes_something_runs_once() throws IOException {
    final AtomicInteger calls = new AtomicInteger();
    final OwnTools tools =
        loop.retrieval()
            .and(new OwnTools(Map.of("save", arguments -> "saved " + calls.incrementAndGet())));
    final String first =
        events(
            callChunk(0, "s", "save", "{}"),
            callChunk(1, "b", "bash", "{}"),
            chunk("{}", "'tool_calls'"),
            "[DONE]");
    final ByteArrayOutputStream agent = new ByteArrayOutputStream();
    loop.stream(ApiFormat.CHAT, request(ApiFormat.CHAT), tools, split(first, 1), agent, this::send);
    assertThat(agent.toString(StandardCharsets.UTF_8)).contains("bash").doesNotContain("save");
    assertThat(loop.additions("b")).hasValue("[Result of save({})]\nsaved 1");
    assertThat(loop.additions("b")).hasValue("[Result of save({})]\nsaved 1");
  }

  @Test
  void a_call_whose_name_comes_late_is_forwarded_once_it_is_known() throws IOException {
    final String first =
        events(
            callChunk(0, "b", "", ""),
            chunk("{'tool_calls':[{'index':0,'function':{'name':'bash'}}]}", "null"),
            argumentsChunk(0, "{}"),
            chunk("{}", "'tool_calls'"),
            "[DONE]");
    assertThat(stream(ApiFormat.CHAT, first, 1)).contains("\"id\":\"b\"", "\"name\":\"bash\"");
  }

  // Anthropic

  private static String block(final int index, final String block) {
    return "{'type':'content_block_start','index':" + index + ",'content_block':" + block + "}";
  }

  private static String delta(final int index, final String delta) {
    return "{'type':'content_block_delta','index':" + index + ",'delta':" + delta + "}";
  }

  private static String stop(final int index) {
    return "{'type':'content_block_stop','index':" + index + "}";
  }

  @ParameterizedTest
  @ValueSource(ints = {1, 2, 3, 4, 5})
  void an_anthropic_message_goes_on_after_a_retrieval(final int seed) throws IOException {
    final String start = "{'type':'message_start','message':{'id':'a','usage':{'input_tokens':1}}}";
    final String[] thought = {
      block(0, "{'type':'thinking','thinking':'','signature':''}"),
      delta(0, "{'type':'thinking_delta','thinking':'hm'}"),
      delta(0, "{'type':'signature_delta','signature':'xyz'}"),
      stop(0)
    };
    final String first =
        events(start)
            + events(thought)
            + events(
                block(1, "{'type':'tool_use','id':'r','name':'headroom_retrieve','input':{}}"),
                delta(1, "{'type':'input_json_delta','partial_json':'{\\'hash\\':'}"),
                delta(1, "{'type':'input_json_delta','partial_json':'\\'" + KEY + "\\'}'}"),
                stop(1),
                "{'type':'message_delta','delta':{'stop_reason':'tool_use'}}",
                "{'type':'message_stop'}");
    final String end =
        events(
            "{'type':'message_delta','delta':{'stop_reason':'end_turn'}}",
            "{'type':'message_stop'}");
    willAnswer(
        200,
        events(
                "{'type':'message_start','message':{'id':'b'}}",
                "{'type':'ping'}",
                block(0, "{'type':'text','text':''}"),
                delta(0, "{'type':'text_delta','text':'Found'}"),
                stop(0))
            + end,
        seed);

    assertThat(stream(ApiFormat.ANTHROPIC, first, seed))
        .isEqualTo(
            events(start)
                + events(thought)
                + events(
                    "{'type':'ping'}",
                    block(1, "{'type':'text','text':''}"),
                    delta(1, "{'type':'text_delta','text':'Found'}"),
                    stop(1))
                + end);
    assertThat(addedToHistory(ApiFormat.ANTHROPIC))
        .containsExactly(
            written(
                "{'role':'assistant','content':[{'type':'thinking','thinking':'hm','signature':'xyz'},{'type':'tool_use','id':'r','name':'headroom_retrieve','input':{'hash':'"
                    + KEY
                    + "'}}]}"),
            JsonWriter.COMPACT.write(
                Json.object(
                    "role",
                    Json.of("user"),
                    "content",
                    Json.array(
                        Json.object(
                            "type",
                            Json.of("tool_result"),
                            "tool_use_id",
                            Json.of("r"),
                            "content",
                            Json.of(ORIGINAL))))));
  }

  // Responses

  private static String item(
      final String kind, final int number, final int index, final String item) {
    return "{'type':'response.output_item."
        + kind
        + "','sequence_number':"
        + number
        + ",'output_index':"
        + index
        + ",'item':"
        + item
        + "}";
  }

  @ParameterizedTest
  @ValueSource(ints = {1, 2, 3, 4, 5})
  void a_response_goes_on_after_a_retrieval(final int seed) throws IOException {
    final String created =
        "{'type':'response.created','sequence_number':0,'response':{'id':'a','output':[]}}";
    final String reasoning = "{'type':'reasoning','id':'rs','encrypted_content':'x'}";
    final String call =
        "{'type':'function_call','id':'fc','call_id':'r','name':'headroom_retrieve','arguments':'{\\'hash\\':\\'"
            + KEY
            + "\\'}'}";
    final String first =
        events(
            created,
            item("added", 1, 0, "{'type':'reasoning','id':'rs'}"),
            item("done", 2, 0, reasoning),
            item("added", 3, 1, call),
            "{'type':'response.function_call_arguments.delta','sequence_number':4,'output_index':1,'delta':'x'}",
            item("done", 5, 1, call),
            "{'type':'response.completed','sequence_number':6,'response':{'id':'a','output':["
                + reasoning
                + ","
                + call
                + "]}}");
    final String message =
        "{'type':'message','role':'assistant','content':[{'type':'output_text','text':'Found'}]}";
    willAnswer(
        200,
        events(
            "{'type':'response.created','sequence_number':0,'response':{'id':'b','output':[]}}",
            item("added", 1, 0, "{'type':'message'}"),
            item("done", 2, 0, message),
            "{'type':'response.completed','sequence_number':3,'response':{'id':'b','output':["
                + message
                + "]}}"),
        seed);

    assertThat(stream(ApiFormat.RESPONSES, first, seed))
        .isEqualTo(
            events(
                created,
                item("added", 1, 0, "{'type':'reasoning','id':'rs'}"),
                item("added", 2, 1, "{'type':'message'}"),
                item("done", 3, 1, message),
                "{'type':'response.completed','sequence_number':4,'response':{'id':'b','output':["
                    + message
                    + "]}}"));
    assertThat(addedToHistory(ApiFormat.RESPONSES))
        .containsExactly(
            written("{'type':'reasoning','encrypted_content':'x'}"),
            written(call.replace("'id':'fc',", "")),
            JsonWriter.COMPACT.write(
                Json.object(
                    "type",
                    Json.of("function_call_output"),
                    "call_id",
                    Json.of("r"),
                    "output",
                    Json.of(ORIGINAL))));
  }

  @ParameterizedTest
  @EnumSource
  void other_streams_are_not_changed(final ApiFormat format) throws IOException {
    final String odd =
        switch (format) {
          case CHAT ->
              ": comment\r\n\r\ndata: {\"choices\": [{\"delta\": {\"content\": \"é\"}, \"index\": 0}]}\r\n\r\ndata: {broken\n\ndata: [DONE]";
          case RESPONSES ->
              "data: {\"type\": \"response.output_text.delta\", \"output_index\": 0}\n\n"
                      .replace(", \"output_index\": 0", "")
                  + "event: error\ndata: {\"type\": \"error\"}\n\n";
          case ANTHROPIC ->
              "event: message_start\ndata: {\"type\": \"message_start\"}\n\nevent: error\ndata: {\"type\": \"error\"}\n\n";
        };
    for (int seed = 0; seed < 20; seed++) {
      assertThat(stream(format, odd, seed)).isEqualTo(odd);
    }
  }

  @Test
  void an_original_that_does_not_fit_is_left_out() throws IOException {
    final String first =
        events(
            callChunk(0, "r", RetrievalTool.NAME, "{\\'hash\\':\\'" + KEY + "\\'}"),
            chunk("{}", "'tool_calls'"));
    willAnswer(400, "{'error':'too long'}", 1);
    willAnswer(200, events(chunk("{'content':'ok'}", "'stop'"), "[DONE]"), 1);
    assertThat(stream(ApiFormat.CHAT, first, 1)).contains("ok");
    assertThat(addedToHistory(ApiFormat.CHAT).getLast()).contains("does not fit");
  }

  @Test
  void a_provider_that_fails_during_a_retrieval_breaks_off_the_stream() {
    final String first =
        events(
            callChunk(0, "r", RetrievalTool.NAME, "{\\'hash\\':\\'" + KEY + "\\'}"),
            chunk("{}", "'tool_calls'"));
    willAnswer(503, "", 1);
    assertThatThrownBy(() -> stream(ApiFormat.CHAT, first, 1))
        .isInstanceOf(IOException.class)
        .hasMessageContaining("503");
  }

  @Test
  void a_model_that_only_retrieves_is_stopped() {
    final String endless =
        events(
            callChunk(0, "r", RetrievalTool.NAME, "{\\'hash\\':\\'" + KEY + "\\'}"),
            chunk("{}", "'tool_calls'"));
    for (int i = 0; i < 20; i++) {
      willAnswer(200, endless, i);
    }
    assertThatThrownBy(() -> stream(ApiFormat.CHAT, endless, 1)).isInstanceOf(IOException.class);
    assertThat(sent.get(3).members()).doesNotContainKey("tool_choice");
    assertThat(sent.get(4).text("tool_choice")).isEqualTo("none");
  }

  // Answers in one piece

  private static String answer(final ApiFormat format, final String text, final String... calls) {
    final StringBuilder parts = new StringBuilder();
    for (final String name : calls) {
      final String arguments = "{\\'hash\\':\\'" + KEY + "\\'}";
      parts
          .append(parts.isEmpty() ? "" : ",")
          .append(
              switch (format) {
                case CHAT ->
                    "{'id':'"
                        + name
                        + "','function':{'name':'"
                        + name
                        + "','arguments':'"
                        + arguments
                        + "'}}";
                case RESPONSES ->
                    "{'type':'function_call','call_id':'"
                        + name
                        + "','name':'"
                        + name
                        + "','arguments':'"
                        + arguments
                        + "'}";
                case ANTHROPIC ->
                    "{'type':'tool_use','id':'"
                        + name
                        + "','name':'"
                        + name
                        + "','input':{'hash':'"
                        + KEY
                        + "'}}";
              });
    }
    final String after = calls.length == 0 ? "" : "," + parts;
    return written(
        switch (format) {
          case CHAT ->
              "{'choices':[{'message':{'role':'assistant','content':'"
                  + text
                  + "'"
                  + (calls.length == 0 ? "" : ",'tool_calls':[" + parts + "]")
                  + "}}]}";
          case RESPONSES -> "{'output':[{'type':'message','text':'" + text + "'}" + after + "]}";
          case ANTHROPIC -> "{'content':[{'type':'text','text':'" + text + "'}" + after + "]}";
        });
  }

  private String complete(final ApiFormat format, final String first) throws IOException {
    final ToolLoop.Complete result =
        loop.complete(
            format,
            request(format),
            loop.retrieval(),
            first.getBytes(StandardCharsets.UTF_8),
            this::send);
    assertThat(result.status()).isEqualTo(200);
    return new String(result.body(), StandardCharsets.UTF_8);
  }

  @ParameterizedTest
  @EnumSource
  void a_complete_answer_goes_on_after_two_retrievals(final ApiFormat format) throws IOException {
    willAnswer(200, answer(format, "then ", RetrievalTool.NAME, RetrievalTool.NAME), 1);
    willAnswer(200, answer(format, "last", "bash"), 1);
    final String result = complete(format, answer(format, "first ", RetrievalTool.NAME));
    assertThat(result).doesNotContain(RetrievalTool.NAME).contains("bash");
    assertThat(result.replaceAll("[^a-z ]+", " ")).containsPattern("first .*then .*last");
    assertThat(sent).hasSize(2);
    final String original = JsonWriter.COMPACT.write(Json.of(ORIGINAL));
    assertThat(
            JsonWriter.COMPACT
                .write(sent.getLast())
                .split(java.util.regex.Pattern.quote(original), -1))
        .hasSize(4);
  }

  @ParameterizedTest
  @EnumSource
  void a_complete_answer_with_other_calls_is_left_to_the_agent(final ApiFormat format)
      throws IOException {
    assertThat(complete(format, answer(format, "a", RetrievalTool.NAME, "bash")))
        .isEqualTo(answer(format, "a", "bash"));
    assertThat(loop.additions("bash")).isPresent();
  }

  @ParameterizedTest
  @EnumSource
  void other_complete_answers_are_not_changed(final ApiFormat format) throws IOException {
    final String spaced = answer(format, "a", "bash").replace(",", " , ");
    assertThat(complete(format, spaced)).isEqualTo(spaced);
    assertThat(complete(format, "no JSON")).isEqualTo("no JSON");
  }

  @Test
  void the_agent_is_not_told_about_the_retrieval_tool() throws IOException {
    final String own = "{'type':'function','name':'bash'}";
    final String added = JsonWriter.COMPACT.write(RetrievalTool.definition(ApiFormat.RESPONSES));
    final String response = "{'output':[],'tools':[" + own + "%s]}";
    final String expected = JsonWriter.COMPACT.write(json(response.formatted("")));
    final String answer =
        JsonWriter.COMPACT.write(json(response.formatted(""))).replace("}]", "}," + added + "]");
    assertThat(complete(ApiFormat.RESPONSES, answer)).isEqualTo(expected);
    for (final String type : List.of("response.created", "response.completed")) {
      final String event =
          "event: " + type + "\ndata: {\"type\":\"" + type + "\",\"response\":%s}\n\n";
      assertThat(stream(ApiFormat.RESPONSES, event.formatted(answer), 1))
          .isEqualTo(event.formatted(expected));
    }
  }

  @Test
  void a_message_that_is_spread_over_choices_is_one_turn() throws IOException {
    willAnswer(200, answer(ApiFormat.CHAT, "end"), 1);
    final String first =
        written(
            "{'choices':[{'message':{'role':'assistant','content':'text '}},{'message':{'role':'assistant','content':null,'tool_calls':[{'id':'r','function':{'name':'headroom_retrieve','arguments':'{}'}}]}}]}");
    assertThat(complete(ApiFormat.CHAT, first)).isEqualTo(answer(ApiFormat.CHAT, "text end"));
    assertThat(addedToHistory(ApiFormat.CHAT).getFirst()).contains("text ", "tool_calls");
    assertThat(addedToHistory(ApiFormat.CHAT).getLast()).contains("Invalid hash");
  }
}
