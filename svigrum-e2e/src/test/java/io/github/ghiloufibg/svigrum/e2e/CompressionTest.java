package io.github.ghiloufibg.svigrum.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.ghiloufibg.svigrum.core.json.Json;
import io.github.ghiloufibg.svigrum.core.json.JsonReader;
import io.github.ghiloufibg.svigrum.core.json.JsonWriter;
import io.github.ghiloufibg.svigrum.testkit.FakeAgent;
import io.github.ghiloufibg.svigrum.testkit.FakeProvider;
import io.github.ghiloufibg.svigrum.testkit.RecordedRequest;
import io.github.ghiloufibg.svigrum.testkit.Reply;
import io.github.ghiloufibg.svigrum.testkit.WireFormat;
import io.github.ghiloufibg.svigrum.transforms.ModelTokens;
import io.github.ghiloufibg.svigrum.transforms.TokenCounter;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

class CompressionTest {
  private static final int TURNS = 30;
  private static final Pattern MARKER = Pattern.compile("hash=([0-9a-f]{12,24})");
  private static final String TOOL = "headroom_retrieve";

  @TempDir private Path folder;
  private FakeProvider provider;
  private RunningProxy proxy;

  @BeforeEach
  void startServers() throws IOException {
    provider = FakeProvider.start();
    proxy = RunningProxy.start(provider.url(), folder);
  }

  @AfterEach
  void stopServers() {
    proxy.close();
    provider.close();
  }

  static Stream<Arguments> formats() {
    return Stream.of(WireFormat.values())
        .flatMap(format -> Stream.of(true, false).map(stream -> Arguments.of(format, stream)));
  }

  private FakeAgent agent(
      final WireFormat format,
      final boolean streaming,
      final Map<String, Function<String, String>> tools) {
    return new FakeAgent(
        proxy.url(),
        format,
        streaming,
        Map.of("User-Agent", "copilot-agent-runtime/1.0.129", "Authorization", "Bearer sk-x"),
        tools);
  }

  private static String buildLog(final int seed) {
    return IntStream.range(0, 400)
        .mapToObj(
            i ->
                i % 200 == 123
                    ? "ERROR: src/module"
                        + seed
                        + "_"
                        + i
                        + ".c: undefined reference to 'x"
                        + i
                        + "'"
                    : "[" + i + "/400] INFO compiling src/module" + seed + "_" + i + ".c")
        .collect(Collectors.joining("\n"));
  }

  private static List<Json> history(final RecordedRequest request) {
    final Json.Obj body = request.json();
    return body.list(body.get("input") == null ? "messages" : "input");
  }

  @ParameterizedTest
  @MethodSource("formats")
  void a_long_session_is_compressed_without_changing_what_was_sent(
      final WireFormat format, final boolean streaming) throws Exception {
    provider.reply(
        Stream.concat(
                IntStream.range(1, TURNS)
                    .mapToObj(i -> Reply.call("c" + i, "bash", "{\"command\":\"make " + i + "\"}")),
                Stream.of(Reply.text("Done")))
            .toArray(Reply[]::new));
    final AtomicInteger builds = new AtomicInteger();
    final FakeAgent agent =
        agent(format, streaming, Map.of("bash", arguments -> buildLog(builds.incrementAndGet())));
    assertThat(agent.run("Fix the build")).isEqualTo("Done");

    final List<RecordedRequest> requests = provider.requests();
    assertThat(requests).hasSize(TURNS);
    for (int i = 1; i < TURNS; i++) {
      final List<Json> before = history(requests.get(i - 1));
      assertThat(history(requests.get(i)).subList(0, before.size())).isEqualTo(before);
      assertThat(requests.get(i).json().get("tools"))
          .isEqualTo(requests.getFirst().json().get("tools"));
    }
    final RecordedRequest last = requests.getLast();
    assertThat(last.body().length).isLessThan(agent.sent().getLast().length / 4);
    final String text = JsonWriter.COMPACT.write(last.json());
    for (int build = 1; build < TURNS; build++) {
      assertThat(text).contains("src/module" + build + "_123.c: undefined reference");
      assertThat(text).contains("src/module" + build + "_323.c: undefined reference");
    }
    assertThat(stats()).contains("\"input_tokens_saved\":").doesNotContain("saved\":0,");
  }

