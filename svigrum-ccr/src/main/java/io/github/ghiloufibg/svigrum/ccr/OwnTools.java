package io.github.ghiloufibg.svigrum.ccr;

import io.github.ghiloufibg.svigrum.core.json.Json;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.UnaryOperator;

/**
 * The tools that the proxy added to a request. It answers their calls itself, since the agent does
 * not know them.
 *
 * @param answers what each tool returns for the arguments of a call, which are JSON text
 */
public record OwnTools(Map<String, UnaryOperator<String>> answers) {
  public static final OwnTools NONE = new OwnTools(Map.of());

  public OwnTools {
    answers = Map.copyOf(answers);
  }

  public boolean isEmpty() {
    return answers.isEmpty();
  }

  public OwnTools and(final OwnTools others) {
    final Map<String, UnaryOperator<String>> all = new LinkedHashMap<>(answers);
    all.putAll(others.answers);
    return new OwnTools(all);
  }

  boolean has(final Json.Obj named) {
    return named.text("name") != null && answers.containsKey(named.text("name"));
  }

  /** Whether the beginning of a name may become the name of one of these tools. */
  boolean mayBecome(final String start) {
    return answers.keySet().stream().anyMatch(name -> name.startsWith(start));
  }

  String answer(final Turn.Call call) {
    return answers.get(call.name()).apply(call.arguments());
  }

  /** A provider may repeat the tools of the request, but the agent did not send these. */
  Json.Obj hiddenIn(final Json.Obj response) {
    final List<Json> tools = response.list("tools");
    final List<Json> kept = tools.stream().filter(tool -> !declares(tool)).toList();
    return kept.size() == tools.size() ? response : response.with("tools", new Json.Arr(kept));
  }

  private boolean declares(final Json item) {
    return item instanceof final Json.Obj tool
        && has(tool.get("function") instanceof final Json.Obj function ? function : tool);
  }
}
