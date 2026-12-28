package io.github.ghiloufibg.svigrum.transforms;

import io.github.ghiloufibg.svigrum.core.json.Json;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Messages after compression.
 *
 * @param originals what the new markers stand for; the caller must store them
 * @param steps how often each step was used
 */
public record Rewritten(
    List<Json> messages, Map<String, String> originals, Map<String, Integer> steps) {

  /** Adds what an earlier step did to the same messages. */
  Rewritten after(final Rewritten earlier) {
    final Map<String, String> allOriginals = new HashMap<>(earlier.originals);
    allOriginals.putAll(originals);
    final Map<String, Integer> allSteps = new HashMap<>(earlier.steps);
    allSteps.putAll(steps);
    return new Rewritten(messages, Map.copyOf(allOriginals), Map.copyOf(allSteps));
  }
}
