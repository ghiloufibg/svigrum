// Ported from Headroom 0.46.0: headroom/proxy/tool_schema_compaction.py
// Copyright 2025 Headroom Contributors. Licensed under the Apache License, Version 2.0.
package io.github.ghiloufibg.svigrum.transforms;

import io.github.ghiloufibg.svigrum.core.json.Json;
import io.github.ghiloufibg.svigrum.core.json.JsonWriter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Leaves out what a model does not need to use a tool. */
final class ToolSchemas {
  private static final Set<String> UNUSED =
      Set.of(
          "$id",
          "$schema",
          "$comment",
          "deprecated",
          "examples",
          "example",
          "markdownDescription",
          "readOnly",
          "title",
          "writeOnly");

  private ToolSchemas() {}

  /** Returns the tools themselves if that does not make them shorter. */
  static Json.Arr compact(final Json.Arr tools) {
    final Json.Arr compacted = (Json.Arr) compact(tools, "");
    return length(compacted) < length(tools) ? compacted : tools;
  }

  private static int length(final Json value) {
    return PythonText.length(JsonWriter.COMPACT.write(value));
  }

  private static Json compact(final Json value, final String parent) {
    return switch (value) {
      case Json.Arr(final List<Json> items) -> {
        final List<Json> compacted = new ArrayList<>(items.size());
        items.forEach(item -> compacted.add(compact(item, parent)));
        yield new Json.Arr(compacted);
      }
      case Json.Obj(final Map<String, Json> members) -> {
        final Map<String, Json> compacted = new LinkedHashMap<>();
        members.forEach(
            (name, member) -> {
              if (parent.equals("properties") || !UNUSED.contains(name)) {
                compacted.put(
                    name,
                    name.equals("description") && member instanceof Json.Str(final String text)
                        ? Json.of(String.join(" ", PythonText.words(text)))
                        : compact(member, name));
              }
            });
        yield new Json.Obj(compacted);
      }
      default -> value;
    };
  }
}
