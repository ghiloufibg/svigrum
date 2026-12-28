// Ported from Headroom 0.46.0: headroom/copilot_auth.py
// Copyright 2025 Headroom Contributors. Licensed under the Apache License, Version 2.0.
package io.github.ghiloufibg.svigrum.copilot;

import java.time.Duration;
import java.time.Instant;

/** A token that the model API accepts, and where to use it. */
record ApiToken(String token, Instant expiresAt, String apiUrl) {
  static final Duration EXPIRY_BUFFER = Duration.ofSeconds(60);

  boolean isValid() {
    return Instant.now().isBefore(expiresAt.minus(EXPIRY_BUFFER));
  }

  @Override
  public String toString() {
    return "ApiToken[" + Tokens.fingerprint(token) + ", " + expiresAt + ", " + apiUrl + "]";
  }
}
