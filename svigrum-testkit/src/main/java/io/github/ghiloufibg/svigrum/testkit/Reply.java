package io.github.ghiloufibg.svigrum.testkit;

import java.time.Duration;
import java.util.List;
import java.util.Map;

/** How the fake provider reacts to one request. */
public sealed interface Reply {
  /** A well-formed answer, in the format and streaming mode of the request. */
  record Model(Answer answer) implements Reply {}

  /** Exact bytes, sent in the given pieces with a pause after each. */
  record Raw(int status, Map<String, String> headers, List<byte[]> pieces, Duration pause)
      implements Reply {
    public Raw(final int status, final Map<String, String> headers, final byte[] body) {
      this(status, headers, List.of(body), Duration.ZERO);
    }
  }

  /** Sends some bytes of a stream, then drops the connection. */
  record Broken(byte[] sent) implements Reply {}

  static Reply text(final String text) {
    return new Model(new Answer.Text(text));
  }

  static Reply call(final String id, final String tool, final String arguments) {
    return new Model(new Answer.ToolCall(id, tool, arguments));
  }
}
