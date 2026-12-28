package io.github.ghiloufibg.svigrum.kompress;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.ghiloufibg.svigrum.core.SvigrumCompressionException;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

class OnnxRuntimeTest {
  @Test
  void a_missing_library_is_reported() {
    assertThatThrownBy(() -> OnnxRuntime.load(Path.of("missing-library")))
        .isInstanceOf(SvigrumCompressionException.class)
        .hasMessageContaining("missing-library");
  }

  @Test
  @EnabledIfSystemProperty(named = "svigrum.onnx.library", matches = ".+")
  void scores_match_the_python_runtime() {
    final Path library = Path.of(System.getProperty("svigrum.onnx.library"));
    final Path model = Path.of(System.getProperty("svigrum.magika.model", ""));
    assertThatCode(() -> OnnxProbe.check(library, model)).doesNotThrowAnyException();
  }
}
