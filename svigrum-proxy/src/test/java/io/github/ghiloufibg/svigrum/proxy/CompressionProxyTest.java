package io.github.ghiloufibg.svigrum.proxy;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.ghiloufibg.svigrum.core.Settings;
import io.github.ghiloufibg.svigrum.core.json.Json;
import io.github.ghiloufibg.svigrum.core.json.JsonReader;
import io.github.ghiloufibg.svigrum.core.json.JsonWriter;
import io.github.ghiloufibg.svigrum.metrics.RequestLog;
import io.github.ghiloufibg.svigrum.metrics.RequestRecord;
import io.github.ghiloufibg.svigrum.metrics.Usage;
import io.github.ghiloufibg.svigrum.testkit.FakeProvider;
import io.github.ghiloufibg.svigrum.testkit.Reply;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.zip.GZIPOutputStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CompressionProxyTest {
  private static final Pattern MARKER = Pattern.compile("hash=([0-9a-f]{24})");
  private static final String LOG_TEXT =
      IntStream.range(0, 400)
          .mapToObj(i -> (i == 200 ? "ERROR: broken" : "INFO compiling file") + i + ".c")
          .collect(Collectors.joining("\n"));

  @TempDir private Path home;
  private final HttpClient client = HttpClient.newHttpClient();
  private FakeProvider provider;
  private ProxyServer proxy;

  @BeforeEach
  void startServers() {
    provider = FakeProvider.start();
    final Settings settings =
        Settings.of(
            Map.of(
                "SVIGRUM_DISABLE_KOMPRESS",
                "1",
                "SVIGRUM_HOME",
                home.toString(),
                "SVIGRUM_DETECT_BACKEND",
                "regex"));
    proxy =
        ProxyServer.start(
            ProxyConfig.from(settings).withPort(0).withOpenAiUrl(provider.url()), settings);
  }

  @AfterEach
  void stopServers() {
    proxy.close();
    provider.close();
  }

  private HttpResponse<String> post(final String path, final String body, final String... headers)
      throws IOException, InterruptedException {
    final HttpRequest.Builder request =
        HttpRequest.newBuilder(uri(path)).POST(HttpRequest.BodyPublishers.ofString(body));
    if (headers.length > 0) {
      request.headers(headers);
    }
    return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
  }

  private URI uri(final String path) {
    return URI.create("http://127.0.0.1:" + proxy.port() + path);
  }

  private HttpResponse<String> get(final String path) throws IOException, InterruptedException {
    return client.send(
        HttpRequest.newBuilder(uri(path)).build(), HttpResponse.BodyHandlers.ofString());
  }

  private static String chat(final String question) {
    final Json.Obj call =
        Json.object(
            "id",
            Json.of("c1"),
            "type",
            Json.of("function"),
            "function",
            Json.object(
                "name", Json.of("bash"), "arguments", Json.of("{\"command\":\"make all\"}")));
    return JsonWriter.COMPACT.write(
        Json.object(
            "model",
            Json.of("gpt-5"),
            "messages",
            Json.array(
                Json.object("role", Json.of("system"), "content", Json.of("You are an agent.")),
                Json.object("role", Json.of("user"), "content", Json.of(question)),
                Json.object(
                    "role",
                    Json.of("assistant"),
                    "content",
                    Json.NULL,
                    "tool_calls",
                    Json.array(call)),
                Json.object(
                    "role",
                    Json.of("tool"),
                    "tool_call_id",
                    Json.of("c1"),
                    "content",
                    Json.of(LOG_TEXT))),
            "tools",
            Json.array(
                Json.object(
                    "type",
                    Json.of("function"),
                    "function",
                    Json.object("name", Json.of("bash"), "parameters", Json.object())))));
  }

  private String lastForwarded() {
    return new String(provider.requests().getLast().body(), UTF_8);
  }

  private static Reply answer(final int outputTokens) {
    return new Reply.Raw(200, Map.of("Content-Type", "application/json"), answerBody(outputTokens));
  }

  private static byte[] answerBody(final int outputTokens) {
    return ("{\"choices\":[{\"index\":0,\"message\":{\"role\":\"assistant\",\"content\":\"ok\"}}],"
            + "\"usage\":{\"completion_tokens\":"
            + outputTokens
            + ",\"completion_tokens_details\":{\"reasoning_tokens\":10}}}")
        .getBytes(UTF_8);
  }

  @Test
  void originals_are_given_to_this_machine() throws Exception {
    provider.reply(answer(20));
    post("/v1/chat/completions", chat("Why?"));
    final Matcher marker = MARKER.matcher(lastForwarded());
    assertThat(marker.find()).isTrue();
    final String key = marker.group(1);

    final HttpResponse<String> found = get("/v1/retrieve/" + key);
    assertThat(JsonReader.readObject(found.body().getBytes(UTF_8)).text("original_content"))
        .isEqualTo(LOG_TEXT);
    assertThat(post("/v1/retrieve", "{\"hash\":\"" + key + "\"}").body()).isEqualTo(found.body());
    assertThat(get("/v1/retrieve/0123456789ab").statusCode()).isEqualTo(404);
    assertThat(post("/v1/retrieve", "nonsense").statusCode()).isEqualTo(404);
    assertThat(get("/v1/retrieve/stats").body()).contains("\"entry_count\":1");
  }

  @Test
  void a_request_can_opt_out() throws Exception {
    final String body = chat("Why?");
    post("/v1/chat/completions", body, "X-Svigrum-Bypass", "true");
    assertThat(lastForwarded()).isEqualTo(body);
    post("/v1/chat/completions", body, "X-Headroom-Bypass", "TRUE");
    assertThat(lastForwarded()).isEqualTo(body);
    assertThat(recorded(0)).isEmpty();
  }

  @Test
  void a_provider_may_compress_its_answer_unasked() throws Exception {
    final ByteArrayOutputStream zipped = new ByteArrayOutputStream();
    try (GZIPOutputStream out = new GZIPOutputStream(zipped)) {
      out.write(answerBody(20));
    }
    provider.reply(
        new Reply.Raw(
            200,
            Map.of("Content-Type", "application/json", "Content-Encoding", "gzip"),
            zipped.toByteArray()));
    final HttpResponse<String> response = post("/v1/chat/completions", chat("Why?"));
    assertThat(response.headers().firstValue("content-encoding")).isEmpty();
    assertThat(response.body()).contains("\"content\":\"ok\"");
  }

  @Test
  void figures_are_recorded_without_any_content() throws Exception {
    provider.reply(answer(20), new Reply.Raw(400, Map.of(), new byte[0]));
    post("/v1/chat/completions", chat("A very secret question"));
    post("/v1/chat/completions", chat("A question that fails"));

    final List<RequestRecord> entries = recorded(1);
    assertThat(entries).hasSize(1);
    final RequestRecord entry = entries.getFirst();
    assertThat(entry.model()).isEqualTo("gpt-5");
    assertThat(entry.saved()).isPositive().isLessThan(entry.tokens());
    assertThat(entry.steps()).containsEntry("log", 1);
    assertThat(entry.answer()).isEmpty();
    try (var files = Files.walk(home)) {
      for (final Path file : files.filter(Files::isRegularFile).toList()) {
        assertThat(file).content().doesNotContain("secret", "agent", "compiling", "ERROR");
      }
    }
  }

  @Test
  void steering_can_be_switched_on_while_the_proxy_runs() throws Exception {
    provider.rule(request -> answer(25));
    post("/v1/chat/completions", chat("First"));
    final String unsteered = lastForwarded();
    assertThat(unsteered).doesNotContain("output_shaping");

    final HttpResponse<String> changed =
        post(
            "/admin/runtime-env",
            "{\"SVIGRUM_OUTPUT_SHAPER\":\"1\",\"HEADROOM_VERBOSITY_LEVEL\":\"1\",\"PATH\":\"x\","
                + "\"SVIGRUM_OUTPUT_HOLDOUT\":0.5}");
    assertThat(changed.body())
        .isEqualTo(
            "{\"applied\":{\"SVIGRUM_OUTPUT_SHAPER\":\"1\",\"HEADROOM_VERBOSITY_LEVEL\":\"1\"},"
                + "\"runtime_env\":{\"SVIGRUM_OUTPUT_SHAPER\":\"1\","
                + "\"SVIGRUM_VERBOSITY_LEVEL\":\"1\",\"SVIGRUM_OUTPUT_HOLDOUT\":null}}");

    post("/v1/chat/completions", chat("First"));
    assertThat(lastForwarded()).as("a conversation keeps what it began with").isEqualTo(unsteered);
    post("/v1/chat/completions", chat("Second"));
    assertThat(lastForwarded()).contains("You are an agent.\\n\\n<headroom_output_shaping>");

    assertThat(recorded(3))
        .extracting(entry -> entry.answer().map(RequestRecord.Answer::tokens).orElse(0))
        .containsExactly(0, 0, 15);
  }

  @Test
  void only_valid_changes_of_settings_are_accepted() throws Exception {
    assertThat(post("/admin/runtime-env", "[]").statusCode()).isEqualTo(400);
    assertThat(get("/admin/runtime-env").statusCode()).isEqualTo(405);
    assertThat(post("/admin/runtime-env", "{}", "Origin", "https://evil.example").statusCode())
        .isEqualTo(403);
  }

  @Test
  void held_out_conversations_are_not_steered_but_measured() throws Exception {
    provider.rule(request -> answer(30));
    post(
        "/admin/runtime-env", "{\"SVIGRUM_OUTPUT_SHAPER\":\"1\",\"SVIGRUM_OUTPUT_HOLDOUT\":\"1\"}");
    post("/v1/chat/completions", chat("Anything"));
    assertThat(lastForwarded()).doesNotContain("output_shaping");
    assertThat(recorded(1).getFirst().answer())
        .contains(new RequestRecord.Answer(true, "gpt|unknown|s|tools", 20));
  }

  @Test
  void the_project_and_what_the_provider_charges_for_are_recorded() throws Exception {
    provider.reply(paidAnswer());
    post("/p/my%20shop/v1/chat/completions", chat("Why?"));
    final RequestRecord entry = recorded(1).getFirst();
    assertThat(entry.project()).isEqualTo("my shop");
    assertThat(entry.usage()).contains(new Usage(400_000, 600_000, 0, 0, 1000));
  }

  /** The proxy writes the figures after the end of an answer, which the agent may see first. */
  private List<RequestRecord> recorded(final int count) throws InterruptedException {
    final Instant end = Instant.now().plusSeconds(10);
    List<RequestRecord> entries = new RequestLog(home).since(Instant.EPOCH);
    while (entries.size() < count && Instant.now().isBefore(end)) {
      Thread.sleep(5);
      entries = new RequestLog(home).since(Instant.EPOCH);
    }
    return entries;
  }

  private static Reply paidAnswer() {
    return new Reply.Raw(
        200,
        Map.of("Content-Type", "application/json"),
        ("{\"choices\":[],\"usage\":{\"prompt_tokens\":1000000,\"completion_tokens\":1000,"
                + "\"prompt_tokens_details\":{\"cached_tokens\":600000}}}")
            .getBytes(UTF_8));
  }

  @Test
  void the_dashboard_is_served_to_this_machine_only() throws Exception {
    provider.reply(paidAnswer());
    post("/p/shop/v1/chat/completions", chat("Why?"));
    recorded(1);
    final HttpResponse<String> page = get("/dashboard");
    assertThat(page.body()).contains("<title>Svigr\u00fam savings</title>").doesNotContain("http");
    assertThat(page.headers().firstValue("Content-Security-Policy").orElse(""))
        .startsWith("default-src 'none'");
    assertThat(get("/dashboard/page.js").statusCode()).isEqualTo(200);
    assertThat(get("/dashboard/page.css").statusCode()).isEqualTo(200);
    assertThat(get("/dashboard/data?days=7").body()).contains("\"by_project\":{\"shop\":{");
    assertThat(get("/dashboard/other").statusCode()).isEqualTo(404);
    assertThat(post("/dashboard/data", "{}").statusCode()).isEqualTo(405);
  }

  @Test
  void a_used_up_budget_stops_requests_even_uncompressed_ones() throws Exception {
    provider.rule(request -> paidAnswer());
    final Settings settings =
        Settings.of(
            Map.of(
                "SVIGRUM_DISABLE_KOMPRESS", "1",
                "SVIGRUM_HOME", home.toString(),
                "SVIGRUM_DETECT_BACKEND", "regex",
                "SVIGRUM_BUDGET", "0.10"));
    proxy.close();
    proxy =
        ProxyServer.start(
            ProxyConfig.from(settings).withPort(0).withOpenAiUrl(provider.url()), settings);
    assertThat(post("/v1/chat/completions", chat("Why?"), "X-Svigrum-Bypass", "true").statusCode())
        .isEqualTo(200);
    assertThat(recorded(1)).hasSize(1);
    Thread.sleep(2100);
    final HttpResponse<String> refused = post("/v1/chat/completions", chat("Again"));
    assertThat(refused.statusCode()).isEqualTo(429);
    assertThat(refused.body()).contains("budget_exceeded", "daily budget of $0.10");
    assertThat(provider.requests()).hasSize(1);
  }
}
