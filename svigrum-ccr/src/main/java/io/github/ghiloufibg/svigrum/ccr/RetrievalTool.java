// Ported from Headroom 0.46.0: headroom/ccr/tool_injection.py, headroom/ccr/response_handler.py
// Copyright 2025 Headroom Contributors. Licensed under the Apache License, Version 2.0.
package io.github.ghiloufibg.svigrum.ccr;

import io.github.ghiloufibg.svigrum.core.ApiFormat;
import io.github.ghiloufibg.svigrum.core.SvigrumWireFormatException;
import io.github.ghiloufibg.svigrum.core.json.Json;
import io.github.ghiloufibg.svigrum.core.json.JsonReader;
import java.util.List;
import java.util.regex.Pattern;

/** The tool that gives a model the original of a shortened text. */
public final class RetrievalTool {
  public static final String NAME = "headroom_retrieve";
  public static final String DESCRIPTION =
      "Retrieve original uncompressed content that was compressed to save tokens. "
          + "Use this when you need more data than what's shown in compressed tool results. "
          + "The hash is provided in compression markers like [N items compressed... hash=abc123].";
  private static final Pattern KEY = Pattern.compile("[0-9a-fA-F]{12}|[0-9a-fA-F]{24}");

  private RetrievalTool() {}

  public static Json.Obj parameters() {
    return Json.object(
        "type",
        Json.of("object"),
        "properties",
        Json.object(
            "hash",
            Json.object(
                "type",
                Json.of("string"),
                "description",
                Json.of("Hash key from the compression marker (e.g., 'abc123' from hash=abc123)"))),
        "required",
        Json.array(Json.of("hash")));
  }

  public static Json.Obj definition(final ApiFormat format) {
    final Json name = Json.of(NAME);
    final Json description = Json.of(DESCRIPTION);
    return switch (format) {
      case CHAT ->
          Json.object(
              "type",
              Json.of("function"),
              "function",
              Json.object("name", name, "description", description, "parameters", parameters()));
      case RESPONSES ->
          Json.object(
              "type",
              Json.of("function"),
              "name",
              name,
              "description",
              description,
              "parameters",
              parameters());
      case ANTHROPIC ->
          Json.object("name", name, "description", description, "input_schema", parameters());
    };
  }

  /** Whether the model can be given the tool: it must have tools, but not this one already. */
  public static boolean fits(final Json.Obj request) {
    return !request.list("tools").isEmpty()
        && request.list("tools").stream().noneMatch(RetrievalTool::isRetrieval)
        && !(request.get("n") instanceof Json.Num(final String count) && !count.equals("1"));
  }

  private static boolean isRetrieval(final Json item) {
    if (!(item instanceof final Json.Obj tool)) {
      return false;
    }
    final String name =
        tool.get("function") instanceof final Json.Obj function
            ? function.text("name")
            : tool.text("name");
    return name != null && name.endsWith(NAME);
  }

  /** A provider may repeat the tools of the request, but the agent did not send this one. */
  static Json.Obj withoutTool(final Json.Obj response) {
    final List<Json> tools = response.list("tools");
    return tools.stream().anyMatch(RetrievalTool::isRetrieval)
        ? response.with(
            "tools", new Json.Arr(tools.stream().filter(tool -> !isRetrieval(tool)).toList()))
        : response;
  }

  /**
   * What the model gets for a call.
   *
   * @param arguments the arguments of the call, as JSON
   */
  static String answer(final OriginalStore store, final String arguments) {
    String key = null;
    try {
      if (JsonReader.read(arguments) instanceof final Json.Obj named) {
        key = named.text("hash");
      }
    } catch (final SvigrumWireFormatException e) {
      return "Invalid arguments: a JSON object with a \"hash\" is needed";
    }
    if (key == null || !KEY.matcher(key).matches()) {
      return "Invalid hash: copy the 12 or 24 hexadecimal digits after \"hash=\" in the marker";
    }
    return switch (store.find(key)) {
      case OriginalStore.Lookup.Found(final String text) -> text;
      case OriginalStore.Lookup.Missing(final String reason) ->
          reason + ". Run the tool again if you need its output.";
    };
  }
}
