package io.github.ghiloufibg.svigrum.transforms;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** Counts each longer text of a request only once, though several steps ask for it. */
final class RememberedCounts implements TokenCounter {
  private static final int MIN_LENGTH = 100;

  private final TokenCounter counter;
  private final Map<String, Integer> counts = new ConcurrentHashMap<>();

  RememberedCounts(final TokenCounter counter) {
    this.counter = counter;
  }

  @Override
  public int count(final String text) {
    return text.length() < MIN_LENGTH
        ? counter.count(text)
        : counts.computeIfAbsent(text, counter::count);
  }
}
