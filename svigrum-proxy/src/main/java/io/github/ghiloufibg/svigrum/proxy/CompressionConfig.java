package io.github.ghiloufibg.svigrum.proxy;

import io.github.ghiloufibg.svigrum.ccr.OriginalStore;
import io.github.ghiloufibg.svigrum.core.Settings;
import io.github.ghiloufibg.svigrum.transforms.CompressionMode;
import io.github.ghiloufibg.svigrum.transforms.Features;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Optional;

/**
 * @param isEnabled whether requests are compressed at all
 * @param features what else is done to save tokens
 * @param withRetrieval whether the model may ask for originals; otherwise nothing is left out
 * @param lifetime how long originals are kept after their last use
 * @param file where originals survive a restart, if anywhere
 */
public record CompressionConfig(
    boolean isEnabled,
    CompressionMode mode,
    Features features,
    boolean withRetrieval,
    Duration lifetime,
    Optional<Path> file) {

  static CompressionConfig from(final Settings settings) {
    final boolean isLossless = settings.isOn("LOSSLESS");
    return new CompressionConfig(
        !settings.isOn("NO_OPTIMIZE"),
        settings.get("MODE").map(CompressionMode::of).orElse(CompressionMode.CACHE),
        new Features(
            !isLossless,
            settings.isOn("READ_MATURATION"),
            !settings.isOn("NO_CCR_PROACTIVE_EXPANSION")),
        !isLossless && !settings.isOn("NO_CCR"),
        Duration.ofSeconds(
            settings.integer("CCR_TTL_SECONDS", (int) OriginalStore.DEFAULT_LIFETIME.toSeconds())),
        settings.get("CCR_FILE").map(Path::of));
  }

  public CompressionConfig withMode(final CompressionMode value) {
    return new CompressionConfig(isEnabled, value, features, withRetrieval, lifetime, file);
  }

  public CompressionConfig disabled() {
    return new CompressionConfig(false, mode, features, withRetrieval, lifetime, file);
  }
}
