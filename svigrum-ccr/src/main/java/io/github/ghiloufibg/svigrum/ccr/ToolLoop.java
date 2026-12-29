// Ported from Headroom 0.46.0: headroom/ccr/response_handler.py
// Copyright 2025 Headroom Contributors. Licensed under the Apache License, Version 2.0.
package io.github.ghiloufibg.svigrum.ccr;

import io.github.ghiloufibg.svigrum.core.ApiFormat;
import io.github.ghiloufibg.svigrum.core.SvigrumWireFormatException;
import io.github.ghiloufibg.svigrum.core.json.Json;
import io.github.ghiloufibg.svigrum.core.json.JsonReader;
import io.github.ghiloufibg.svigrum.core.json.JsonWriter;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/** Answers the model's calls of the proxy's own tools, so that the agent never sees them. */
public final class ToolLoop {
  private static final int MAX_ROUNDS = 5;

  /** For models that go on calling the tool although they must not any more. */
  private static final int LAST_ROUND = 8;

  private static final int MAX_WITHHELD = 1000;

  /** Client errors that have nothing to do with the size or content of a request. */
  private static final Set<Integer> NOT_ABOUT_CONTENT = Set.of(401, 403, 404, 408, 409, 429);

  private static final String DOES_NOT_FIT =
      "The result does not fit into this conversation. Run the tool again with a narrower scope"
          + " if you need more of its output.";

  /** Sends further requests to the provider. */
  @FunctionalInterface
  public interface Upstream {
    Answer send(Json.Obj request) throws IOException;
  }

  public record Answer(int status, InputStream body) {}

  private final OriginalStore store;

  /** Results of calls that came together with calls of the agent's tools, by their ids. */
  private final Map<String, List<Supplier<String>>> withheld =
      Collections.synchronizedMap(
          new LinkedHashMap<>() {
            private static final long serialVersionUID = 1L;

            @Override
            protected boolean removeEldestEntry(
                final Map.Entry<String, List<Supplier<String>>> eldest) {
              return size() > MAX_WITHHELD;
            }
          });

  public ToolLoop(final OriginalStore store) {
    this.store = store;
  }

  /** Lets the model ask for originals. */
  public OwnTools retrieval() {
    return new OwnTools(
        Map.of(RetrievalTool.NAME, arguments -> RetrievalTool.answer(store, arguments)));
  }

  /**
   * What to add to the output of a call of the agent's tools: the model asked for it in the same
   * turn, when the proxy could not continue without the agent.
   */
  public Optional<String> additions(final String callId) {
    final List<Supplier<String>> results = withheld.get(callId);
    return results == null
        ? Optional.empty()
        : Optional.of(results.stream().map(Supplier::get).collect(Collectors.joining("\n\n")));
  }

  /** The text goes with the first of the agent's calls, whose output comes back next. */
  private void withhold(final Turn turn, final OwnTools tools) {
    if (!turn.ownCalls().isEmpty() && !turn.otherCalls().isEmpty()) {
      withheld.put(
          turn.otherCalls().getFirst(),
          turn.ownCalls().stream().map(call -> result(call, tools)).toList());
    }
  }

  /** Originals are long, so they are only looked up when needed. Other calls may change things. */
  private static Supplier<String> result(final Turn.Call call, final OwnTools tools) {
    final String label = "[Result of " + call.name() + "(" + call.arguments() + ")]\n";
    if (call.name().equals(RetrievalTool.NAME)) {
      return () -> label + tools.answer(call);
    }
    final String result = label + tools.answer(call);
    return () -> result;
  }

  /** Copies a streamed answer to the agent, continued after each call for the proxy. */
  public void stream(
      final ApiFormat format,
      final Json.Obj request,
      final OwnTools tools,
      final InputStream answer,
      final OutputStream agent,
      final Upstream upstream)
      throws IOException {
    final StreamFilter filter = StreamFilter.of(format, agent, tools);
    Json.Obj current = request;
    InputStream source = answer;
    for (int round = 1; true; round++) {
      try (InputStream open = source) {
        final SseReader reader = new SseReader(open);
        Optional<List<SseEvent>> events = reader.next();
        while (events.isPresent()) {
          for (final SseEvent event : events.get()) {
            filter.accept(event);
          }
          filter.flush();
          events = reader.next();
        }
      }
      final Turn turn = filter.turn();
      if (!filter.isHeld()) {
        withhold(turn, tools);
        return;
      }
      final FollowUp next = follow(format, current, tools, turn, round, upstream);
      if (next.answer().status() != 200) {
        next.answer().body().close();
        // The agent sees a broken connection and tries again.
        throw new IOException(
            "The provider refused the result of a call: HTTP " + next.answer().status());
      }
      current = next.request();
      source = next.answer().body();
      filter.next();
    }
  }

  /** The answer for the agent, with its status. */
  public record Complete(int status, byte[] body) {}

  /** Returns the final answer of the model, after answering its calls for the proxy. */
  public Complete complete(
      final ApiFormat format,
      final Json.Obj request,
      final OwnTools tools,
      final byte[] body,
      final Upstream upstream)
      throws IOException {
    Json.Obj current = request;
    byte[] bytes = body;
    final List<Json> before = new ArrayList<>();
    for (int round = 1; true; round++) {
      final Json.Obj answer;
      try {
        answer = JsonReader.readObject(bytes);
      } catch (final SvigrumWireFormatException e) {
        return new Complete(200, bytes);
      }
      final Turn turn = CompleteAnswers.read(format, answer, tools);
      if (!turn.isOnlyForProxy()) {
        withhold(turn, tools);
        return new Complete(
            200,
            before.isEmpty() && turn.ownCalls().isEmpty() && tools.hiddenIn(answer).equals(answer)
                ? bytes
                : JsonWriter.COMPACT.writeBytes(
                    CompleteAnswers.clean(format, answer, before, tools)));
      }
      before.addAll(CompleteAnswers.said(format, answer, tools));
      final FollowUp next = follow(format, current, tools, turn, round, upstream);
      try (InputStream source = next.answer().body()) {
        bytes = source.readAllBytes();
      }
      if (next.answer().status() != 200) {
        return new Complete(next.answer().status(), bytes);
      }
      current = next.request();
    }
  }

  private record FollowUp(Json.Obj request, Answer answer) {}

  private FollowUp follow(
      final ApiFormat format,
      final Json.Obj request,
      final OwnTools tools,
      final Turn turn,
      final int round,
      final Upstream upstream)
      throws IOException {
    if (round > LAST_ROUND) {
      throw new IOException("The model does nothing but call the tools of the proxy");
    }
    final List<String> results = turn.ownCalls().stream().map(tools::answer).toList();
    Json.Obj next = turn.followUp(format, request, results);
    if (round >= MAX_ROUNDS) {
      next = next.with("tool_choice", noTools(format));
    }
    final Answer answer = upstream.send(next);
    final boolean isAboutContent =
        answer.status() >= 400
            && answer.status() < 500
            && !NOT_ABOUT_CONTENT.contains(answer.status());
    if (!isAboutContent) {
      return new FollowUp(next, answer);
    }
    answer.body().close();
    final Json.Obj shorter =
        turn.followUp(format, request, results.stream().map(result -> DOES_NOT_FIT).toList());
    return new FollowUp(shorter, upstream.send(shorter));
  }

  private static Json noTools(final ApiFormat format) {
    return format == ApiFormat.ANTHROPIC ? Json.object("type", Json.of("none")) : Json.of("none");
  }
}
