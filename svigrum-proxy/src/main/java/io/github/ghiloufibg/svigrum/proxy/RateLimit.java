// Ported from Headroom 0.46.0: headroom/proxy/rate_limiter.py, rate_limit_policy.py,
// rate_limit_identity.py
// Copyright 2025 Headroom Contributors. Licensed under the Apache License, Version 2.0.
package io.github.ghiloufibg.svigrum.proxy;

import com.sun.net.httpserver.Headers;
import io.github.ghiloufibg.svigrum.core.Settings;
import io.github.ghiloufibg.svigrum.core.SvigrumConfigException;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.function.LongSupplier;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/** Limits how many requests and tokens each caller sends in a minute. */
final class RateLimit {
  private static final int MAX_CALLERS = 1000;
  private static final int REQUESTS_PER_MINUTE = 60;
  private static final double NANOS_PER_MINUTE = 60e9;
  private static final List<String> CREDENTIALS = List.of("Authorization", "X-api-key", "Api-key");

  private final int requestsPerMinute;
  private final OptionalInt tokensPerMinute;
  private final LongSupplier clock;
  private final SecretKeySpec key = randomKey();
  private final Map<String, Caller> callers =
      new LinkedHashMap<>(16, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(final Map.Entry<String, Caller> eldest) {
          return size() > MAX_CALLERS;
        }
      };

  RateLimit(
      final int requestsPerMinute, final OptionalInt tokensPerMinute, final LongSupplier clock) {
    if (requestsPerMinute < 1 || tokensPerMinute.isPresent() && tokensPerMinute.getAsInt() < 1) {
      throw new SvigrumConfigException("RPM and TPM must be at least 1");
    }
    this.requestsPerMinute = requestsPerMinute;
    this.tokensPerMinute = tokensPerMinute;
    this.clock = clock;
  }

  static Optional<RateLimit> from(final Settings settings) {
    if (settings.isOn("NO_RATE_LIMIT")) {
      return Optional.empty();
    }
    return Optional.of(
        new RateLimit(
            settings.integer("RPM", REQUESTS_PER_MINUTE),
            settings.get("TPM").isPresent()
                ? OptionalInt.of(settings.integer("TPM", 0))
                : OptionalInt.empty(),
            System::nanoTime));
  }

  /**
   * Whom a request counts for. Only a trusted caller is told apart by its credentials: others could
   * change them to escape the limit.
   */
  String caller(final InetAddress address, final Headers headers, final boolean trusted) {
    final String peer = group(address);
    return !trusted
        ? peer
        : CREDENTIALS.stream()
            .filter(name -> headers.getFirst(name) != null)
            .findFirst()
            .map(name -> peer + "|" + fingerprint(name + ":" + headers.getFirst(name)))
            .orElse(peer);
  }

  /** Whoever has one IPv6 address usually has all that share its first half. */
  private static String group(final InetAddress address) {
    return address instanceof Inet6Address
        ? HexFormat.of().formatHex(address.getAddress(), 0, 8)
        : address.getHostAddress();
  }

  /** Cannot be compared with a guess from outside, as the key is random. */
  private String fingerprint(final String credential) {
    try {
      final Mac mac = Mac.getInstance("HmacSHA256");
      mac.init(key);
      return HexFormat.of().formatHex(mac.doFinal(credential.getBytes(StandardCharsets.UTF_8)));
    } catch (final GeneralSecurityException e) {
      throw new IllegalStateException("Every Java runtime has HmacSHA256", e);
    }
  }

  private static SecretKeySpec randomKey() {
    final byte[] key = new byte[32];
    new SecureRandom().nextBytes(key);
    return new SecretKeySpec(key, "HmacSHA256");
  }

  /** Counts a request, and gives the time to wait if it is one too many. */
  synchronized Optional<Duration> request(final String caller) {
    return state(caller).requests.take(1, requestsPerMinute);
  }

  /** Counts tokens, and gives the time to wait if they are too many. */
  synchronized Optional<Duration> tokens(final String caller, final long count) {
    return tokensPerMinute.isEmpty()
        ? Optional.empty()
        : state(caller).tokens.take(count, tokensPerMinute.getAsInt());
  }

  private Caller state(final String caller) {
    return callers.computeIfAbsent(caller, name -> new Caller(new Bucket(), new Bucket()));
  }

  private record Caller(Bucket requests, Bucket tokens) {}

  /** Fills steadily, up to what a minute allows. */
  private final class Bucket {
    private double level = Double.NaN;
    private long filled;

    /** What exceeds a whole minute only waits for a full bucket, and is paid off afterwards. */
    Optional<Duration> take(final long amount, final int perMinute) {
      final long now = clock.getAsLong();
      level =
          Double.isNaN(level)
              ? perMinute
              : Math.min(perMinute, level + (now - filled) * perMinute / NANOS_PER_MINUTE);
      filled = now;
      final long required = Math.min(amount, perMinute);
      if (level >= required) {
        level -= amount;
        return Optional.empty();
      }
      return Optional.of(
          Duration.ofNanos((long) ((required - level) * NANOS_PER_MINUTE / perMinute)));
    }
  }
}
