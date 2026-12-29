package io.github.ghiloufibg.svigrum.memory;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.ghiloufibg.svigrum.core.ApiFormat;
import io.github.ghiloufibg.svigrum.core.json.Json;
import io.github.ghiloufibg.svigrum.core.json.JsonReader;
import io.github.ghiloufibg.svigrum.core.json.JsonWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class MemoriesTest {
  private static final Pattern ID = Pattern.compile("\"memory_id\":\"(\\w+)\"");
  private static final String FACT = "The project stores its data in a PostgreSQL database";
  private static final String QUESTION =
      "<current_datetime>2026-01-01</current_datetime>\n\nWhich database holds our data?";

  @TempDir private Path home;
  @TempDir private Path project;
  private Memories memories;

  @BeforeEach
  void open() {
    memories = new Memories(home, Optional.empty(), Embedder.NONE);
  }

  private static Json.Obj json(final String text) {
    return JsonReader.readObject(text.getBytes(StandardCharsets.UTF_8));
  }

  private static Json message(final String role, final String text) {
    return Json.object("role", Json.of(role), "content", Json.of(text));
  }

  private Json.Obj request(final ApiFormat format, final Path folder, final Json... history) {
    final String prompt = "Work.\n* Current working directory: " + folder + "\n* Git: no";
    final Json.Obj request =
        Json.object(
            "tools",
            Json.array(format.tool("bash", "Runs", Json.object())),
            format.history(),
            new Json.Arr(List.of(history)));
    return switch (format) {
      case ANTHROPIC ->
          request.with(
              "system", Json.array(Json.object("type", Json.of("text"), "text", Json.of(prompt))));
      case RESPONSES -> request.with("instructions", Json.of(prompt));
      case CHAT ->
          request.with(
              "messages",
              new Json.Arr(
                  Stream.concat(Stream.of(message("system", prompt)), Arrays.stream(history))
                      .toList()));
    };
  }

  private String call(final String tool, final String arguments) {
    return memories
        .prepare(ApiFormat.CHAT, request(ApiFormat.CHAT, project, message("user", "Hi")))
        .orElseThrow()
        .tools()
        .get(tool)
        .apply(arguments);
  }

  private String save(final String text) {
    final Matcher id =
        ID.matcher(
            call("memory_save", JsonWriter.COMPACT.write(Json.object("content", Json.of(text)))));
    assertThat(id.find()).isTrue();
    return id.group(1);
  }

  private String sent(final ApiFormat format, final Path folder, final Json... history) {
    return JsonWriter.COMPACT.write(
        memories.prepare(format, request(format, folder, history)).orElseThrow().request());
  }

  @ParameterizedTest
  @EnumSource(ApiFormat.class)
  void what_was_saved_is_added_to_a_question_about_it(final ApiFormat format) {
    final String id = save(FACT);
    assertThat(sent(format, project, message("user", QUESTION)))
        .contains("1. [" + id + "] " + FACT, "READ-ONLY", "memory_save");
    assertThat(sent(format, project, message("user", "Write a poem"))).doesNotContain(FACT);
  }

  @Test
  void another_project_never_sees_it() {
    save(FACT);
    assertThat(sent(ApiFormat.CHAT, home, message("user", QUESTION))).doesNotContain(FACT);
  }

  @Test
  void a_question_looks_the_same_in_all_later_requests() {
    save(FACT);
    final Json question = message("user", QUESTION);
    final String first = sent(ApiFormat.CHAT, project, question);
    save("The data of the database is encrypted");
    final String second =
        sent(ApiFormat.CHAT, project, question, message("assistant", "PostgreSQL"));
    final String third =
        sent(
            ApiFormat.CHAT,
            project,
            question,
            message("assistant", "PostgreSQL"),
            message("user", "Is the data of the database encrypted?"));
    final String common = first.substring(0, first.lastIndexOf("}]"));
    assertThat(second).startsWith(common).doesNotContain("is encrypted");
    assertThat(third).startsWith(common).contains("is encrypted");
  }

  @Test
  void an_old_question_is_left_alone() {
    save(FACT);
    assertThat(
            sent(
                ApiFormat.CHAT,
                project,
                message("user", QUESTION),
                message("assistant", "Let me see")))
        .doesNotContain(FACT);
  }

  @Test
  void the_end_of_the_cache_stays_in_place() {
    save(FACT);
    final Json text =
        json(
            """
            {"type":"text","text":"Which database holds our data?",
             "cache_control":{"type":"ephemeral"}}""");
    final Json.Obj prepared =
        memories
            .prepare(
                ApiFormat.ANTHROPIC,
                request(
                    ApiFormat.ANTHROPIC,
                    project,
                    Json.object("role", Json.of("user"), "content", Json.array(text))))
            .orElseThrow()
            .request();
    final List<Json> parts = ((Json.Obj) prepared.list("messages").getFirst()).list("content");
    assertThat(parts).hasSize(1);
    assertThat(((Json.Obj) parts.getFirst()).get("cache_control")).isNotNull();
    assertThat(((Json.Obj) parts.getFirst()).text("text")).contains(FACT);
  }

  @Test
  void requests_without_tools_or_folder_are_left_alone() {
    final Json.Obj request = request(ApiFormat.CHAT, project, message("user", QUESTION));
    assertThat(memories.prepare(ApiFormat.CHAT, request.without("tools"))).isEmpty();
    assertThat(
            memories.prepare(
                ApiFormat.CHAT,
                request.with(
                    "messages",
                    Json.array(message("user", "Current working directory: " + project)))))
        .isEmpty();
  }

  @Test
  void a_tool_of_the_agent_with_the_same_name_stays_its_own() {
    final Json.Obj request =
        request(ApiFormat.CHAT, project, message("user", "Hi"))
            .with("tools", Json.array(ApiFormat.CHAT.tool("memory_save", "Mine", Json.object())));
    assertThat(memories.prepare(ApiFormat.CHAT, request).orElseThrow().tools())
        .containsOnlyKeys("memory_search", "memory_update", "memory_delete", "memory_list");
  }

  @Test
  void memories_can_be_found_changed_and_deleted() {
    final String id = save(FACT);
    assertThat(call("memory_save", "{\"content\":\"" + FACT + "\"}")).contains("already_saved", id);
    assertThat(call("memory_save", "{\"content\":\"" + FACT + " now\",\"entities\":[\"db\"]}"))
        .contains("\"saved\"", "Similar memory exists (id: " + id);
    assertThat(call("memory_search", "{\"query\":\"database\"}")).contains("\"count\":2");
    assertThat(call("memory_search", "{\"query\":\"database\",\"entities\":[\"DB\"]}"))
        .contains("\"count\":1");
    assertThat(call("memory_update", "{\"memory_id\":\"" + id + "\",\"new_content\":\"MySQL\"}"))
        .contains("updated");
    assertThat(call("memory_list", "{\"limit\":1}")).contains("MySQL").doesNotContain("Postgre");
    assertThat(call("memory_delete", "{\"memory_id\":\"" + id + "\"}")).contains("deleted");
    assertThat(call("memory_delete", "{\"memory_id\":\"" + id + "\"}")).contains("not_found");
    assertThat(call("memory_list", "{}")).contains("\"count\":1").doesNotContain("MySQL");
  }

  @Test
  void wrong_calls_get_an_explanation() {
    assertThat(call("memory_save", "{}")).contains("content is required");
    assertThat(call("memory_save", "{\"content\":\"" + "x".repeat(3000) + "\"}"))
        .contains("longer than");
    assertThat(call("memory_search", "not json")).contains("error");
    assertThat(call("memory_update", "{\"memory_id\":\"x\"}")).contains("new_content is required");
  }

  @Test
  void what_is_added_is_limited() {
    IntStream.range(0, 40).forEach(i -> save("database fact " + i + " " + "x".repeat(500)));
    final String request = sent(ApiFormat.CHAT, project, message("user", "database fact"));
    final String empty = sent(ApiFormat.CHAT, home, message("user", "database fact"));
    assertThat(request.length() - empty.length()).isBetween(2000, 4400);
  }

  @Test
  void a_damaged_line_survives_changes() throws Exception {
    final String id = save(FACT);
    final MemoryFile file = memories.of(Project.of(project));
    final Path path = home.resolve("memory").resolve(Project.of(project).key() + ".jsonl");
    Files.writeString(path, "{broken\n", StandardOpenOption.APPEND);
    assertThat(file.delete(id)).isTrue();
    assertThat(file.all()).isEmpty();
    assertThat(path).hasContent("{broken");
    assertThat(memories.all()).containsOnlyKeys(Project.of(project).key());
  }

  @Test
  void many_writers_lose_nothing() {
    IntStream.range(0, 50).parallel().forEach(i -> save("Fact number " + i));
    assertThat(memories.of(Project.of(project)).all()).hasSize(50);
  }

  @Test
  void folders_with_the_same_name_are_different_projects() {
    assertThat(Project.of(Path.of("/a/shop")).key())
        .startsWith("shop-")
        .isNotEqualTo(Project.of(Path.of("/b/shop")).key());
    assertThat(Project.of(Path.of("/")).name()).isEqualTo("root");
    assertThat(
            Project.of(
                    ApiFormat.RESPONSES,
                    Json.object("instructions", Json.of("cwd: /a/\u65e5\u672c")))
                .orElseThrow()
                .key())
        .startsWith("project-");
  }

  @Test
  void meaning_decides_when_there_is_a_model() {
    final Embedder model =
        text -> Optional.of(text.contains("cat") || text.contains("pet") ? v(1, 0) : v(0, 1));
    memories = new Memories(home, Optional.of(project), model);
    save("Our cat is called Tom");
    save("The office is in Oslo");
    assertThat(sent(ApiFormat.CHAT, home, message("user", "Name the pet")))
        .contains("Tom")
        .doesNotContain("Oslo");
  }

  private static float[] v(final float... values) {
    return values;
  }
}
