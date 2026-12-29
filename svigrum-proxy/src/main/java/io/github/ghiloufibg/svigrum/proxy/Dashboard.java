package io.github.ghiloufibg.svigrum.proxy;

import com.sun.net.httpserver.HttpExchange;
import io.github.ghiloufibg.svigrum.core.json.Json;
import io.github.ghiloufibg.svigrum.core.json.JsonWriter;
import io.github.ghiloufibg.svigrum.metrics.Report;
import io.github.ghiloufibg.svigrum.metrics.RequestLog;
import java.io.IOException;
import java.io.InputStream;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** A page with the recorded figures. It loads nothing from anywhere else. */
final class Dashboard {
  static final String PATH = "/dashboard";
  private static final Pattern DAYS = Pattern.compile("days=(\\d{1,3})");
  private static final int DEFAULT_DAYS = 30;
  private static final String POLICY =
      "default-src 'none'; script-src 'self'; style-src 'self'; connect-src 'self'; img-src data:;"
          + " base-uri 'none'; form-action 'none'; frame-ancestors 'none'";

  private final Optional<RequestLog> log;

  Dashboard(final Optional<RequestLog> log) {
    this.log = log;
  }

  static boolean covers(final String path) {
    return path.equals(PATH) || path.startsWith(PATH + "/");
  }

  /** Returns whether the path exists. */
  boolean answer(final HttpExchange exchange, final String path) throws IOException {
    switch (path.substring(PATH.length())) {
      case "" -> send(exchange, "text/html; charset=utf-8", resource("dashboard.html"));
      case "/page.js" -> send(exchange, "text/javascript; charset=utf-8", resource("page.js"));
      case "/page.css" -> send(exchange, "text/css; charset=utf-8", resource("page.css"));
      case "/data" ->
          send(
              exchange,
              "application/json",
              JsonWriter.COMPACT.writeBytes(data(exchange.getRequestURI().getRawQuery())));
      default -> {
        return false;
      }
    }
    return true;
  }

  private Json.Obj data(final String query) {
    final Matcher matcher = DAYS.matcher(query == null ? "" : query);
    final int days = matcher.matches() ? Integer.parseInt(matcher.group(1)) : DEFAULT_DAYS;
    return Report.of(
        log.map(source -> source.since(Instant.now().minus(Duration.ofDays(days))))
            .orElse(List.of()),
        ZoneId.systemDefault());
  }

  private static byte[] resource(final String name) throws IOException {
    try (InputStream source = Dashboard.class.getResourceAsStream(name)) {
      return source.readAllBytes();
    }
  }

  private static void send(final HttpExchange exchange, final String type, final byte[] body)
      throws IOException {
    exchange.getResponseHeaders().set("Content-Type", type);
    exchange.getResponseHeaders().set("Content-Security-Policy", POLICY);
    exchange.getResponseHeaders().set("X-Content-Type-Options", "nosniff");
    exchange.getResponseHeaders().set("Cache-Control", "no-store");
    exchange.sendResponseHeaders(200, body.length);
    exchange.getResponseBody().write(body);
  }
}
