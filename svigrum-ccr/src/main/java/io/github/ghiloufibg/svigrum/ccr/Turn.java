package io.github.ghiloufibg.svigrum.ccr;

import io.github.ghiloufibg.svigrum.core.ApiFormat;
import io.github.ghiloufibg.svigrum.core.json.Json;
import java.util.ArrayList;
import java.util.List;

/**
 * What the model said in one answer.
 *
 * @param items the answer as it would appear in the history of the next request
 * @param retrievals its calls of the tools that the proxy added
 * @param otherCalls the ids of its calls of the agent's tools
 */
record Turn(List<Json> items, List<Call> ownCalls, List<String> otherCalls) {

  /**
   * @param arguments JSON text
   */
  record Call(String id, String name, String arguments) {}

  /** Whether the agent has nothing to do, so that only the proxy can continue. */
  boolean isOnlyForProxy() {
    return !ownCalls.isEmpty() && otherCalls.isEmpty();
  }

  /** The next request, with the results of the calls that the proxy answers. */
  Json.Obj followUp(final ApiFormat format, final Json.Obj request, final List<String> results) {
    final List<Json> history = new ArrayList<>(request.list(format.history()));
    history.addAll(
        format == ApiFormat.RESPONSES && !isStored(request) ? withoutReferences(items) : items);
    final List<Json> blocks = new ArrayList<>();
    for (int i = 0; i < ownCalls.size(); i++) {
      final Json id = Json.of(ownCalls.get(i).id());
      final Json result = Json.of(results.get(i));
      switch (format) {
        case CHAT ->
            history.add(
                Json.object("role", Json.of("tool"), "tool_call_id", id, "content", result));
        case RESPONSES ->
            history.add(
                Json.object(
                    "type", Json.of("function_call_output"), "call_id", id, "output", result));
        case ANTHROPIC ->
            blocks.add(
                Json.object("type", Json.of("tool_result"), "tool_use_id", id, "content", result));
      }
    }
    if (!blocks.isEmpty()) {
      history.add(Json.object("role", Json.of("user"), "content", new Json.Arr(blocks)));
    }
    return request.with(format.history(), new Json.Arr(history));
  }

  private static boolean isStored(final Json.Obj request) {
    return !(request.get("store") instanceof Json.Bool(final boolean value)) || value;
  }

  /** The provider cannot look up items that it did not store. */
  private static List<Json> withoutReferences(final List<Json> items) {
    return items.stream()
        .filter(
            item ->
                !(item instanceof final Json.Obj object
                    && "reasoning".equals(object.text("type"))
                    && object.text("encrypted_content") == null))
        .map(item -> item instanceof final Json.Obj object ? (Json) object.without("id") : item)
        .toList();
  }
}
