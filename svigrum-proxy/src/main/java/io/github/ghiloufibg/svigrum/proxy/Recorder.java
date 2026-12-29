package io.github.ghiloufibg.svigrum.proxy;

import io.github.ghiloufibg.svigrum.core.ApiFormat;
import io.github.ghiloufibg.svigrum.metrics.AnswerTokens;
import io.github.ghiloufibg.svigrum.metrics.RequestLog;
import io.github.ghiloufibg.svigrum.metrics.RequestRecord;
import java.io.IOException;
import java.io.OutputStream;
import java.util.Optional;
import java.util.OptionalInt;

/** Passes an answer on, and records the request's figures once it is complete. */
final class Recorder extends OutputStream {
  private final OutputStream agent;
  private final ApiFormat format;
  private final RequestRecord entry;
  private final Optional<RequestLog> log;
  private final AnswerTokens tokens = new AnswerTokens();

  Recorder(
      final OutputStream agent,
      final ApiFormat format,
      final RequestRecord entry,
      final Optional<RequestLog> log) {
    this.agent = agent;
    this.format = format;
    this.entry = entry;
    this.log = log;
  }

  void complete() {
    if (log.isEmpty()) {
      return;
    }
    final OptionalInt visible = tokens.visible();
    log.get()
        .append(
            entry.with(
                tokens.usage(format),
                entry
                    .answer()
                    .filter(answer -> visible.isPresent())
                    .map(
                        answer ->
                            new RequestRecord.Answer(
                                answer.isHeldOut(), answer.group(), visible.getAsInt()))));
  }

  @Override
  public void write(final int value) throws IOException {
    write(new byte[] {(byte) value}, 0, 1);
  }

  @Override
  public void write(final byte[] source, final int offset, final int count) throws IOException {
    agent.write(source, offset, count);
    tokens.add(source, offset, count);
  }

  @Override
  public void flush() throws IOException {
    agent.flush();
  }

  @Override
  public void close() throws IOException {
    agent.close();
  }
}
