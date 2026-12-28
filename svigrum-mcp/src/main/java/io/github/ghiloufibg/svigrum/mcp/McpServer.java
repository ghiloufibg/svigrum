package io.github.ghiloufibg.svigrum.mcp;

import io.github.ghiloufibg.svigrum.core.SvigrumWireFormatException;
import io.github.ghiloufibg.svigrum.core.Version;
import io.github.ghiloufibg.svigrum.core.json.Json;
import io.github.ghiloufibg.svigrum.core.json.JsonReader;
import io.github.ghiloufibg.svigrum.core.json.JsonWriter;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;

/** Speaks the Model Context Protocol over standard input and output, one JSON message per line. */
public final class McpServer {
  private static final System.Logger LOG = System.getLogger(McpServer.class.getName());
  private static final List<String> PROTOCOLS = List.of("2025-06-18", "2025-03-26", "2024-11-05");
  private static final int PARSE_ERROR = -32700;
  private static final int INVALID_REQUEST = -32600;
  private static final int UNKNOWN_METHOD = -32601;
  private static final int INVALID_ARGUMENTS = -32602;

  private final Tools tools;

  public McpServer(final Tools tools) {
    this.tools = tools;
  }

  /** Answers requests until the input ends. */
  public void serve(final InputStream input, final OutputStream output) throws IOException {
    final BufferedReader lines =
        new BufferedReader(new InputStreamReader(input, StandardCharsets.UTF_8));
    for (String line = lines.readLine(); line != null; line = lines.readLine()) {
      if (!line.isBlank()) {
        final Optional<Json.Obj> answer = answer(line);
        if (answer.isPresent()) {
          output.write(JsonWriter.COMPACT.writeBytes(answer.get()));
          output.write('\n');
          output.flush();
        }
      }
    }
  }

  private Optional<Json.Obj> answer(final String line) {
    final Json message;
    try {
      message = JsonReader.read(line);
    } catch (final SvigrumWireFormatException e) {
      return Optional.of(error(Json.NULL, PARSE_ERROR, "Invalid JSON"));
    }
    if (!(message instanceof final Json.Obj request)) {
      return Optional.of(error(Json.NULL, INVALID_REQUEST, "Expected a request"));
    }
    final Json id = request.get("id");
    final String method = request.text("method");
    // Notifications have no id, and answers to requests of ours have no method.
    if (id == null || method == null) {
      return Optional.empty();
    }
    final Json.Obj parameters =
        request.get("params") instanceof final Json.Obj given ? given : Json.object();
    return Optional.of(
        switch (method) {
          case "initialize" -> result(id, greeting(parameters));
          case "ping" -> result(id, Json.object());
          case "tools/list" -> result(id, Json.object("tools", Tools.DEFINITIONS));
          case "tools/call" -> call(id, parameters);
          default -> error(id, UNKNOWN_METHOD, "Unknown method");
        });
  }

  private static Json.Obj greeting(final Json.Obj parameters) {
    final String wanted = parameters.text("protocolVersion");
    return Json.object(
        "protocolVersion",
        Json.of(PROTOCOLS.contains(wanted) ? wanted : PROTOCOLS.getFirst()),
        "capabilities",
        Json.object("tools", Json.object()),
        "serverInfo",
        Json.object("name", Json.of("svigrum"), "version", Json.of(Version.CURRENT)));
  }

  private Json.Obj call(final Json id, final Json.Obj parameters) {
    final String name = parameters.text("name");
    final Json.Obj arguments =
        parameters.get("arguments") instanceof final Json.Obj given ? given : Json.object();
    try {
      final Optional<Tools.Output> output = tools.call(name == null ? "" : name, arguments);
      return output
          .map(value -> result(id, content(value)))
          .orElseGet(() -> error(id, INVALID_ARGUMENTS, "Unknown tool"));
    } catch (final RuntimeException e) {
      // The message may quote the content.
      LOG.log(System.Logger.Level.WARNING, "A tool failed with a " + e.getClass().getSimpleName());
      return result(id, content(Tools.Output.failure("The tool failed")));
    }
  }

  private static Json.Obj content(final Tools.Output output) {
    final List<Json> blocks =
        output.texts().stream()
            .<Json>map(text -> Json.object("type", Json.of("text"), "text", Json.of(text)))
            .toList();
    return Json.object("content", new Json.Arr(blocks), "isError", Json.of(output.isError()));
  }

  private static Json.Obj result(final Json id, final Json.Obj value) {
    return Json.object("jsonrpc", Json.of("2.0"), "id", id, "result", value);
  }

  private static Json.Obj error(final Json id, final int code, final String message) {
    return Json.object(
        "jsonrpc",
        Json.of("2.0"),
        "id",
        id,
        "error",
        Json.object("code", Json.of(code), "message", Json.of(message)));
  }
}
