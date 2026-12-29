package io.github.ghiloufibg.svigrum.cli;

import io.github.ghiloufibg.svigrum.core.Settings;
import io.github.ghiloufibg.svigrum.proxy.ProxyConfig;
import io.github.ghiloufibg.svigrum.transforms.CompressionMode;
import picocli.CommandLine.Option;

/** The options shared by the commands that start a proxy. */
final class UpstreamOptions {
  @Option(
      names = {"-p", "--port"},
      description = "Port to listen on (default: 8787).")
  private Integer port;

  @Option(names = "--openai-api-url", description = "Upstream for OpenAI-compatible requests.")
  private String openAiUrl;

  @Option(names = "--anthropic-api-url", description = "Upstream for Anthropic requests.")
  private String anthropicUrl;

  @Option(
      names = "--mode",
      description =
          "cache (default): compress only what is new. token: also compress an older history that"
              + " the provider no longer has in its cache.")
  private String mode;

  @Option(names = "--no-optimize", description = "Forward requests without compressing them.")
  private boolean isDisabled;

  @Option(
      names = "--memory",
      description = "Let the model keep knowledge about this project between sessions.")
  private boolean hasMemory;

  ProxyConfig apply(final Settings settings) {
    ProxyConfig config = ProxyConfig.from(settings);
    config = port == null ? config : config.withPort(port);
    config = openAiUrl == null ? config : config.withOpenAiUrl(openAiUrl);
    config = anthropicUrl == null ? config : config.withAnthropicUrl(anthropicUrl);
    config = hasMemory ? config.withMemory(true) : config;
    if (mode != null) {
      config = config.withCompression(config.compression().withMode(CompressionMode.of(mode)));
    }
    return isDisabled ? config.withCompression(config.compression().disabled()) : config;
  }
}
