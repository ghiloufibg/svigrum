package io.github.ghiloufibg.svigrum.ccr;

import io.github.ghiloufibg.svigrum.core.SvigrumWireFormatException;
import io.github.ghiloufibg.svigrum.core.json.Json;
import io.github.ghiloufibg.svigrum.core.json.JsonReader;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/** Splits a stream into events, as soon as they are complete. */
final class SseReader {
  private static final int BUFFER = 16 * 1024;

  private final InputStream source;
  private final byte[] buffer = new byte[BUFFER];
  private final ByteArrayOutputStream event = new ByteArrayOutputStream();
  private boolean isLineEmpty = true;
  private boolean isAtEnd;

  SseReader(final InputStream source) {
    this.source = source;
  }

  /** Waits for more events. Returns nothing at the end of the stream. */
  Optional<List<SseEvent>> next() throws IOException {
    if (isAtEnd) {
      return Optional.empty();
    }
    final List<SseEvent> events = new ArrayList<>();
    while (events.isEmpty()) {
      final int count = source.read(buffer);
      if (count < 0) {
        isAtEnd = true;
        return event.size() == 0 ? Optional.empty() : Optional.of(List.of(finish()));
      }
      int start = 0;
      for (int i = 0; i < count; i++) {
        if (buffer[i] == '\n') {
          if (isLineEmpty) {
            event.write(buffer, start, i + 1 - start);
            start = i + 1;
            events.add(finish());
          }
          isLineEmpty = true;
        } else if (buffer[i] != '\r') {
          isLineEmpty = false;
        }
      }
      event.write(buffer, start, count - start);
    }
    return Optional.of(events);
  }

  private SseEvent finish() {
    final byte[] raw = event.toByteArray();
    event.reset();
    String name = null;
    final StringBuilder data = new StringBuilder();
    for (final String line : new String(raw, StandardCharsets.UTF_8).split("\r?\n")) {
      if (line.startsWith("event:")) {
        name = line.substring("event:".length()).strip();
      } else if (line.startsWith("data:")) {
        data.append(line, "data:".length(), line.length()).append('\n');
      }
    }
    return new SseEvent(raw, name, parse(data.toString().strip()));
  }

  private static Json.Obj parse(final String data) {
    if (!data.startsWith("{")) {
      return null;
    }
    try {
      return JsonReader.read(data) instanceof final Json.Obj object ? object : null;
    } catch (final SvigrumWireFormatException e) {
      return null;
    }
  }
}
