package io.github.ghiloufibg.svigrum.transforms;

import io.github.ghiloufibg.svigrum.core.json.Json;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * A changed value inside a message, kept apart from the message so that it also fits when the agent
 * sends the message again with its cache marks elsewhere.
 *
 * @param path member names and list positions that lead to the value
 */
record Edit(List<Object> path, Json value) {

  static List<Edit> between(final Json original, final Json rewritten) {
    final List<Edit> edits = new ArrayList<>();
    collect(original, rewritten, List.of(), edits);
    return List.copyOf(edits);
  }

  private static void collect(
      final Json original, final Json rewritten, final List<Object> path, final List<Edit> edits) {
    if (original.equals(rewritten)) {
      return;
    }
    if (original instanceof Json.Obj(final Map<String, Json> before)
        && rewritten instanceof Json.Obj(final Map<String, Json> after)
        && before.keySet().equals(after.keySet())) {
      before.forEach((name, value) -> collect(value, after.get(name), plus(path, name), edits));
    } else if (original instanceof Json.Arr(final List<Json> before)
        && rewritten instanceof Json.Arr(final List<Json> after)
        && before.size() == after.size()) {
      for (int i = 0; i < before.size(); i++) {
        collect(before.get(i), after.get(i), plus(path, i), edits);
      }
    } else {
      edits.add(new Edit(path, rewritten));
    }
  }

  private static List<Object> plus(final List<Object> path, final Object step) {
    final List<Object> longer = new ArrayList<>(path);
    longer.add(step);
    return List.copyOf(longer);
  }

  static Json apply(final List<Edit> edits, final Json original) {
    Json current = original;
    for (final Edit edit : edits) {
      current = edit.apply(current, 0);
    }
    return current;
  }

  private Json apply(final Json current, final int depth) {
    if (depth == path.size()) {
      return value instanceof Json.Str && onlyTextBlock(current) instanceof final Json.Obj block
          ? Json.array(block.with("text", value))
          : value;
    }
    return switch (current) {
      case Json.Obj(final Map<String, Json> members) -> {
        final Map<String, Json> copy = new LinkedHashMap<>(members);
        copy.computeIfPresent((String) path.get(depth), (name, inner) -> apply(inner, depth + 1));
        yield new Json.Obj(copy);
      }
      case Json.Arr(final List<Json> items) -> {
        final List<Json> copy = new ArrayList<>(items);
        final int index = (Integer) path.get(depth);
        copy.set(index, apply(copy.get(index), depth + 1));
        yield new Json.Arr(copy);
      }
      // The agent sent a text block before and sends the plain text now.
      default -> value;
    };
  }

  /** The block of a list that holds one text and nothing else, or {@code null}. */
  static Json.Obj onlyTextBlock(final Json content) {
    return content instanceof Json.Arr(final List<Json> blocks)
            && blocks.size() == 1
            && blocks.getFirst() instanceof final Json.Obj block
            && "text".equals(block.text("type"))
            && block.text("text") != null
        ? block
        : null;
  }
}