  /** An agent can only edit a file if it sees every character of it. */
  @ParameterizedTest
  @MethodSource("formats")
  void files_arrive_complete_before_and_after_an_edit(
      final WireFormat format, final boolean streaming) {
    final String before =
        IntStream.range(0, 300)
            .mapToObj(i -> "    int field" + i + " = compute(" + i * 7 + ");  // step " + i)
            .collect(Collectors.joining("\n", "class Steps {\n", "\n}\n"));
    final String after = before.replace("compute(700)", "compute(701)");
    final Iterator<String> reads = List.of(before, after).iterator();
    provider.reply(
        Reply.call("c1", "bash", "{\"command\":\"cat src/Steps.java\"}"),
        Reply.call("c2", "edit", "{\"path\":\"src/Steps.java\",\"old_str\":\"700\"}"),
        Reply.call("c3", "bash", "{\"command\":\"cat src/Steps.java\"}"),
        Reply.text("Done"));
    final FakeAgent agent =
        agent(
            format,
            streaming,
            Map.of("bash", ignored -> reads.next(), "edit", ignored -> "The file was updated"));
    assertThat(agent.run("Change step 100")).isEqualTo("Done");

    final List<RecordedRequest> requests = provider.requests();
    assertThat(texts(history(requests.get(1)).getLast())).contains(before);
    assertThat(texts(history(requests.get(2)).getLast())).contains("The file was updated");
    final List<String> seen =
        history(requests.get(3)).stream().flatMap(CompressionTest::textsOf).toList();
    assertThat(seen).contains(before);
    assertThat(texts(history(requests.get(3)).getLast())).contains(after);
  }

  private static List<String> texts(final Json value) {
    return textsOf(value).toList();
  }

  private static Stream<String> textsOf(final Json value) {
    return switch (value) {
      case Json.Str(final String text) -> Stream.of(text);
      case Json.Arr(final List<Json> items) -> items.stream().flatMap(CompressionTest::textsOf);
      case Json.Obj(final Map<String, Json> members) ->
          members.values().stream().flatMap(CompressionTest::textsOf);
      default -> Stream.empty();
    };
  }

  /** Counts the tokens of all texts in the recorded requests, and compares with the report. */
  @ParameterizedTest
  @MethodSource("formats")
  void reported_savings_are_the_tokens_that_were_not_sent(
      final WireFormat format, final boolean streaming) throws Exception {
    provider.reply(
        Reply.call("c1", "bash", "{\"command\":\"make 1\"}"),
        Reply.call("c2", "bash", "{\"command\":\"make 2\"}"),
        Reply.text("Done"));
    final FakeAgent agent = agent(format, streaming, Map.of("bash", arguments -> buildLog(1)));
    agent.run("Fix the build");

    final int sent = agent.sent().stream().mapToInt(CompressionTest::tokens).sum();
    final int forwarded =
        provider.requests().stream()
            .map(RecordedRequest::body)
            .mapToInt(CompressionTest::tokens)
            .sum();
    final Json.Obj total = (Json.Obj) report("savings", "--json").get("total");
    assertThat(total.get("requests")).isEqualTo(Json.of(3));
    assertThat(total.get("input_tokens")).isEqualTo(Json.of(sent));
    assertThat(total.get("input_tokens_saved")).isEqualTo(Json.of(sent - forwarded));
    final Json.Obj latency = (Json.Obj) report("perf", "--json").get("total");
    assertThat(latency.get("requests")).isEqualTo(Json.of(3));
  }

