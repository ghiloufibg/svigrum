package io.github.ghiloufibg.svigrum.mcp;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.ghiloufibg.svigrum.core.json.Json;
import io.github.ghiloufibg.svigrum.core.json.JsonReader;
import io.github.ghiloufibg.svigrum.core.json.JsonWriter;
import io.github.ghiloufibg.svigrum.metrics.RequestLog;
import io.github.ghiloufibg.svigrum.metrics.RequestRecord;
import io.github.ghiloufibg.svigrum.transforms.Models;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class McpServerTest {
  private static final int UNUSED_PORT = 1;
  private static final String LOG_TEXT =
      IntStream.range(0, 400)
          .mapToObj(i -> (i == 200 ? "ERROR: broken" : "INFO compiling file") + i + ".c")
          .collect(Collectors.joining("\n"));

  @TempDir private Path home;
  private ProxyLink proxy;
  private Tools tools;

  @BeforeEach
  void openTools() {
    proxy = new ProxyLink(UNUSED_PORT);
    tools = new Tools(proxy, Optional.of(new RequestLog(home)), Models.NONE);
  }

  @AfterEach
  void closeTools() {
    tools.close();
    proxy.close();
  }

  private List<Json.Obj> answers(final String... lines) throws IOException {
    final ByteArrayOutputStream output = new ByteArrayOutputStream();
    new McpServer(tools)
        .serve(new ByteArrayInputStream(String.join("\n", lines).getBytes(UTF_8)), output);
    return output.toString(UTF_8).lines().map(line -> (Json.Obj) JsonReader.read(line)).toList();
  }

  private Json.Obj call(final String tool, final Json.Obj arguments) throws IOException {
    final Json.Obj request =
        Json.object(
            "jsonrpc",
            Json.of("2.0"),
            "id",
            Json.of(1),
            "method",
            Json.of("tools/call"),
            "params",
            Json.object("name", Json.of(tool), "arguments", arguments));
    return answers(JsonWriter.COMPACT.write(request)).getFirst();
  }

  private static List<String> texts(final Json.Obj answer) {
    return ((Json.Obj) answer.get("result"))
        .list("content").stream().map(block -> ((Json.Obj) block).text("text")).toList();
  }

  @Test
  void a_client_can_connect_and_list_the_tools() throws IOException {
    final List<Json.Obj> answers =
        answers(
            "{\"jsonrpc\":\"2.0\",\"id\":0,\"method\":\"initialize\",\"params\":"
                + "{\"protocolVersion\":\"2025-03-26\",\"capabilities\":{}}}",
            "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}",
            "",
            "{\"jsonrpc\":\"2.0\",\"id\":\"a\",\"method\":\"tools/list\"}",
            "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"ping\"}");
    assertThat(answers).hasSize(3);
    assertThat(JsonWriter.COMPACT.write(answers.getFirst()))
        .contains("\"protocolVersion\":\"2025-03-26\"", "\"name\":\"svigrum\"");
    assertThat(((Json.Obj) answers.get(1).get("result")).list("tools"))
        .extracting(tool -> ((Json.Obj) tool).text("name"))
        .containsExactly("compress", "retrieve", "stats");
    assertThat(answers.get(1).get("id")).isEqualTo(Json.of("a"));
    assertThat(answers.get(2).get("result")).isEqualTo(Json.object());
  }

  @Test
  void a_text_is_compressed_and_given_back() throws IOException {
    final List<String> compressed =
        texts(call("compress", Json.object("content", Json.of(LOG_TEXT))));
    assertThat(compressed.getFirst()).contains("ERROR: broken200.c").hasSizeLessThan(2000);
    final String note = compressed.getLast();
    final String key = note.substring(note.length() - 24);
    assertThat(texts(call("retrieve", Json.object("hash", Json.of(key)))))
        .containsExactly(LOG_TEXT);
    assertThat(texts(call("stats", Json.object())).getFirst())
        .contains("\"compressions\":1", "\"proxy\":null");

    final RequestRecord entry = new RequestLog(home).since(Instant.EPOCH).getFirst();
    assertThat(entry.model()).isEqualTo("mcp");
    assertThat(entry.saved()).isPositive();
  }

  @Test
  void a_short_text_comes_back_unchanged() throws IOException {
    assertThat(texts(call("compress", Json.object("content", Json.of("hello")))).getFirst())
        .isEqualTo("hello");
    assertThat(new RequestLog(home).since(Instant.EPOCH)).isEmpty();
  }

  @Test
  void wrong_requests_are_answered_with_errors() throws IOException {
    assertThat(answers("{", "[]", "{\"id\":1,\"method\":\"resources/list\"}"))
        .extracting(answer -> ((Json.Obj) answer.get("error")).get("code"))
        .containsExactly(Json.of(-32700), Json.of(-32600), Json.of(-32601));
    assertThat(call("unknown", Json.object()).get("error")).isNotNull();
    for (final Json.Obj wrong :
        List.of(
            call("compress", Json.object()),
            call("retrieve", Json.object("hash", Json.of("../stats"))),
            call("retrieve", Json.object("hash", Json.of("0123456789ab"))))) {
      assertThat(((Json.Obj) wrong.get("result")).isTrue("isError")).isTrue();
    }
  }
}
