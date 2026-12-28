package io.github.ghiloufibg.svigrum.proxy;

import com.sun.net.httpserver.Headers;
import java.net.http.HttpHeaders;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/** Copies end-to-end headers between the agent and the upstream, and drops connection headers. */
final class ForwardedHeaders {
  private static final Set<String> HOP_BY_HOP =
      Set.of(
          "connection",
          "keep-alive",
          "proxy-authenticate",
          "proxy-authorization",
          "proxy-connection",
          "te",
          "trailer",
          "transfer-encoding",
          "upgrade",
          "host",
          "content-length",
          "expect",
          "http2-settings");
  private static final List<String> INTERNAL_PREFIXES = List.of("x-headroom-", "x-svigrum-");

  private ForwardedHeaders() {}

  static Map<String, List<String>> toUpstream(final Headers source) {
    final Map<String, List<String>> target = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
    final Set<String> connectionBound = connectionBound(source.get("Connection"));
    source.forEach(
        (name, values) -> {
          if (isEndToEnd(name, connectionBound)) {
            target.put(name, List.copyOf(values));
          }
        });
    return target;
  }

  static void toAgent(final HttpHeaders source, final Headers target) {
    final Set<String> connectionBound = connectionBound(source.allValues("connection"));
    for (final Map.Entry<String, List<String>> header : source.map().entrySet()) {
      final boolean pseudo = header.getKey().startsWith(":");
      if (!pseudo && isEndToEnd(header.getKey(), connectionBound)) {
        header.getValue().forEach(value -> target.add(header.getKey(), value));
      }
    }
  }

  private static boolean isEndToEnd(final String name, final Set<String> connectionBound) {
    final String lower = name.toLowerCase(Locale.ROOT);
    return !HOP_BY_HOP.contains(lower)
        && !connectionBound.contains(name)
        && INTERNAL_PREFIXES.stream().noneMatch(lower::startsWith);
  }

  private static Set<String> connectionBound(final List<String> values) {
    final Set<String> names = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
    if (values != null) {
      for (final String value : values) {
        for (final String name : value.split(",")) {
          names.add(name.strip());
        }
      }
    }
    return names;
  }
}
