package io.github.ghiloufibg.svigrum.testkit;

import io.github.ghiloufibg.svigrum.core.json.Json;
import io.github.ghiloufibg.svigrum.core.json.JsonReader;
import io.github.ghiloufibg.svigrum.core.json.JsonWriter;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.function.Function;

/** Plays the agent: sends the conversation, runs the tools the model asks for, and repeats. */
public final class FakeAgent {
  private static final int MAX_TURNS = 200;

  private final String proxyUrl;
  private final WireFormat format;
  private final boolean streaming;
  private final Map<String, String> headers;
  private final Map<String, Function<String, String>> tools;
  private final HttpClient client = HttpClient.newHttpClient();
  private final List<Json> history = new ArrayList<>();
  private final List<byte[]> sent = new ArrayList<>();
  private final List<String> received = new ArrayList<>();

  /** {@code tools} maps a tool's name to its output for the given JSON arguments. */
  public FakeAgent(
      final String proxyUrl,
      final WireFormat format,
      final boolean streaming,
      final Map<String, String> headers,
      final Map<String, Function<String, String>> tools) {
    this.proxyUrl = proxyUrl;
    this.format = format;
    this.streaming = streaming;
    this.headers = Map.copyOf(headers);
    this.tools = Map.copyOf(tools);
  }

  /** Runs the task to its end and returns the model's final text. */
  public String run(final String task) {
    history.addAll(format.opening("You are a coding agent.", task));
    for (int turn = 0; turn < MAX_TURNS; turn++) {
      final Json.Obj answer = ask();
      history.addAll(format.historyItems(answer));
      switch (format.read(answer)) {
        case Answer.Text(final String text) -> {
          return text;
        }
        case final Answer.ToolCall call -> {
          final Function<String, String> tool = tools.get(call.name());
          if (tool == null) {
            throw new AssertionError("The agent has no tool named " + call.name());
          }
          history.add(format.toolResult(call, tool.apply(call.arguments())));
        }
      }
    }
    throw new AssertionError("The model never finished");
  }

  private Json.Obj ask() {
    final List<Json> declared = new TreeSet<>(tools.keySet()).stream().map(format::tool).toList();
    final byte[] body =
        JsonWriter.COMPACT.writeBytes(
            format.request(new Json.Arr(history), new Json.Arr(declared), streaming));
    sent.add(body);
    final HttpRequest.Builder request =
        HttpRequest.newBuilder(URI.create(proxyUrl + format.path()))
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofByteArray(body));
    headers.forEach(request::header);
    try {
      final HttpResponse<String> response =
          client.send(request.build(), HttpResponse.BodyHandlers.ofString());
      if (response.statusCode() != 200) {
        throw new AssertionError("HTTP " + response.statusCode() + ": " + response.body());
      }
      received.add(response.body());
      return streaming
          ? format.assemble(events(response.body()))
          : (Json.Obj) JsonReader.read(response.body());
    } catch (final IOException e) {
      throw new UncheckedIOException(e);
    } catch (final InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new AssertionError(e);
    }
  }

  private static List<Json.Obj> events(final String stream) {
    return stream
        .lines()
        .filter(line -> line.startsWith("data: {"))
        .map(line -> (Json.Obj) JsonReader.read(line.substring("data: ".length())))
        .toList();
  }

  /** Every request body, exactly as sent. */
  public List<byte[]> sent() {
    return List.copyOf(sent);
  }

  /** Every answer, exactly as received. */
  public List<String> received() {
    return List.copyOf(received);
  }
}
