// Ported from Headroom 0.46.0: headroom/copilot_auth.py
// Copyright 2025 Headroom Contributors. Licensed under the Apache License, Version 2.0.
package io.github.ghiloufibg.svigrum.copilot;

import io.github.ghiloufibg.svigrum.core.json.Json;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;

/** Rules about the shape, lifetime and display of tokens. */
final class Tokens {
  private static final List<String> GITHUB_PREFIXES =
      List.of("gho_", "ghs_", "ghp_", "github_pat_");
  private static final String API_PREFIX = "tid_";
  private static final double LARGEST_SECONDS = 10_000_000_000d;
  private static final double MILLIS_PER_SECOND = 1000;
  private static final int FINGERPRINT_LENGTH = 12;

  private Tokens() {}

  static boolean isApiToken(final String token) {
    return token.startsWith(API_PREFIX);
  }

  /** Whether an agent's own token goes upstream unchanged: replacing it can lose model access. */
  static boolean isForwardable(final String token) {
    return isApiToken(token) || GITHUB_PREFIXES.stream().anyMatch(token::startsWith);
  }

  /** Identifies a token without revealing it. */
  static String fingerprint(final String token) {
    try {
      final byte[] digest =
          MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8));
      return "sha256:" + HexFormat.of().formatHex(digest).substring(0, FINGERPRINT_LENGTH);
    } catch (final NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  /** Reads an expiry given in seconds, in milliseconds or as an ISO date, by default in UTC. */
  static Optional<Instant> expiry(final Json value) {
    return switch (value) {
      case final Json.Num number -> expiry(number.asDouble());
      case Json.Str(final String text) -> expiry(text.strip());
      case null, default -> Optional.empty();
    };
  }

  static Optional<Instant> expiry(final String text) {
    try {
      return expiry(Double.parseDouble(text));
    } catch (final NumberFormatException e) {
      return isoExpiry(text);
    }
  }

  private static Optional<Instant> expiry(final double number) {
    if (!Double.isFinite(number)) {
      return Optional.empty();
    }
    final double seconds = number > LARGEST_SECONDS ? number / MILLIS_PER_SECOND : number;
    return Optional.of(Instant.ofEpochMilli((long) (seconds * MILLIS_PER_SECOND)));
  }

  private static Optional<Instant> isoExpiry(final String text) {
    try {
      return Optional.of(OffsetDateTime.parse(text).toInstant());
    } catch (final DateTimeException e) {
      try {
        return Optional.of(LocalDateTime.parse(text).toInstant(ZoneOffset.UTC));
      } catch (final DateTimeException e2) {
        return Optional.empty();
      }
    }
  }
}
