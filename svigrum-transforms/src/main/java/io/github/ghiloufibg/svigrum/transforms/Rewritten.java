package io.github.ghiloufibg.svigrum.transforms;

import io.github.ghiloufibg.svigrum.core.json.Json;
import java.util.List;
import java.util.Map;

/**
 * Messages after compression.
 *
 * @param originals what the new markers stand for; the caller must store them
 * @param steps how often each step was used
 */
public record Rewritten(
    List<Json> messages, Map<String, String> originals, Map<String, Integer> steps) {}
