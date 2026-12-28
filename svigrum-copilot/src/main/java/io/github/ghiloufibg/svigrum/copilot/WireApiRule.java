// Ported from Headroom 0.46.0: headroom/providers/copilot/wrap.py
// Copyright 2025 Headroom Contributors. Licensed under the Apache License, Version 2.0.
package io.github.ghiloufibg.svigrum.copilot;

import io.github.ghiloufibg.svigrum.core.json.Json;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Chooses between the two OpenAI-compatible wire APIs of the hosted models. */
final class WireApiRule {
  static final String COMPLETIONS = "completions";
  static final String RESPONSES = "responses";
  private static final Pattern GPT = Pattern.compile("^gpt-(\\d{1,9})");
  private static final Pattern REASONING = Pattern.compile("^o[134]");
  private static final int FIRST_RESPONSES_GENERATION = 5;

  private WireApiRule() {}

  static String forModel(final String model, final List<Json.Obj> listed) {
    final String name = model.strip().toLowerCase(Locale.ROOT).replaceFirst("^.*[/:]", "");
    for (final Json.Obj entry : listed) {
      if (name.equals(String.valueOf(entry.text("id")).toLowerCase(Locale.ROOT))) {
        final List<Json> endpoints = entry.list("supported_endpoints");
        final boolean completions = endpoints.contains(Json.of("/chat/completions"));
        final boolean responses = endpoints.contains(Json.of("/responses"));
        if (completions != responses) {
          return responses ? RESPONSES : COMPLETIONS;
        }
        break;
      }
    }
    return prefersResponses(name) ? RESPONSES : COMPLETIONS;
  }

  private static boolean prefersResponses(final String name) {
    final Matcher gpt = GPT.matcher(name);
    return REASONING.matcher(name).find()
        || (gpt.find() && Integer.parseInt(gpt.group(1)) >= FIRST_RESPONSES_GENERATION);
  }
}
