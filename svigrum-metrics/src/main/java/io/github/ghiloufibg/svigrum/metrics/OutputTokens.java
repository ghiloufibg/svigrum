package io.github.ghiloufibg.svigrum.metrics;

import java.nio.charset.StandardCharsets;
import java.util.OptionalInt;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Finds the number of output tokens in an answer that is passed on. All three formats report it
 * near the end, so only the last part of the answer is kept.
 */
public final class OutputTokens {
  private static final int KEPT = 64 * 1024;
  // Quotes inside of a string have a backslash, so text that the model wrote never matches.
  private static final Pattern OUTPUT =
      Pattern.compile("(?<!\\\\)\"(?:output_tokens|completion_tokens)\"\\s*:\\s*(\\d{1,9})");
  private static final Pattern REASONING =
      Pattern.compile("(?<!\\\\)\"reasoning_tokens\"\\s*:\\s*(\\d{1,9})");

  private final byte[] last = new byte[KEPT];
  private long length;

  public void add(final byte[] source, final int offset, final int count) {
    final int skipped = Math.max(0, count - KEPT);
    length += skipped;
    for (int i = offset + skipped; i < offset + count; i++) {
      last[(int) (length++ % KEPT)] = source[i];
    }
  }

  /** The tokens that the agent sees, without the model's reasoning; nothing if not reported. */
  public OptionalInt visible() {
    final int start = length <= KEPT ? 0 : (int) (length % KEPT);
    final String text =
        length <= KEPT
            ? new String(last, 0, (int) length, StandardCharsets.UTF_8)
            : new String(last, start, KEPT - start, StandardCharsets.ISO_8859_1)
                + new String(last, 0, start, StandardCharsets.ISO_8859_1);
    final int output = lastNumber(OUTPUT, text);
    return output < 0
        ? OptionalInt.empty()
        : OptionalInt.of(Math.max(0, output - Math.max(0, lastNumber(REASONING, text))));
  }

  private static int lastNumber(final Pattern pattern, final String text) {
    int number = -1;
    final Matcher matcher = pattern.matcher(text);
    while (matcher.find()) {
      number = Integer.parseInt(matcher.group(1));
    }
    return number;
  }
}
