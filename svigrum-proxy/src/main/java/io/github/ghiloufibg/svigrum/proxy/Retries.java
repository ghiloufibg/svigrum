// Ported from Headroom 0.46.0: headroom/proxy/server.py, helpers.py, handlers/streaming.py
// Copyright 2025 Headroom Contributors. Licensed under the Apache License, Version 2.0.
package io.github.ghiloufibg.svigrum.proxy;

import io.github.ghiloufibg.svigrum.core.Settings;
import io.github.ghiloufibg.svigrum.core.SvigrumConfigException;
import io.github.ghiloufibg.svigrum.core.SvigrumUpstreamException;
import java.io.IOException;
import java.io.InputStream;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import javax.net.ssl.SSLException;
import javax.net.ssl.SSLHandshakeException;

/** Repeats requests to a model that failed for a reason that may pass. */
record Retries(int attempts, Duration firstDelay, Duration longestDelay) {
  private static final System.Logger LOG = System.getLogger(Retries.class.getName());
  private static final Set<Integer> OVERLOADED = Set.of(429, 529);

  Retries {
    if (attempts < 1 || firstDelay.isNegative() || longestDelay.isNegative()) {
      throw new SvigrumConfigException(
          "RETRY_MAX_ATTEMPTS must be at least 1, and the delays between them not negative");
    }
  }

  static Retries from(final Settings settings) {
    return new Retries(
        settings.integer("RETRY_MAX_ATTEMPTS", 3),
        Duration.ofMillis(settings.integer("RETRY_BASE_DELAY_MS", 1000)),
        Duration.ofMillis(settings.integer("RETRY_MAX_DELAY_MS", 30_000)));
  }

  /**
   * Sends until there is an answer worth forwarding, which may be the last failure.
   *
   * @param streamed for a streamed answer, only an overload is worth another attempt
   */
  HttpResponse<InputStream> send(
      final BooleanSupplier streamed, final Supplier<HttpResponse<InputStream>> request) {
    for (int attempt = 0; ; attempt++) {
      final int left = attempts - attempt - 1;
      final Duration delay;
      try {
        final HttpResponse<InputStream> response = request.get();
        final int status = response.statusCode();
        final boolean overloaded = OVERLOADED.contains(status);
        if (left == 0
            || !overloaded && (status < 500 || streamed.getAsBoolean())
            || overloaded && isFutile(response, left)) {
          return response;
        }
        delay =
            Optional.of(response)
                .filter(answer -> overloaded)
                .flatMap(Retries::wanted)
                .filter(Duration::isPositive)
                .map(wanted -> wanted.compareTo(longestDelay) > 0 ? longestDelay : wanted)
                .orElse(backoff(attempt));
        close(response);
        LOG.log(System.Logger.Level.WARNING, "The upstream answered {0}, trying again", status);
      } catch (final SvigrumUpstreamException e) {
        if (left == 0 || !isRepeatable(e.getCause())) {
          throw e;
        }
        LOG.log(System.Logger.Level.WARNING, "{0}, trying again", e.getMessage());
        pause(backoff(attempt));
        continue;
      }
      pause(delay);
    }
  }

  /** A request that the upstream may be working on already could be billed twice. */
  private static boolean isRepeatable(final Throwable cause) {
    return switch (cause) {
      case HttpConnectTimeoutException e -> true;
      case HttpTimeoutException e -> false;
      case SSLHandshakeException e -> true;
      case SSLException e -> false;
      case IOException e -> true;
      case null, default -> false;
    };
  }

  private boolean isFutile(final HttpResponse<?> response, final int left) {
    return response
            .headers()
            .firstValue("x-should-retry")
            .filter(value -> value.strip().equalsIgnoreCase("false"))
            .isPresent()
        || wanted(response)
            .filter(wanted -> wanted.compareTo(longestDelay.multipliedBy(left)) > 0)
            .isPresent();
  }

  /** The delay that the upstream asks for. */
  private static Optional<Duration> wanted(final HttpResponse<?> response) {
    return response.headers().firstValue("retry-after").flatMap(Retries::delay);
  }

  static Optional<Duration> delay(final String retryAfter) {
    try {
      final double seconds = Double.parseDouble(retryAfter.strip());
      return Double.isNaN(seconds)
          ? Optional.empty()
          : Optional.of(Duration.ofMillis(Math.max(0, (long) Math.min(seconds * 1000, 1e15))));
    } catch (final NumberFormatException notSeconds) {
      return delayUntil(retryAfter.strip());
    }
  }

  private static Optional<Duration> delayUntil(final String date) {
    try {
      final Instant end =
          ZonedDateTime.parse(date, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant();
      final Duration delay = Duration.between(Instant.now(), end);
      return Optional.of(delay.isNegative() ? Duration.ZERO : delay);
    } catch (final DateTimeParseException e) {
      return Optional.empty();
    }
  }

  /** Doubles with each attempt, and varies so that several agents do not return at once. */
  private Duration backoff(final int attempt) {
    final double doubled = firstDelay.toMillis() * Math.pow(2, attempt);
    final double capped = Math.min(doubled, longestDelay.toMillis());
    return Duration.ofMillis((long) (capped * ThreadLocalRandom.current().nextDouble(0.5, 1.5)));
  }

  private static void close(final HttpResponse<InputStream> response) {
    try {
      response.body().close();
    } catch (final IOException e) {
      LOG.log(System.Logger.Level.DEBUG, "Could not close a failed answer: {0}", e.getMessage());
    }
  }

  private static void pause(final Duration delay) {
    try {
      Thread.sleep(delay);
    } catch (final InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new SvigrumUpstreamException("Interrupted while waiting for another attempt", e);
    }
  }
}
