package io.github.ghiloufibg.svigrum.testkit;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.github.ghiloufibg.svigrum.core.json.JsonWriter;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Function;

/** Plays the model provider: records every request and answers from a script or a rule. */
public final class FakeProvider implements AutoCloseable {
  private final HttpServer server;
  private final ExecutorService threads = Executors.newVirtualThreadPerTaskExecutor();
  private final List<RecordedRequest> requests = new CopyOnWriteArrayList<>();
  private final Queue<Reply> script = new ConcurrentLinkedQueue<>();
  private volatile Function<RecordedRequest, Reply> rule = request -> Reply.text("ok");

  private FakeProvider(final HttpServer server) {
    this.server = server;
  }

  public static FakeProvider start() {
    try {
      final FakeProvider provider =
          new FakeProvider(
              HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0));
      provider.server.setExecutor(provider.threads);
      provider.server.createContext("/", provider::handle);
      provider.server.start();
      return provider;
    } catch (final IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  public String url() {
    return "http://127.0.0.1:" + server.getAddress().getPort();
  }

  public List<RecordedRequest> requests() {
    return List.copyOf(requests);
  }

  /** Queues replies, used in order before the rule applies. */
  public FakeProvider reply(final Reply... replies) {
    script.addAll(List.of(replies));
    return this;
  }

  public FakeProvider rule(final Function<RecordedRequest, Reply> value) {
    this.rule = value;
    return this;
  }

  private void handle(final HttpExchange exchange) throws IOException {
    final RecordedRequest request =
        new RecordedRequest(
            exchange.getRequestMethod(),
            exchange.getRequestURI().getRawPath(),
            exchange.getRequestURI().getRawQuery(),
            exchange.getRequestHeaders(),
            exchange.getRequestBody().readAllBytes());
    requests.add(request);
    final Reply next = script.poll();
    switch (next == null ? rule.apply(request) : next) {
      case Reply.Model(final Answer answer) -> send(exchange, render(request, answer));
      case final Reply.Raw raw -> send(exchange, raw);
      case Reply.Broken(final byte[] sent) -> {
        exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
        exchange.sendResponseHeaders(200, 0);
        exchange.getResponseBody().write(sent);
        exchange.getResponseBody().flush();
        throw new IOException("Dropping the connection, as scripted");
      }
    }
    exchange.close();
  }

  private static Reply.Raw render(final RecordedRequest request, final Answer answer) {
    final WireFormat format = WireFormat.forPath(request.path());
    final boolean stream = request.json().isTrue("stream");
    final byte[] body =
        stream
            ? format.stream(answer).getBytes(StandardCharsets.UTF_8)
            : JsonWriter.COMPACT.writeBytes(format.answer(answer));
    return new Reply.Raw(
        200, Map.of("Content-Type", stream ? "text/event-stream" : "application/json"), body);
  }

  private static void send(final HttpExchange exchange, final Reply.Raw reply) throws IOException {
    reply.headers().forEach(exchange.getResponseHeaders()::set);
    final boolean single = reply.pieces().size() == 1;
    final int length = reply.pieces().getFirst().length;
    exchange.sendResponseHeaders(reply.status(), !single ? 0 : length == 0 ? -1 : length);
    for (final byte[] piece : reply.pieces()) {
      if (piece.length > 0) {
        exchange.getResponseBody().write(piece);
        exchange.getResponseBody().flush();
      }
      pause(reply);
    }
  }

  private static void pause(final Reply.Raw reply) {
    try {
      Thread.sleep(reply.pause());
    } catch (final InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }

  @Override
  public void close() {
    server.stop(0);
    threads.shutdownNow();
  }
}
