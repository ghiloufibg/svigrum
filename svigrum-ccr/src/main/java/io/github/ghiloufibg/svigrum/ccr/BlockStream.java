package io.github.ghiloufibg.svigrum.ccr;

import io.github.ghiloufibg.svigrum.core.SvigrumWireFormatException;
import io.github.ghiloufibg.svigrum.core.json.Json;
import io.github.ghiloufibg.svigrum.core.json.JsonReader;
import java.io.IOException;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** Streamed answers of the Anthropic API, which consist of content blocks. */
final class BlockStream extends StreamFilter {
  private static final class Block {
    private final Json.Obj start;
    private final Map<String, StringBuilder> texts = new HashMap<>();
    private final List<Json> citations = new ArrayList<>();

    Block(final Json.Obj start) {
      this.start = start;
    }

    void add(final Json.Obj delta) {
      delta
          .members()
          .forEach(
              (name, value) -> {
                if (!name.equals("type") && value instanceof Json.Str(final String text)) {
                  texts.computeIfAbsent(name, key -> new StringBuilder()).append(text);
                } else if (name.equals("citation")) {
                  citations.add(value);
                }
              });
    }

    String arguments() {
      final StringBuilder json = texts.get("partial_json");
      return json == null || json.isEmpty() ? "{}" : json.toString();
    }

    Json.Obj complete() {
      Json.Obj block = start;
      for (final Map.Entry<String, StringBuilder> text : texts.entrySet()) {
        final String name = text.getKey();
        if (!name.equals("partial_json")) {
          final String before = start.text(name) == null ? "" : start.text(name);
          block = block.with(name, Json.of(before + text.getValue()));
        }
      }
      if (texts.containsKey("partial_json")) {
        block = block.with("input", input());
      }
      return citations.isEmpty() ? block : block.with("citations", new Json.Arr(citations));
    }

    private Json input() {
      try {
        return JsonReader.read(arguments());
      } catch (final SvigrumWireFormatException e) {
        return Json.object();
      }
    }

    boolean isEmptyText() {
      return "text".equals(start.text("type")) && "".equals(complete().text("text"));
    }
  }

  private final Map<Integer, Block> blocks = new TreeMap<>();
  private final Map<Integer, Integer> places = new HashMap<>();
  private int nextPlace;
  private boolean isContinued;
  private boolean isHeld;

  BlockStream(final OutputStream out, final OwnTools tools) {
    super(out, tools);
  }

  @Override
  void accept(final SseEvent event) throws IOException {
    final Json.Obj data = event.data();
    switch (event.type()) {
      case "message_start" -> {
        if (!isContinued) {
          forward(event);
        }
      }
      case "content_block_start" -> {
        final int index = index(data, "index");
        if (data.get("content_block") instanceof final Json.Obj block) {
          blocks.put(index, new Block(block));
          if (tools.has(block)) {
            return;
          }
        }
        places.put(index, nextPlace++);
        forward(event, atPlace(data, index));
      }
      case "content_block_delta", "content_block_stop" -> {
        final int index = index(data, "index");
        if (data.get("delta") instanceof final Json.Obj delta && blocks.containsKey(index)) {
          blocks.get(index).add(delta);
        }
        if (places.containsKey(index)) {
          forward(event, atPlace(data, index));
        }
      }
      case "message_delta" -> {
        isHeld = turn().isOnlyForProxy();
        if (!isHeld) {
          forward(event);
        }
      }
      case "message_stop" -> {
        if (!isHeld) {
          forward(event);
        }
      }
      default -> forward(event);
    }
  }

  private Json.Obj atPlace(final Json.Obj data, final int index) {
    return data.with("index", Json.of(places.get(index)));
  }

  @Override
  boolean isHeld() {
    return isHeld;
  }

  @Override
  Turn turn() {
    final List<Json> content = new ArrayList<>();
    final List<Turn.Call> ownCalls = new ArrayList<>();
    final List<String> otherCalls = new ArrayList<>();
    for (final Block block : blocks.values()) {
      if (!block.isEmptyText()) {
        content.add(block.complete());
      }
      if (tools.has(block.start)) {
        ownCalls.add(
            new Turn.Call(block.start.text("id"), block.start.text("name"), block.arguments()));
      } else if ("tool_use".equals(block.start.text("type"))) {
        otherCalls.add(block.start.text("id"));
      }
    }
    return new Turn(
        List.of(Json.object("role", Json.of("assistant"), "content", new Json.Arr(content))),
        ownCalls,
        otherCalls);
  }

  @Override
  void next() {
    blocks.clear();
    places.clear();
    isContinued = true;
    isHeld = false;
  }
}