  private static int tokens(final byte[] body) {
    final Json.Obj request = JsonReader.readObject(body);
    final TokenCounter counter = ModelTokens.of(request.text("model"));
    final Json history = request.get(request.get("input") == null ? "messages" : "input");
    final Json prompt = request.get(request.get("input") == null ? "system" : "instructions");
    return counter.count(JsonWriter.COMPACT.write(request.get("tools")))
        + textTokens(history, counter)
        + (prompt == null ? 0 : textTokens(prompt, counter));
  }

  private static int textTokens(final Json value, final TokenCounter counter) {
    return switch (value) {
      case Json.Str(final String text) -> counter.count(text);
      case Json.Arr(final List<Json> items) ->
          items.stream().mapToInt(item -> textTokens(item, counter)).sum();
      case Json.Obj(final Map<String, Json> members) ->
          members.entrySet().stream()
              .mapToInt(member -> textTokens(member.getValue(), counter))
              .sum();
      default -> 0;
    };
  }

  private Json.Obj report(final String... arguments) throws IOException {
    final ProcessBuilder builder = new ProcessBuilder(RunningProxy.command(arguments));
    builder.environment().put("SVIGRUM_HOME", folder.toString());
    return JsonReader.readObject(builder.start().getInputStream().readAllBytes());
  }

  private String stats() throws IOException, InterruptedException {
    return HttpClient.newHttpClient()
        .send(
            HttpRequest.newBuilder(URI.create(proxy.url() + "/stats")).build(),
            HttpResponse.BodyHandlers.ofString())
        .body();
  }

  /** The model wants the original as soon as it sees a marker, and is content once it has it. */
  private Reply curious(final RecordedRequest request, final String wanted) {
    final List<Json> history = history(request);
    final String last = JsonWriter.COMPACT.write(history.getLast());
    final Matcher marker = MARKER.matcher(last);
    if (last.contains(wanted)) {
      return Reply.text("Found it");
    }
    return marker.find()
        ? Reply.call("r" + history.size(), TOOL, "{\"hash\":\"" + marker.group(1) + "\"}")
        : Reply.call("c" + history.size(), "bash", "{\"command\":\"curl http://api/items\"}");
  }

  @ParameterizedTest
  @MethodSource("formats")
  void the_model_gets_the_original_and_the_agent_does_not_notice(
      final WireFormat format, final boolean streaming) {
    final String wanted = "compiling src/module1_77.c";
    provider.rule(request -> curious(request, wanted));
    final FakeAgent agent = agent(format, streaming, Map.of("bash", arguments -> buildLog(1)));
    assertThat(agent.run("Was module 77 compiled?")).isEqualTo("Found it");

    assertThat(agent.sent()).hasSize(2);
    assertThat(provider.requests()).hasSize(3);
    assertThat(String.join("\n", agent.received())).doesNotContain(TOOL);
    final String compressed = JsonWriter.COMPACT.write(provider.requests().get(1).json());
    assertThat(compressed).contains("undefined reference to 'x323'").doesNotContain(wanted);
  }

  @ParameterizedTest
  @MethodSource("formats")
  void a_long_list_keeps_what_is_unusual(final WireFormat format, final boolean streaming) {
    final String items =
        IntStream.range(0, 2000)
            .mapToObj(
                i ->
                    "{\"id\":"
                        + i
                        + ",\"state\":\""
                        + (i == 1234 ? "failed" : "ok")
                        + "\",\"note\":\"value of item "
                        + i
                        + "\""
                        + (i == 1234 ? ",\"error\":\"disk full\"" : "")
                        + "}")
            .collect(Collectors.joining(",", "[", "]"));
    provider.reply(Reply.call("c1", "bash", "{\"command\":\"curl http://api\"}"), Reply.text("ok"));
    agent(format, streaming, Map.of("bash", arguments -> items)).run("Which item failed?");
    final RecordedRequest last = provider.requests().getLast();
    assertThat(JsonWriter.COMPACT.write(last.json())).contains("disk full");
    assertThat(last.body().length).isLessThan(items.length() * 2 / 3);
  }
}
