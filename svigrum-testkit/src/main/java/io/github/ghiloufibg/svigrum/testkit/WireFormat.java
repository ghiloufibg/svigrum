package io.github.ghiloufibg.svigrum.testkit;

import io.github.ghiloufibg.svigrum.core.json.Json;
import io.github.ghiloufibg.svigrum.core.json.JsonWriter;
import java.util.ArrayList;
import java.util.List;

/** How each wire format spells requests and answers. */
public enum WireFormat {
  CHAT("/v1/chat/completions") {
    @Override
    Json.Obj request(final Json.Arr history, final Json.Arr tools, final boolean stream) {
      return Json.object(
          "model",
          Json.of("gpt-4o"),
          "messages",
          history,
          "stream",
          Json.of(stream),
          "tools",
          tools);
    }

    @Override
    List<Json> opening(final String system, final String task) {
      return List.of(
          Json.object("role", Json.of("system"), "content", Json.of(system)),
          Json.object("role", Json.of("user"), "content", Json.of(task)));
    }

    @Override
    Json tool(final String name) {
      return Json.object(
          "type",
          Json.of("function"),
          "function",
          Json.object("name", Json.of(name), "description", Json.of(name), "parameters", schema()));
    }

    @Override
    Json toolResult(final Answer.ToolCall call, final String output) {
      return Json.object(
          "role", Json.of("tool"), "tool_call_id", Json.of(call.id()), "content", Json.of(output));
    }

    @Override
    Json.Obj answer(final Answer answer) {
      return Json.object(
          "id",
          Json.of("chat-1"),
          "object",
          Json.of("chat.completion"),
          "model",
          Json.of("gpt-4o"),
          "choices",
          Json.array(
              Json.object(
                  "index",
                  Json.of(0),
                  "message",
                  chatMessage(answer),
                  "finish_reason",
                  Json.of(answer instanceof Answer.Text ? "stop" : "tool_calls"))),
          "usage",
          Json.object("prompt_tokens", Json.of(100), "completion_tokens", Json.of(5)));
    }

    private Json.Obj chatMessage(final Answer answer) {
      return switch (answer) {
        case Answer.Text(final String text) ->
            Json.object("role", Json.of("assistant"), "content", Json.of(text));
        case final Answer.ToolCall call ->
            Json.object(
                "role",
                Json.of("assistant"),
                "content",
                Json.NULL,
                "tool_calls",
                Json.array(
                    Json.object(
                        "id",
                        Json.of(call.id()),
                        "type",
                        Json.of("function"),
                        "function",
                        Json.object(
                            "name",
                            Json.of(call.name()),
                            "arguments",
                            Json.of(call.arguments())))));
      };
    }

    @Override
    String stream(final Answer answer) {
      final StringBuilder out = new StringBuilder();
      switch (answer) {
        case Answer.Text(final String text) -> {
          for (final String part : pieces(text)) {
            out.append(chunk(Json.object("content", Json.of(part)), Json.NULL));
          }
          out.append(chunk(Json.object(), Json.of("stop")));
        }
        case final Answer.ToolCall call -> {
          out.append(chunk(callDelta(call, ""), Json.NULL));
          for (final String part : pieces(call.arguments())) {
            out.append(chunk(argumentsDelta(part), Json.NULL));
          }
          out.append(chunk(Json.object(), Json.of("tool_calls")));
        }
      }
      return out.append("data: [DONE]\n\n").toString();
    }

    private String chunk(final Json delta, final Json reason) {
      return event(
          null,
          Json.object(
              "id",
              Json.of("chat-1"),
              "object",
              Json.of("chat.completion.chunk"),
              "choices",
              Json.array(
                  Json.object("index", Json.of(0), "delta", delta, "finish_reason", reason))));
    }

    private Json callDelta(final Answer.ToolCall call, final String arguments) {
      return Json.object(
          "tool_calls",
          Json.array(
              Json.object(
                  "index",
                  Json.of(0),
                  "id",
                  Json.of(call.id()),
                  "type",
                  Json.of("function"),
                  "function",
                  Json.object("name", Json.of(call.name()), "arguments", Json.of(arguments)))));
    }

    private Json argumentsDelta(final String arguments) {
      return Json.object(
          "tool_calls",
          Json.array(
              Json.object(
                  "index", Json.of(0), "function", Json.object("arguments", Json.of(arguments)))));
    }

    @Override
    Json.Obj assemble(final List<Json.Obj> events) {
      final StringBuilder text = new StringBuilder();
      final StringBuilder arguments = new StringBuilder();
      String id = null;
      String name = null;
      for (final Json.Obj event : events) {
        final Json.Obj delta =
            (Json.Obj) ((Json.Obj) event.list("choices").getFirst()).get("delta");
        if (delta.text("content") != null) {
          text.append(delta.text("content"));
        }
        for (final Json item : delta.list("tool_calls")) {
          final Json.Obj call = (Json.Obj) item;
          final Json.Obj function = (Json.Obj) call.get("function");
          id = call.text("id") == null ? id : call.text("id");
          name = function.text("name") == null ? name : function.text("name");
          arguments.append(function.text("arguments"));
        }
      }
      return answer(
          name == null
              ? new Answer.Text(text.toString())
              : new Answer.ToolCall(id, name, arguments.toString()));
    }

    @Override
    List<Json> historyItems(final Json.Obj answer) {
      return List.of(((Json.Obj) answer.list("choices").getFirst()).get("message"));
    }

    @Override
    Answer read(final Json.Obj answer) {
      final Json.Obj message = (Json.Obj) historyItems(answer).getFirst();
      if (message.list("tool_calls").isEmpty()) {
        return new Answer.Text(message.text("content"));
      }
      final Json.Obj call = (Json.Obj) message.list("tool_calls").getFirst();
      final Json.Obj function = (Json.Obj) call.get("function");
      return new Answer.ToolCall(
          call.text("id"), function.text("name"), function.text("arguments"));
    }
  },

