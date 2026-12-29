package io.github.ghiloufibg.svigrum.metrics;

import io.github.ghiloufibg.svigrum.core.json.Json;

/**
 * What a provider charges for, in tokens.
 *
 * @param uncached input that was neither read from nor written to the provider's cache
 * @param write input that was cached for five minutes
 * @param longWrite input that was cached for an hour
 */
public record Usage(long uncached, long read, long write, long longWrite, long output) {
  long input() {
    return uncached + read + write + longWrite;
  }

  Json.Obj toJson() {
    return Json.object(
        "uncached", Json.of(uncached),
        "read", Json.of(read),
        "write", Json.of(write),
        "long_write", Json.of(longWrite),
        "output", Json.of(output));
  }
}
