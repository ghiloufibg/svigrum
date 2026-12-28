package io.github.ghiloufibg.svigrum.proxy;

import io.github.ghiloufibg.svigrum.metrics.OutputTokens;
import io.github.ghiloufibg.svigrum.metrics.RequestLog;
import io.github.ghiloufibg.svigrum.metrics.RequestRecord;
import java.io.IOException;
import java.io.OutputStream;
import java.util.Optional;
import java.util.OptionalInt;

/** Passes an answer on, and records the request's figures once it is complete. */
final class Recorder extends OutputStream {
  private final OutputStream agent;
  private final RequestRecord entry;
  private final Optional<RequestLog> log;
  private final Optional<OutputTokens> tokens;

  Recorder(final OutputStream agent, final RequestRecord entry, final Optional<RequestLog> log) {
    this.agent = agent;
    this.entry = entry;
    this.log = log;
    tokens = entry.answer().map(answer -> new OutputTokens());
  }

  void complete() {
    final OptionalInt count = tokens.map(OutputTokens::visible).orElse(OptionalInt.empty());
    log.ifPresent(
        target ->
            target.append(
                entry.withAnswer(
                    count.isEmpty()
                        ? Optional.empty()
                        : entry
                            .answer()
                            .map(
                                answer ->
                                    new RequestRecord.Answer(
                                        answer.isHeldOut(), answer.group(), count.getAsInt())))));
  }

  @Override
  public void write(final int value) throws IOException {
    write(new byte[] {(byte) value}, 0, 1);
  }

  @Override
  public void write(final byte[] source, final int offset, final int count) throws IOException {
    agent.write(source, offset, count);
    tokens.ifPresent(counter -> counter.add(source, offset, count));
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
