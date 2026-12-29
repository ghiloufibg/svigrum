package io.github.ghiloufibg.svigrum.metrics;

import io.github.ghiloufibg.svigrum.core.ApiFormat;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.regex.Pattern;

/**
 * Finds the numbers of tokens in an answer that is passed on. All formats report them near the end,
 * and Anthropic's also at the start, so only these parts of the answer are kept.
 */
public final class AnswerTokens {
  private static final int KEPT_START = 8 * 1024;
  private static final int KEPT_END = 64 * 1024;
  // Quotes inside of a string have a backslash, so text that the model wrote never matches.
  private static final String NUMBER = ")\"\\s*:\\s*(\\d{1,9})";
  private static final Pattern INPUT = number("input_tokens|prompt_tokens");
  private static final Pattern OUTPUT = number("output_tokens|completion_tokens");
  private static final Pattern REASONING = number("reasoning_tokens");
  private static final Pattern CACHED = number("cached_tokens");
  private static final Pattern CACHE_WRITE = number("cache_write_tokens");
  private static final Pattern READ = number("cache_read_input_tokens");
  private static final Pattern WRITE = number("cache_creation_input_tokens");
  private static final Pattern LONG_WRITE = number("ephemeral_1h_input_tokens");

  private final byte[] first = new byte[KEPT_START];
  private final byte[] last = new byte[KEPT_END];
  private long length;

  private static Pattern number(final String names) {
    return Pattern.compile("(?<!\\\\)\"(?:" + names + NUMBER);
  }

  public void add(final byte[] source, final int offset, final int count) {
    if (length < KEPT_START) {
      System.arraycopy(
          source, offset, first, (int) length, (int) Math.min(count, KEPT_START - length));
    }
    final int skipped = Math.max(0, count - KEPT_END);
    length += skipped;
    for (int i = offset + skipped; i < offset + count; i++) {
      last[(int) (length++ % KEPT_END)] = source[i];
    }
  }

  private String end() {
    if (length <= KEPT_END) {
      return new String(last, 0, (int) length, StandardCharsets.UTF_8);
    }
    final int start = (int) (length % KEPT_END);
    return new String(last, start, KEPT_END - start, StandardCharsets.ISO_8859_1)
        + new String(last, 0, start, StandardCharsets.ISO_8859_1);
  }

  /** The tokens that the agent sees, without the model's reasoning; nothing if not reported. */
  public OptionalInt visible() {
    final String text = end();
    final int output = largest(OUTPUT, text);
    return output < 0
        ? OptionalInt.empty()
        : OptionalInt.of(Math.max(0, output - Math.max(0, largest(REASONING, text))));
  }

  /** What the provider charges for, if it said so. */
  public Optional<Usage> usage(final ApiFormat format) {
    final String text =
        new String(
                Arrays.copyOf(first, (int) Math.min(length, KEPT_START)),
                StandardCharsets.ISO_8859_1)
            + "\n"
            + end();
    final int input = largest(INPUT, text);
    if (input < 0) {
      return Optional.empty();
    }
    final int output = Math.max(0, largest(OUTPUT, text));
    if (format == ApiFormat.ANTHROPIC) {
      final int write = Math.max(0, largest(WRITE, text));
      final int longWrite = Math.min(write, Math.max(0, largest(LONG_WRITE, text)));
      return Optional.of(
          new Usage(input, Math.max(0, largest(READ, text)), write - longWrite, longWrite, output));
    }
    // Here, the input includes what was cached.
    final int read = Math.min(input, Math.max(0, largest(CACHED, text)));
    final int write = Math.min(input - read, Math.max(0, largest(CACHE_WRITE, text)));
    return Optional.of(new Usage(input - read - write, read, write, 0, output));
  }

  /** Later reports of the same answer count what came before as well. */
  private static int largest(final Pattern pattern, final String text) {
    return pattern
        .matcher(text)
        .results()
        .mapToInt(match -> Integer.parseInt(match.group(1)))
        .max()
        .orElse(-1);
  }
}
