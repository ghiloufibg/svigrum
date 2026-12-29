package io.github.ghiloufibg.svigrum.proxy;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.ghiloufibg.svigrum.core.Settings;
import io.github.ghiloufibg.svigrum.transforms.Features;
import java.util.Map;
import org.junit.jupiter.api.Test;

class CompressionConfigTest {

  private CompressionConfig config(final Map<String, String> variables) {
    return CompressionConfig.from(Settings.of(variables));
  }

  @Test
  void the_defaults_are_those_of_the_reference() {
    assertThat(config(Map.of()).features()).isEqualTo(Features.DEFAULT);
    assertThat(config(Map.of()).withRetrieval()).isTrue();
  }

  @Test
  void lossless_mode_leaves_nothing_out() {
    final CompressionConfig config = config(Map.of("SVIGRUM_LOSSLESS", "1"));
    assertThat(config.withRetrieval()).isFalse();
    assertThat(config.features().staleReads()).isFalse();
  }
}
