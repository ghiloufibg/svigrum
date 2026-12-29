// Ported from Headroom 0.46.0: headroom/proxy/bind_policy.py, loopback_guard.py, server.py
// Copyright 2025 Headroom Contributors. Licensed under the Apache License, Version 2.0.
package io.github.ghiloufibg.svigrum.proxy;

import com.sun.net.httpserver.Headers;
import io.github.ghiloufibg.svigrum.core.Settings;
import io.github.ghiloufibg.svigrum.core.SvigrumConfigException;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;

/**
 * Decides who may use the proxy. Programs on this machine may; others need a token, because the
 * proxy signs requests with the credentials of its user.
 */
final class AccessGate {
  private static final Set<String> HEALTH = Set.of("/health", "/livez", "/readyz");
  private static final List<String> TOKEN_HEADERS =
      List.of("X-Svigrum-Proxy-Token", "X-Headroom-Proxy-Token");
  private static final String AUTHORIZATION = "Authorization";
  private static final String BEARER = "bearer ";

  private final Optional<String> token;
  private final boolean isOpen;

  AccessGate(final Settings settings) {
    token = settings.get("PROXY_TOKEN").map(String::strip);
    isOpen = settings.isOn("ALLOW_UNAUTHENTICATED_BIND");
  }

  /** Whether everyone who reaches the port may use the proxy. */
  boolean isOpenOn(final InetAddress listening) {
    return !listening.isLoopbackAddress() && token.isEmpty();
  }

  void checkListening(final InetAddress listening) {
    if (isOpenOn(listening) && !isOpen) {
      throw new SvigrumConfigException(
          "Refusing to listen on "
              + listening.getHostAddress()
              + ": other machines could use this proxy with your credentials. Set"
              + " SVIGRUM_PROXY_TOKEN, which they then have to send, or listen on 127.0.0.1. If"
              + " something else limits who reaches the port, such as a container published on"
              + " 127.0.0.1, set SVIGRUM_ALLOW_UNAUTHENTICATED_BIND=1.");
    }
  }

  /** A web page can reach a loopback address through its own name, so the name counts as well. */
  static boolean isLocal(final InetAddress caller, final Headers headers) {
    return caller.isLoopbackAddress() && BrowserGuard.isLocal(headers.getFirst("Host"));
  }

  boolean allows(
      final InetAddress caller, final String method, final String path, final Headers headers) {
    return isLocal(caller, headers)
        || token.isEmpty()
        || method.equals("GET") && HEALTH.contains(path)
        || Stream.concat(
                TOKEN_HEADERS.stream().map(headers::getFirst),
                Stream.ofNullable(headers.getFirst(AUTHORIZATION)).map(AccessGate::credential))
            .anyMatch(this::isToken);
  }

  /** Whether the caller, who may use the proxy, is known to be its user or to hold its token. */
  boolean isTrusted(final InetAddress caller, final Headers headers) {
    return isLocal(caller, headers) || token.isPresent();
  }

  /** Whether this header only serves to use the proxy, and must not reach a provider. */
  boolean isOwnCredential(final String authorization) {
    return authorization != null && isToken(credential(authorization));
  }

  private static String credential(final String authorization) {
    return authorization.regionMatches(true, 0, BEARER, 0, BEARER.length())
        ? authorization.substring(BEARER.length()).strip()
        : null;
  }

  private boolean isToken(final String given) {
    return given != null
        && token.isPresent()
        && MessageDigest.isEqual(
            given.getBytes(StandardCharsets.UTF_8), token.get().getBytes(StandardCharsets.UTF_8));
  }
}