  RESPONSES("/v1/responses") {
    @Override
    Json.Obj request(final Json.Arr history, final Json.Arr tools, final boolean stream) {
      return Json.object(
          "model", Json.of("gpt-5"), "input", history, "stream", Json.of(stream), "tools", tools);
    }

    @Override
    List<Json> opening(final String system, final String task) {
      return List.of(message("developer", system), message("user", task));
    }

    private Json message(final String role, final String text) {
      return Json.object(
          "type",
          Json.of("message"),
          "role",
          Json.of(role),
          "content",
          Json.array(Json.object("type", Json.of("input_text"), "text", Json.of(text))));
    }

    @Override
    Json tool(final String name) {
      return Json.object(
          "type",
          Json.of("function"),
          "name",
          Json.of(name),
          "description",
          Json.of(name),
          "parameters",
          schema());
    }

    @Override
    Json toolResult(final Answer.ToolCall call, final String output) {
      return Json.object(
          "type",
          Json.of("function_call_output"),
          "call_id",
          Json.of(call.id()),
          "output",
          Json.of(output));
    }

    @Override
    Json.Obj answer(final Answer answer) {
      return Json.object(
          "id",
          Json.of("resp-1"),
          "object",
          Json.of("response"),
          "status",
          Json.of("completed"),
          "output",
          Json.array(item(answer)),
          "usage",
          Json.object("input_tokens", Json.of(100), "output_tokens", Json.of(5)));
    }

    private Json item(final Answer answer) {
      return switch (answer) {
        case Answer.Text(final String text) ->
            Json.object(
                "type",
                Json.of("message"),
                "role",
                Json.of("assistant"),
                "content",
                Json.array(Json.object("type", Json.of("output_text"), "text", Json.of(text))));
        case final Answer.ToolCall call ->
            Json.object(
                "type",
                Json.of("function_call"),
                "call_id",
                Json.of(call.id()),
                "name",
                Json.of(call.name()),
                "arguments",
                Json.of(call.arguments()));
      };
    }

    @Override
    String stream(final Answer answer) {
      final Json.Obj complete = answer(answer);
      return typed(
              Json.object(
                  "type",
                  Json.of("response.created"),
                  "response",
                  complete.with("output", Json.array())))
          + typed(
              Json.object(
                  "type",
                  Json.of("response.output_item.done"),
                  "output_index",
                  Json.of(0),
                  "item",
                  complete.list("output").getFirst()))
          + typed(Json.object("type", Json.of("response.completed"), "response", complete));
    }

    @Override
    Json.Obj assemble(final List<Json.Obj> events) {
      return (Json.Obj) events.getLast().get("response");
    }

    @Override
    List<Json> historyItems(final Json.Obj answer) {
      return answer.list("output");
    }

    @Override
    Answer read(final Json.Obj answer) {
      final Json.Obj item = (Json.Obj) answer.list("output").getFirst();
      return item.text("name") == null
          ? new Answer.Text(((Json.Obj) item.list("content").getFirst()).text("text"))
          : new Answer.ToolCall(item.text("call_id"), item.text("name"), item.text("arguments"));
    }
  },

