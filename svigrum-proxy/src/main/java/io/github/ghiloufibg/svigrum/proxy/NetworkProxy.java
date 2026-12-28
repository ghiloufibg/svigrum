package io.github.ghiloufibg.svigrum.proxy;

import io.github.ghiloufibg.svigrum.core.Settings;
import io.github.ghiloufibg.svigrum.core.SvigrumConfigException;
import java.io.IOException;
import java.net.Authenticator;
import java.net.InetSocketAddress;
import java.net.PasswordAuthentication;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.SocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/** Applies {@code HTTPS_PROXY}, {@code HTTP_PROXY} and {@code NO_PROXY} to upstream calls. */
final class NetworkProxy extends ProxySelector {
  private static final int DEFAULT_PORT = 80;

  private final URI https;
  private final URI http;
  private final List<String> excluded;

  private NetworkProxy(final URI https, final URI http, final List<String> excluded) {
    this.https = https;
    this.http = http;
    this.excluded = excluded;
  }

  static NetworkProxy from(final Settings settings) {
    final List<String> excluded =
        List.of(variable(settings, "NO_PROXY").orElse("").split("[,\\s]+")).stream()
            .map(entry -> entry.toLowerCase(Locale.ROOT))
            .filter(entry -> !entry.isEmpty())
            .toList();
    return new NetworkProxy(
        address(settings, "HTTPS_PROXY"), address(settings, "HTTP_PROXY"), excluded);
  }

  private static Optional<String> variable(final Settings settings, final String name) {
    return settings.environment(name.toLowerCase(Locale.ROOT)).or(() -> settings.environment(name));
  }

  private static URI address(final Settings settings, final String name) {
    final Optional<String> value =
        variable(settings, name).or(() -> variable(settings, "ALL_PROXY"));
    if (value.isEmpty()) {
      return null;
    }
    final String text = value.get().contains("://") ? value.get() : "http://" + value.get();
    try {
      final URI uri = URI.create(text);
      if ("http".equals(uri.getScheme()) && uri.getHost() != null) {
        return uri;
      }
    } catch (final IllegalArgumentException e) {
      // The value may hold a password, so neither it nor the cause is reported.
      throw new SvigrumConfigException(name + " is not a valid address");
    }
    throw new SvigrumConfigException(name + " must be an http:// proxy address");
  }

  @Override
  public List<Proxy> select(final URI target) {
    final URI proxy = "https".equals(target.getScheme()) ? https : http;
    if (proxy == null || isExcluded(target)) {
      return List.of(Proxy.NO_PROXY);
    }
    final int port = proxy.getPort() < 0 ? DEFAULT_PORT : proxy.getPort();
    return List.of(new Proxy(Proxy.Type.HTTP, new InetSocketAddress(proxy.getHost(), port)));
  }

  private boolean isExcluded(final URI target) {
    final String host = target.getHost().toLowerCase(Locale.ROOT).replaceAll("^\\[|]$", "");
    if (host.equals("localhost") || host.startsWith("127.") || host.equals("::1")) {
      return true;
    }
    return excluded.stream().anyMatch(entry -> matches(host, target.getPort(), entry));
  }

  private static boolean matches(final String host, final int port, final String entry) {
    if (entry.equals("*") || entry.equals(host) || entry.equals(host + ":" + port)) {
      return true;
    }
    final String domain = entry.replaceFirst("^\\*?\\.?", "");
    return !domain.isEmpty() && (host.equals(domain) || host.endsWith("." + domain));
  }

  @Override
  public void connectFailed(
      final URI target, final SocketAddress address, final IOException failure) {
    // The HTTP client reports the failure to the caller.
  }

  Optional<Authenticator> authenticator() {
    final URI proxy = https != null ? https : http;
    if (proxy == null || proxy.getRawUserInfo() == null) {
      return Optional.empty();
    }
    final String[] parts = proxy.getRawUserInfo().split(":", 2);
    final PasswordAuthentication login =
        new PasswordAuthentication(
            decode(parts[0]), (parts.length > 1 ? decode(parts[1]) : "").toCharArray());
    return Optional.of(
        new Authenticator() {
          @Override
          protected PasswordAuthentication getPasswordAuthentication() {
            return getRequestorType() == RequestorType.PROXY ? login : null;
          }
        });
  }

  private static String decode(final String value) {
    return URLDecoder.decode(value.replace("+", "%2B"), StandardCharsets.UTF_8);
  }
}
