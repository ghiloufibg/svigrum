// Ported from Headroom 0.46.0: headroom/proxy/savings.py
// Copyright 2025 Headroom Contributors. Licensed under the Apache License, Version 2.0.
package io.github.ghiloufibg.svigrum.metrics;

import java.util.Optional;

/**
 * What a request cost at list prices, and how much more it would have cost without compression.
 *
 * <p>What was left out of earlier messages would mostly have been read from the provider's cache,
 * which is cheap. The share that was read of what was sent tells how much.
 *
 * @param paid dollars for the input and output
 * @param saved dollars, negative if the request became more expensive
 * @param isEstimated whether the provider did not say what it charges for
 */
public record Cost(double paid, double saved, boolean isEstimated) {
  /** OpenAI caches in blocks of this many tokens. */
  private static final int BLOCK = 128;

  /** Returns nothing if the price of the model is unknown. */
  public static Optional<Cost> of(final RequestRecord request) {
    return Prices.of(request.model()).map(model -> of(request, model));
  }

  private static Cost of(final RequestRecord request, final Prices.Model model) {
    final long sent = Math.max(0, request.tokens() - request.saved());
    final Optional<Usage> reported = request.usage().filter(usage -> usage.input() > 0);
    if (reported.isEmpty()) {
      final double paid = sent * model.rates(sent).input();
      return new Cost(paid, request.tokens() * model.rates(request.tokens()).input() - paid, true);
    }
    final Usage usage = reported.get();
    final double billed = usage.input();
    final double paid = price(usage, model.rates(billed));
    final double withoutCompression = price(uncompressed(request, usage, model, sent), model);
    return new Cost(
        paid + usage.output() * model.rates(billed).output(), withoutCompression - paid, false);
  }

  private record Input(double uncached, double read, double write, double longWrite) {
    double total() {
      return uncached + read + write + longWrite;
    }
  }

  private static double price(final Usage usage, final Prices.Rates rates) {
    return usage.uncached() * rates.input()
        + usage.read() * rates.read()
        + usage.write() * rates.write()
        + usage.longWrite() * rates.longWrite();
  }

  private static double price(final Input input, final Prices.Model model) {
    final Prices.Rates rates = model.rates(input.total());
    return input.uncached() * rates.input()
        + input.read() * rates.read()
        + input.write() * rates.write()
        + input.longWrite() * rates.longWrite();
  }

  /** What the provider would have charged for if nothing had been left out. */
  private static Input uncompressed(
      final RequestRecord request, final Usage usage, final Prices.Model model, final long sent) {
    final double billed = usage.input();
    final long writes = usage.write() + usage.longWrite();
    // The provider counts tokens in its own way.
    final double scale = sent > 0 ? billed / sent : 1;
    final long savedBefore = (long) request.saved() - request.newSaved();
    final double sentBefore =
        Math.max(0, (long) request.tokens() - request.newTokens() - savedBefore);
    final double hit = usage.read() / billed;
    final double warm = sentBefore > 0 ? Math.min(1, hit * sent / sentBefore) : 0;
    final long misses = usage.uncached() + writes;
    final double written = misses > 0 ? (double) writes / misses : 0;

    final double proven = usage.read() > 0 ? usage.read() : writes > 0 ? billed : model.minCached();
    final int smallest = proven >= model.minCached() ? model.minCached() : 0;
    final boolean isCacheable = scale * (sentBefore + savedBefore) >= smallest;
    final double total = Math.max(0, billed + scale * request.saved());
    final double gained = isCacheable ? scale * Math.max(0, savedBefore) * warm : 0;
    final double lost = scale * Math.min(0, savedBefore) * warm;
    double read = Math.min(Math.max(0, usage.read() + gained + lost), total);
    if (read < smallest) {
      read = 0;
    }
    if (!request.model().contains("claude") && read != usage.read()) {
      final double blocks = Math.floor(read / BLOCK) * BLOCK;
      read = read > usage.read() ? Math.max(blocks, usage.read()) : blocks;
    }
    final double missed = total - read;
    final double write = total >= Math.min(model.minCached(), proven) ? missed * written : 0;
    final double shortShare = writes > 0 ? (double) usage.write() / writes : 1;
    return new Input(missed - write, read, write * shortShare, write * (1 - shortShare));
  }
}
