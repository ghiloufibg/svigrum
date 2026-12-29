package io.github.ghiloufibg.svigrum.proxy;

import io.github.ghiloufibg.svigrum.core.Settings;
import io.github.ghiloufibg.svigrum.core.SvigrumConfigException;
import java.net.URI;
import java.time.Duration;

public record ProxyConfig(
    String host,
    int port,
    URI openAiUrl,
    URI anthropicUrl,
    int maxBodyBytes,
    Duration connectTimeout,
    Duration responseTimeout,
    boolean standalone,
    CompressionConfig compression,
    boolean withMemory) {

  public static final String DEFAULT_HOST = "127.0.0.1";
  public static final int DEFAULT_PORT = 8787;
  private static final String DEFAULT_OPENAI_URL = "https://api.openai.com";
  private static final String DEFAULT_ANTHROPIC_URL = "https://api.anthropic.com";
  private static final int DEFAULT_MAX_BODY_MB = 100;
  private static final int BYTES_PER_MB = 1024 * 1024;
  private static final int LARGEST_ARRAY_MB = 2047;

  public static ProxyConfig from(final Settings settings) {
    return new ProxyConfig(
        settings.get("HOST").orElse(DEFAULT_HOST),
        port(settings.integer("PORT", DEFAULT_PORT)),
        url(settings.environment("OPENAI_TARGET_API_URL").orElse(DEFAULT_OPENAI_URL)),
        url(settings.environment("ANTHROPIC_TARGET_API_URL").orElse(DEFAULT_ANTHROPIC_URL)),
        bodyLimit(settings.integer("MAX_BODY_MB", DEFAULT_MAX_BODY_MB)),
        Duration.ofSeconds(settings.integer("CONNECT_TIMEOUT_SECONDS", 10)),
        Duration.ofSeconds(settings.integer("REQUEST_TIMEOUT_SECONDS", 300)),
        true,
        CompressionConfig.from(settings),
        settings.isOn("MEMORY"));
  }

  public ProxyConfig withHost(final String value) {
    return new ProxyConfig(
        value,
        port,
        openAiUrl,
        anthropicUrl,
        maxBodyBytes,
        connectTimeout,
        responseTimeout,
        standalone,
        compression,
        withMemory);
  }

  public ProxyConfig withPort(final int value) {
    return new ProxyConfig(
        host,
        port(value),
        openAiUrl,
        anthropicUrl,
        maxBodyBytes,
        connectTimeout,
        responseTimeout,
        standalone,
        compression,
        withMemory);
  }

  public ProxyConfig withOpenAiUrl(final String value) {
    return new ProxyConfig(
        host,
        port,
        url(value),
        anthropicUrl,
        maxBodyBytes,
        connectTimeout,
        responseTimeout,
        standalone,
        compression,
        withMemory);
  }

  public ProxyConfig withAnthropicUrl(final String value) {
    return new ProxyConfig(
        host,
        port,
        openAiUrl,
        url(value),
        maxBodyBytes,
        connectTimeout,
        responseTimeout,
        standalone,
        compression,
        withMemory);
  }

  public ProxyConfig withCompression(final CompressionConfig value) {
    return new ProxyConfig(
        host,
        port,
        openAiUrl,
        anthropicUrl,
        maxBodyBytes,
        connectTimeout,
        responseTimeout,
        standalone,
        value,
        withMemory);
  }

  public ProxyConfig withMemory(final boolean value) {
    return new ProxyConfig(
        host,
        port,
        openAiUrl,
        anthropicUrl,
        maxBodyBytes,
        connectTimeout,
        responseTimeout,
        standalone,
        compression,
        value);
  }

  /** Marks a proxy that ends with the agent it serves. */
  public ProxyConfig ownedByAgent() {
    return new ProxyConfig(
        host,
        port,
        openAiUrl,
        anthropicUrl,
        maxBodyBytes,
        connectTimeout,
        responseTimeout,
        false,
        compression,
        withMemory);
  }

  private static int port(final int value) {
    if (value < 0 || value > 65535) {
      throw new SvigrumConfigException("Port must be between 0 and 65535, not " + value);
    }
    return value;
  }

  private static int bodyLimit(final int megabytes) {
    if (megabytes < 1 || megabytes > LARGEST_ARRAY_MB) {
      throw new SvigrumConfigException("MAX_BODY_MB must be between 1 and " + LARGEST_ARRAY_MB);
    }
    return megabytes * BYTES_PER_MB;
  }

  private static URI url(final String value) {
    try {
      final URI uri = URI.create(value.strip().replaceAll("/+$", ""));
      final boolean http = "https".equals(uri.getScheme()) || "http".equals(uri.getScheme());
      if (http && uri.getHost() != null && uri.getQuery() == null) {
        return uri;
      }
    } catch (final IllegalArgumentException e) {
      throw new SvigrumConfigException("Invalid upstream URL: " + value, e);
    }
    throw new SvigrumConfigException("Upstream URL must be an http(s) address: " + value);
  }
}
