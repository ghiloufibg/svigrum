// Ported from Headroom 0.46.0: headroom/proxy/output_savings.py
// Copyright 2025 Headroom Contributors. Licensed under the Apache License, Version 2.0.
package io.github.ghiloufibg.svigrum.metrics;

import java.util.HashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;

/** Compares the answers to steered requests with those of conversations that were left alone. */
public final class OutputSavings {
  private static final int MANY_CONVERSATIONS = 30;
  private static final int FEW_CONVERSATIONS = 5;
  private static final int MAX_CONVERSATIONS = 32;
  private static final double MIN_COVERAGE = 0.5;
  private static final double MAX_HALF_WIDTH = 10;
  private static final double SIGMAS = 1.96;

  /**
   * @param saved the output tokens that steering saved, negative if there were more
   * @param expected the output tokens without steering
   * @param low the lower end of the 95% confidence interval, in percent
   * @param high its upper end
   * @param requests how many steered requests this is based on
   */
  public record Estimate(
      double saved, double expected, double percent, double low, double high, int requests) {}

  private static final class Sample {
    private int size;
    private double sum;
    private double squares;
    private final Set<String> conversations = new HashSet<>();

    void add(final double value, final String conversation) {
      size++;
      sum += value;
      squares += value * value;
      if (conversations.size() < MAX_CONVERSATIONS) {
        conversations.add(conversation);
      }
    }

    double mean() {
      return sum / size;
    }

    double variance() {
      return size < 2 ? 0 : Math.max(0, (squares - sum * sum / size) / (size - 1));
    }
  }

  private final Map<String, Sample> steered = new TreeMap<>();
  private final Map<String, Sample> untouched = new TreeMap<>();

  public void add(
      final boolean isHeldOut, final String group, final int tokens, final String conversation) {
    (isHeldOut ? untouched : steered)
        .computeIfAbsent(group, key -> new Sample())
        .add(tokens, conversation);
  }

  public int steeredRequests() {
    return steered.values().stream().mapToInt(sample -> sample.size).sum();
  }

  public int untouchedRequests() {
    return untouched.values().stream().mapToInt(sample -> sample.size).sum();
  }

  /** The difference, or nothing as long as there are too few conversations to compare. */
  public Optional<Estimate> estimate() {
    return estimate(MANY_CONVERSATIONS)
        .filter(estimate -> (estimate.high() - estimate.low()) / 2 <= MAX_HALF_WIDTH)
        .or(() -> estimate(FEW_CONVERSATIONS));
  }

  private Optional<Estimate> estimate(final int minConversations) {
    double saved = 0;
    double expected = 0;
    double variance = 0;
    int requests = 0;
    for (final Map.Entry<String, Sample> group : steered.entrySet()) {
      final Sample ours = group.getValue();
      final Sample theirs = untouched.get(group.getKey());
      if (theirs == null
          || theirs.conversations.size() < minConversations
          || ours.conversations.size() < minConversations) {
        continue;
      }
      final double size = ours.size;
      requests += ours.size;
      saved += size * (theirs.mean() - ours.mean());
      expected += size * theirs.mean();
      variance += size * size * (theirs.variance() / theirs.size + ours.variance() / ours.size);
    }
    if (requests == 0 || requests < MIN_COVERAGE * steeredRequests()) {
      return Optional.empty();
    }
    final double margin = SIGMAS * Math.sqrt(variance);
    return Optional.of(
        new Estimate(
            saved,
            expected,
            percent(saved, expected),
            percent(saved - margin, expected),
            percent(saved + margin, expected),
            requests));
  }

  private static double percent(final double part, final double whole) {
    return whole > 0 ? part / whole * 100 : 0;
  }
}
