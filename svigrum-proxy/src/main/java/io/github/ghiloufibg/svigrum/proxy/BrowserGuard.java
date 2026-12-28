package io.github.ghiloufibg.svigrum.proxy;

import com.sun.net.httpserver.Headers;
import java.net.InetAddress;
import java.net.URI;
import java.util.Locale;
import java.util.Set;

/**
 * Refuses requests that a web page could make to a loopback proxy: cross-origin calls, and calls
 * through a public name that resolves to this machine.
 */
final class BrowserGuard {
  private static final Set<String> LOCAL_NAMES = Set.of("localhost", "127.0.0.1", "[::1]");

  private BrowserGuard() {}

  static boolean allows(final InetAddress listening, final Headers headers) {
    final String origin = headers.getFirst("Origin");
    if (origin != null && !isLocal(authority(origin))) {
      return false;
    }
    return !listening.isLoopbackAddress() || isLocal(headers.getFirst("Host"));
  }

  private static String authority(final String origin) {
    try {
      return URI.create(origin).getRawAuthority();
    } catch (final IllegalArgumentException e) {
      return null;
    }
  }

  private static boolean isLocal(final String authority) {
    return authority != null
        && LOCAL_NAMES.contains(authority.toLowerCase(Locale.ROOT).replaceFirst(":\\d+$", ""));
  }
}