  MESSAGES("/v1/messages") {
    @Override
    Json.Obj request(final Json.Arr history, final Json.Arr tools, final boolean stream) {
      return Json.object(
          "model",
          Json.of("claude-sonnet-4-5"),
          "max_tokens",
          Json.of(1000),
          "messages",
          history,
          "stream",
          Json.of(stream),
          "tools",
          tools);
    }

    @Override
    List<Json> opening(final String system, final String task) {
      return List.of(
          Json.object("role", Json.of("user"), "content", Json.of(system + "\n" + task)));
    }

    @Override
    Json tool(final String name) {
      return Json.object(
          "name", Json.of(name), "description", Json.of(name), "input_schema", schema());
    }

    @Override
    Json toolResult(final Answer.ToolCall call, final String output) {
      return Json.object(
          "role",
          Json.of("user"),
          "content",
          Json.array(
              Json.object(
                  "type",
                  Json.of("tool_result"),
                  "tool_use_id",
                  Json.of(call.id()),
                  "content",
                  Json.of(output))));
    }

    @Override
    Json.Obj answer(final Answer answer) {
      return Json.object(
          "id",
          Json.of("msg-1"),
          "type",
          Json.of("message"),
          "role",
          Json.of("assistant"),
          "content",
          Json.array(block(answer)),
          "stop_reason",
          Json.of(answer instanceof Answer.Text ? "end_turn" : "tool_use"),
          "usage",
          Json.object("input_tokens", Json.of(100), "output_tokens", Json.of(5)));
    }

    private Json.Obj block(final Answer answer) {
      return switch (answer) {
        case Answer.Text(final String text) ->
            Json.object("type", Json.of("text"), "text", Json.of(text));
        case final Answer.ToolCall call ->
            Json.object(
                "type",
                Json.of("tool_use"),
                "id",
                Json.of(call.id()),
                "name",
                Json.of(call.name()),
                "input",
                io.github.ghiloufibg.svigrum.core.json.JsonReader.read(call.arguments()));
      };
    }

    @Override
    String stream(final Answer answer) {
      final Json.Obj complete = answer(answer);
      final StringBuilder out = new StringBuilder();
      out.append(
          typed(
              Json.object(
                  "type",
                  Json.of("message_start"),
                  "message",
                  complete.with("content", Json.array()).with("stop_reason", Json.NULL))));
      final boolean text = answer instanceof Answer.Text;
      final Json.Obj block = block(answer);
      out.append(
          typed(
              Json.object(
                  "type",
                  Json.of("content_block_start"),
                  "index",
                  Json.of(0),
                  "content_block",
                  text ? block.with("text", Json.of("")) : block.with("input", Json.object()))));
      final String content =
          switch (answer) {
            case Answer.Text(final String value) -> value;
            case final Answer.ToolCall call -> call.arguments();
          };
      for (final String part : pieces(content)) {
        out.append(
            typed(
                Json.object(
                    "type",
                    Json.of("content_block_delta"),
                    "index",
                    Json.of(0),
                    "delta",
                    text
                        ? Json.object("type", Json.of("text_delta"), "text", Json.of(part))
                        : Json.object(
                            "type", Json.of("input_json_delta"), "partial_json", Json.of(part)))));
      }
      out.append(typed(Json.object("type", Json.of("content_block_stop"), "index", Json.of(0))));
      out.append(
          typed(
              Json.object(
                  "type",
                  Json.of("message_delta"),
                  "delta",
                  Json.object("stop_reason", complete.get("stop_reason")),
                  "usage",
                  Json.object("output_tokens", Json.of(5)))));
      return out.append(typed(Json.object("type", Json.of("message_stop")))).toString();
    }

    @Override
    Json.Obj assemble(final List<Json.Obj> events) {
      final StringBuilder content = new StringBuilder();
      Json.Obj block = null;
      for (final Json.Obj event : events) {
        if (event.get("content_block") instanceof final Json.Obj started) {
          block = started;
        }
        if (event.get("delta") instanceof final Json.Obj delta) {
          content.append(delta.text("text") == null ? "" : delta.text("text"));
          content.append(delta.text("partial_json") == null ? "" : delta.text("partial_json"));
        }
      }
      if (block == null) {
        throw new AssertionError("The stream holds no content block");
      }
      return answer(
          block.text("name") == null
              ? new Answer.Text(content.toString())
              : new Answer.ToolCall(block.text("id"), block.text("name"), content.toString()));
    }

    @Override
    List<Json> historyItems(final Json.Obj answer) {
      return List.of(Json.object("role", Json.of("assistant"), "content", answer.get("content")));
    }

    @Override
    Answer read(final Json.Obj answer) {
      final Json.Obj block = (Json.Obj) answer.list("content").getFirst();
      return block.text("name") == null
          ? new Answer.Text(block.text("text"))
          : new Answer.ToolCall(
              block.text("id"), block.text("name"), JsonWriter.COMPACT.write(block.get("input")));
    }
  };

