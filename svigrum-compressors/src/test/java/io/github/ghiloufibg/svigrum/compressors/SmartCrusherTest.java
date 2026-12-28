package io.github.ghiloufibg.svigrum.compressors;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

class SmartCrusherTest {
  private static final SmartCrusher CRUSHER = new SmartCrusher(true, false);

  @Test
  void objects_that_follow_each_other_become_one_table() {
    final String objects =
        IntStream.range(0, 30)
            .mapToObj(i -> "{\"title\": \"page " + i + "\", \"rank\": " + i + "}")
            .collect(Collectors.joining(" "));

    final String text = CRUSHER.crush(objects, "", 1).text();

    assertThat(text).startsWith("\"[30]{title:string,rank:int}\\npage 0,0\\npage 1,1\\n");
  }

  @Test
  void a_document_with_repeated_names_is_unchanged() {
    final String row = "{\"id\": 1, \"id\": 2, \"name\": \"same name\"}";
    final String document = "[" + String.join(",", java.util.Collections.nCopies(30, row)) + "]";

    assertThat(CRUSHER.crush(document, "", 1)).isEqualTo(Crushed.unchanged(document));
  }

  @Test
  void every_marker_has_its_original() {
    final String blob = "a long description ".repeat(30);

    final Crushed crushed = CRUSHER.crush("{\"note\": \"" + blob + "\"}", "", 1);

    assertThat(crushed.originals()).hasSize(1).containsValue(blob);
    assertThat(crushed.text())
        .isEqualTo(
            "{\"note\":\"<<ccr:"
                + crushed.originals().keySet().iterator().next()
                + ",string,570B>>\"}");
  }
}
