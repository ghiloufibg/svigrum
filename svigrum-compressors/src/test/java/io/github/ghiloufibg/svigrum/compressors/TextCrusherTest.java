package io.github.ghiloufibg.svigrum.compressors;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class TextCrusherTest {
  @Test
  void prose_that_needs_a_dictionary_is_unchanged() {
    final String text = "数据处理失败。请稍后重试。\n".repeat(20);
    assertThat(TextCrusher.compress(text, "数据", 0.5)).isEqualTo(text);
  }
}