  private static final int PIECE = 7;

  private final String path;

  WireFormat(final String path) {
    this.path = path;
  }

  public String path() {
    return path;
  }

  static WireFormat forPath(final String path) {
    for (final WireFormat format : values()) {
      if (path.endsWith(format.path.substring("/v1".length()))) {
        return format;
      }
    }
    throw new IllegalArgumentException("Not a model endpoint: " + path);
  }

  abstract Json.Obj request(Json.Arr history, Json.Arr tools, boolean stream);

  abstract List<Json> opening(String system, String task);

  abstract Json tool(String name);

  abstract Json toolResult(Answer.ToolCall call, String output);

  abstract Json.Obj answer(Answer answer);

  abstract String stream(Answer answer);

  abstract Json.Obj assemble(List<Json.Obj> events);

  abstract List<Json> historyItems(Json.Obj answer);

  abstract Answer read(Json.Obj answer);

  private static Json schema() {
    return Json.object(
        "type",
        Json.of("object"),
        "properties",
        Json.object("cmd", Json.object("type", Json.of("string"))));
  }

  private static List<String> pieces(final String text) {
    final List<String> parts = new ArrayList<>();
    for (int i = 0; i < text.length(); i += PIECE) {
      parts.add(text.substring(i, Math.min(text.length(), i + PIECE)));
    }
    return parts;
  }

  private static String typed(final Json.Obj event) {
    return event(event.text("type"), event);
  }

  private static String event(final String type, final Json data) {
    return (type == null ? "" : "event: " + type + "\n")
        + "data: "
        + JsonWriter.COMPACT.write(data)
        + "\n\n";
  }
}
