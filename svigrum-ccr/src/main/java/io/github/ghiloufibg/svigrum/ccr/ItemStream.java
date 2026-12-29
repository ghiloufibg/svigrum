package io.github.ghiloufibg.svigrum.ccr;

import io.github.ghiloufibg.svigrum.core.json.Json;
import java.io.IOException;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** Streamed answers of the Responses API, which consist of output items. */
final class ItemStream extends StreamFilter {
  private final Map<Integer, Json.Obj> items = new TreeMap<>();
  private final Map<Integer, Integer> places = new HashMap<>();
  private final List<Json> forwarded = new ArrayList<>();
  private int nextPlace;
  private long nextNumber;
  private boolean isContinued;
  private boolean isHeld;

  /**
   * The end of a reasoning item. The provider refuses a history in which such an item is not
   * followed by what it led to, so the agent must not keep the reasoning before a call that it
   * never sees.
   */
  private SseEvent reasoning;

  ItemStream(final OutputStream out, final OwnTools tools) {
    super(out, tools);
  }

  @Override
  void accept(final SseEvent event) throws IOException {
    final Json.Obj data = event.data();
    switch (event.type()) {
      case "response.created", "response.queued", "response.in_progress" -> {
        if (!isContinued) {
          send(event, data);
        }
      }
      case "response.output_item.added" -> {
        final Json.Obj item = item(data);
        if (!tools.has(item)) {
          sendReasoning();
          places.put(index(data, "output_index"), nextPlace++);
          sendAtPlace(event);
        }
      }
      case "response.output_item.done" -> {
        final int index = index(data, "output_index");
        final Json.Obj item = item(data);
        items.put(index, item);
        if (tools.has(item)) {
          return;
        }
        if (!places.containsKey(index)) {
          sendReasoning();
          places.put(index, nextPlace++);
        }
        if ("reasoning".equals(item.text("type"))) {
          reasoning = event;
        } else {
          sendAtPlace(event);
          forwarded.add(item);
        }
      }
      case "response.completed", "response.incomplete", "response.failed" -> {
        isHeld = event.type().equals("response.completed") && turn(data).isOnlyForProxy();
        if (!isHeld) {
          sendReasoning();
          sendEnd(event);
        }
      }
      default -> {
        if (data == null || !data.members().containsKey("output_index")) {
          send(event, data);
        } else {
          sendAtPlace(event);
        }
      }
    }
  }

  private static Json.Obj item(final Json.Obj data) {
    return data.get("item") instanceof final Json.Obj item ? item : Json.object();
  }

  private void sendReasoning() throws IOException {
    if (reasoning != null) {
      sendAtPlace(reasoning);
      forwarded.add(item(reasoning.data()));
      reasoning = null;
    }
  }

  private void sendAtPlace(final SseEvent event) throws IOException {
    final Integer place = places.get(index(event.data(), "output_index"));
    if (place != null) {
      send(event, event.data().with("output_index", Json.of(place)));
    }
  }

  private void sendEnd(final SseEvent event) throws IOException {
    final boolean hasChanged = isContinued || items.values().stream().anyMatch(tools::has);
    final Json.Obj data = event.data();
    send(
        event,
        hasChanged && data.get("response") instanceof final Json.Obj response
            ? data.with("response", response.with("output", new Json.Arr(forwarded)))
            : data);
  }

  private void send(final SseEvent event, final Json.Obj original) throws IOException {
    final Json.Obj data =
        original != null && original.get("response") instanceof final Json.Obj response
            ? original.with("response", tools.hiddenIn(response))
            : original;
    if (data == null) {
      forward(event);
    } else if (data.members().containsKey("sequence_number")) {
      if (nextNumber == 0) {
        nextNumber = index(data, "sequence_number");
      }
      forward(event, data.with("sequence_number", Json.of(nextNumber++)));
    } else {
      forward(event, data);
    }
  }

  @Override
  boolean isHeld() {
    return isHeld;
  }

  @Override
  Turn turn() {
    return CompleteAnswers.itemTurn(List.copyOf(items.values()), tools);
  }

  /** Some providers only list the items at the end. */
  private Turn turn(final Json.Obj end) {
    if (items.isEmpty() && end.get("response") instanceof final Json.Obj response) {
      final List<Json> output = response.list("output");
      for (int i = 0; i < output.size(); i++) {
        if (output.get(i) instanceof final Json.Obj item) {
          items.put(i, item);
          if (!tools.has(item)) {
            forwarded.add(item);
          }
        }
      }
    }
    return turn();
  }

  @Override
  void next() {
    items.clear();
    places.clear();
    reasoning = null;
    isContinued = true;
    isHeld = false;
  }
}
