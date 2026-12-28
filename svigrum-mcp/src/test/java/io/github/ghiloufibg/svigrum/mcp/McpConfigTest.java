package io.github.ghiloufibg.svigrum.mcp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.ghiloufibg.svigrum.core.SvigrumConfigException;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class McpConfigTest {
  private static final List<String> COMMAND = List.of("/opt/svigrum", "mcp", "serve");

  @TempDir private Path folder;

  @Test
  void an_entry_is_added_once_and_removed_without_a_trace() throws IOException {
    final String others =
        """
        {
          "theme": 1.0,
          "mcpServers": {
            "other": {
              "command": "naïve",
              "env": {
                "KEY": "s3cret"
              },
              "args": []
            }
          }
        }
        """;
    final McpConfig config = new McpConfig(folder);
    Files.writeString(config.path(), others);

    assertThat(config.install(COMMAND)).isTrue();
    assertThat(config.install(COMMAND)).isFalse();
    assertThat(config.path())
        .content()
        .contains("\"other\": {", "\"svigrum\": {", "\"command\": \"/opt/svigrum\"");
    assertThat(config.uninstall()).isTrue();
    assertThat(config.uninstall()).isFalse();
    assertThat(config.path()).hasContent(others);
    assertThat(folder).isDirectoryNotContaining(path -> !path.equals(config.path()));
  }

  @Test
  void a_missing_file_is_created() {
    final McpConfig config = new McpConfig(folder.resolve("new"));
    assertThat(config.uninstall()).isFalse();
    assertThat(config.path()).doesNotExist();
    assertThat(config.install(COMMAND)).isTrue();
    assertThat(config.path()).content().startsWith("{\n  \"mcpServers\": {\n    \"svigrum\": {");
  }

  @Test
  void a_file_that_cannot_be_understood_is_left_alone() throws IOException {
    final McpConfig config = new McpConfig(folder);
    for (final String broken : List.of("{ // comment\n}", "[]", "{\"mcpServers\": 1}")) {
      Files.writeString(config.path(), broken);
      assertThatThrownBy(() -> config.install(COMMAND)).isInstanceOf(SvigrumConfigException.class);
      assertThat(config.path()).hasContent(broken);
    }
  }
}
