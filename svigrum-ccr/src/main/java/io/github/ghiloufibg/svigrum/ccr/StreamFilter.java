package io.github.ghiloufibg.svigrum.ccr;

import io.github.ghiloufibg.svigrum.core.ApiFormat;
import io.github.ghiloufibg.svigrum.core.json.Json;
import java.io.IOException;
import java.io.OutputStream;

/**
 * Forwards a streamed answer without the calls that the proxy answers. If there is nothing else for
 * the agent to do, it also holds back the end, and what the model says next follows as part of the
 * same answer.
 */
abstract sealed class StreamFilter permits ChatStream, ItemStream, BlockStream {
  private final OutputStream out;
  final OwnTools tools;

  StreamFilter(final OutputStream out, final OwnTools tools) {
    this.out = out;
    this.tools = tools;
  }

  static StreamFilter of(final ApiFormat format, final OutputStream out, final OwnTools tools) {
    return switch (format) {
      case CHAT -> new ChatStream(out, tools);
      case RESPONSES -> new ItemStream(out, tools);
      case ANTHROPIC -> new BlockStream(out, tools);
    };
  }

  abstract void accept(SseEvent event) throws IOException;

  /** Whether the end was held back, so that the answer has to be continued. */
  abstract boolean isHeld();

  /** What the model said since the start or the last {@link #next}. */
  abstract Turn turn();

  /** Prepares for the continuation of the answer. */
  abstract void next();

  final void forward(final SseEvent event) throws IOException {
    out.write(event.raw());
  }

  /** Keeps the original bytes if nothing changed. */
  final void forward(final SseEvent event, final Json.Obj data) throws IOException {
    out.write(data.equals(event.data()) ? event.raw() : event.with(data));
  }

  final void flush() throws IOException {
    out.flush();
  }

  static int index(final Json.Obj data, final String name) {
    return data.get(name) instanceof final Json.Num number ? (int) number.asDouble() : 0;
  }
}
