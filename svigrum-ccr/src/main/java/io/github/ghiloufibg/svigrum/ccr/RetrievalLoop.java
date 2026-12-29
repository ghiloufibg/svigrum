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

/** Answers the model's retrieval calls, so that the agent never sees them. */
public final class RetrievalLoop {
  private static final int MAX_ROUNDS = 5;

  /** For models that go on calling the tool although they must not any more. */
  private static final int LAST_ROUND = 8;

  private static final int MAX_WITHHELD = 1000;

  /** Client errors that have nothing to do with the size or content of a request. */
  private static final Set<Integer> NOT_ABOUT_CONTENT = Set.of(401, 403, 404, 408, 409, 429);

  private static final String DOES_NOT_FIT =
      "The original does not fit into this conversation. Run the tool again with a narrower scope"
          + " if you need more of its output.";

  /** Sends further requests to the provider. */
  @FunctionalInterface
  public interface Upstream {
    Answer send(Json.Obj request) throws IOException;
  }

  public record Answer(int status, InputStream body) {}

  private final OriginalStore store;

  /** Results of retrievals that came together with calls of the agent's tools, by their ids. */
  private final Map<String, List<Turn.Call>> withheld =
      Collections.synchronizedMap(
          new LinkedHashMap<>() {
            private static final long serialVersionUID = 1L;

            @Override
            protected boolean removeEldestEntry(final Map.Entry<String, List<Turn.Call>> eldest) {
              return size() > MAX_WITHHELD;
            }
          });

  public RetrievalLoop(final OriginalStore store) {
    this.store = store;
  }

  /**
   * What to add to the output of a call of the agent's tools: the model asked for it in the same
   * turn, when the proxy could not continue without the agent.
   */
  public Optional<String> additions(final String callId) {
    final List<Turn.Call> calls = withheld.get(callId);
    return calls == null ? Optional.empty() : Optional.of(String.join("\n\n", labelled(calls)));
  }

  private List<String> labelled(final List<Turn.Call> calls) {
    return calls.stream()
        .map(
            call ->
                "[Result of "
                    + RetrievalTool.NAME
                    + "("
                    + call.arguments()
                    + ")]\n"
                    + RetrievalTool.answer(store, call.arguments()))
        .toList();
  }

  /** The text goes with the first of the agent's calls, whose output comes back next. */
  private void withhold(final Turn turn) {
    if (!turn.retrievals().isEmpty() && !turn.otherCalls().isEmpty()) {
      withheld.put(turn.otherCalls().getFirst(), turn.retrievals());
    }
  }

  /** Copies a streamed answer to the agent, with the answers to retrieval calls in it. */
  public void stream(
      final ApiFormat format,
      final Json.Obj request,
      final InputStream answer,
      final OutputStream agent,
      final Upstream upstream)
      throws IOException {
    final StreamFilter filter = StreamFilter.of(format, agent);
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
        withhold(turn);
        return;
      }
      final FollowUp next = follow(format, current, turn, round, upstream);
      if (next.answer().status() != 200) {
        next.answer().body().close();
        // The agent sees a broken connection and tries again.
        throw new IOException(
            "The provider refused the result of a retrieval: HTTP " + next.answer().status());
      }
      current = next.request();
      source = next.answer().body();
      filter.next();
    }
  }

  /** The answer for the agent, with its status. */
  public record Complete(int status, byte[] body) {}

  /** Returns the final answer of the model, after answering its retrieval calls. */
  public Complete complete(
      final ApiFormat format, final Json.Obj request, final byte[] body, final Upstream upstream)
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
      final Turn turn = CompleteAnswers.read(format, answer);
      if (!turn.isOnlyRetrieval()) {
        withhold(turn);
        return new Complete(
            200,
            before.isEmpty()
                    && turn.retrievals().isEmpty()
                    && RetrievalTool.withoutTool(answer).equals(answer)
                ? bytes
                : JsonWriter.COMPACT.writeBytes(CompleteAnswers.clean(format, answer, before)));
      }
      before.addAll(CompleteAnswers.said(format, answer));
      final FollowUp next = follow(format, current, turn, round, upstream);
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
      final Turn turn,
      final int round,
      final Upstream upstream)
      throws IOException {
    if (round > LAST_ROUND) {
      throw new IOException("The model does nothing but retrieve originals");
    }
    final List<String> results =
        turn.retrievals().stream()
            .map(call -> RetrievalTool.answer(store, call.arguments()))
            .toList();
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
