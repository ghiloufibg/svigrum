package io.github.ghiloufibg.svigrum.proxy;

import io.github.ghiloufibg.svigrum.core.ApiFormat;
import io.github.ghiloufibg.svigrum.core.json.Json;
import io.github.ghiloufibg.svigrum.metrics.Conversation;
import io.github.ghiloufibg.svigrum.metrics.Steering;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/** Asks for shorter answers in all conversations but those that serve as a comparison. */
final class Steerer {
  private static final int MAX_CONVERSATIONS = 10_000;
  private static final int NOT_STEERED = 0;

  /**
   * @param group the requests that the answer can be compared with
   */
  record Steered(Json.Obj request, boolean isHeldOut, String group) {}

  private final SteeringSettings settings;

  /** The levels that conversations began with: changing one would defeat the provider's cache. */
  private final Map<String, Integer> levels =
      new LinkedHashMap<>(16, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(final Map.Entry<String, Integer> eldest) {
          return size() > MAX_CONVERSATIONS;
        }
      };

  Steerer(final SteeringSettings settings) {
    this.settings = settings;
  }

  /**
   * @param conversation the conversation's key
   * @param tokens the size of the request
   * @return nothing if the request is not part of the comparison, and must not change
   */
  Optional<Steered> steer(
      final ApiFormat format, final Json.Obj request, final String conversation, final int tokens) {
    final boolean isHeldOut = Conversation.isHeldOut(conversation, settings.holdout());
    final int level;
    synchronized (levels) {
      final int current = settings.isOn() && !isHeldOut ? settings.level() : NOT_STEERED;
      level = levels.computeIfAbsent(conversation, key -> current);
    }
    if (!settings.isOn() && level == NOT_STEERED) {
      return Optional.empty();
    }
    final Json.Obj steered = Steering.apply(format, request, level);
    final boolean isComparable = isHeldOut ? level == NOT_STEERED : !steered.equals(request);
    return isComparable
        ? Optional.of(new Steered(steered, isHeldOut, Conversation.group(format, request, tokens)))
        : Optional.empty();
  }
}
