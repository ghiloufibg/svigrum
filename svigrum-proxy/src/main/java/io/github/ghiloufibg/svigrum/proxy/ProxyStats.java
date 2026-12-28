package io.github.ghiloufibg.svigrum.proxy;

import io.github.ghiloufibg.svigrum.core.json.Json;
import io.github.ghiloufibg.svigrum.policy.AuthMode;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.LongAdder;

/** Counters since the proxy started. Shared by all request threads. */
final class ProxyStats {
  private final LongAdder requests = new LongAdder();
  private final LongAdder upstreamFailures = new LongAdder();
  private final LongAdder interruptedStreams = new LongAdder();
  private final LongAdder bytesReceived = new LongAdder();
  private final LongAdder bytesForwarded = new LongAdder();
  private final Map<AuthMode, LongAdder> byMode = new EnumMap<>(AuthMode.class);

  ProxyStats() {
    for (final AuthMode mode : AuthMode.values()) {
      byMode.put(mode, new LongAdder());
    }
  }

  void request(final AuthMode mode, final int received, final int forwarded) {
    requests.increment();
    byMode.get(mode).increment();
    bytesReceived.add(received);
    bytesForwarded.add(forwarded);
  }

  long requests() {
    return requests.sum();
  }

  void upstreamFailure() {
    upstreamFailures.increment();
  }

  void interruptedStream() {
    interruptedStreams.increment();
  }

  Json.Obj toJson() {
    final Map<String, Json> modes = new LinkedHashMap<>();
    byMode.forEach((mode, count) -> modes.put(mode.name().toLowerCase(Locale.ROOT), of(count)));
    return Json.object(
        "requests", of(requests),
        "requests_by_auth_mode", new Json.Obj(modes),
        "request_bytes_received", of(bytesReceived),
        "request_bytes_forwarded", of(bytesForwarded),
        "upstream_failures", of(upstreamFailures),
        "interrupted_streams", of(interruptedStreams));
  }

  private static Json.Num of(final LongAdder counter) {
    return Json.of(counter.sum());
  }
}
