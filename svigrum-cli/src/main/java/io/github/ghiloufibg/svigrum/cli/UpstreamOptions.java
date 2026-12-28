package io.github.ghiloufibg.svigrum.cli;

import io.github.ghiloufibg.svigrum.core.Settings;
import io.github.ghiloufibg.svigrum.proxy.ProxyConfig;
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

  ProxyConfig apply(final Settings settings) {
    ProxyConfig config = ProxyConfig.from(settings);
    config = port == null ? config : config.withPort(port);
    config = openAiUrl == null ? config : config.withOpenAiUrl(openAiUrl);
    return anthropicUrl == null ? config : config.withAnthropicUrl(anthropicUrl);
  }
}
