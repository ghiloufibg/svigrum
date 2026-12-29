// Ported from Headroom 0.46.0: headroom/memory/adapters/embedders.py
// Copyright 2025 Headroom Contributors. Licensed under the Apache License, Version 2.0.
package io.github.ghiloufibg.svigrum.kompress;

import java.util.Arrays;
import java.util.Map;

/** Describes the meaning of a text with the model all-MiniLM-L6-v2. */
final class SentenceModel implements AutoCloseable {
  private static final int MAX_TOKENS = 256;

  private final BertTokenizer tokenizer;
  private final OnnxSession session;

  SentenceModel(final BertTokenizer tokenizer, final OnnxSession session) {
    this.tokenizer = tokenizer;
    this.session = session;
  }

  float[] embed(final String text) {
    final long[] tokens = tokenizer.encode(text, MAX_TOKENS);
    final long[] mask = new long[tokens.length];
    Arrays.fill(mask, 1);
    final float[] states =
        session.run(
            Map.of(
                "input_ids", new OnnxSession.Longs(tokens, 1, tokens.length),
                "attention_mask", new OnnxSession.Longs(mask, 1, tokens.length),
                "token_type_ids", new OnnxSession.Longs(new long[tokens.length], 1, tokens.length)),
            "last_hidden_state");
    return normalized(sum(states, states.length / tokens.length));
  }

  private static float[] sum(final float[] states, final int size) {
    final float[] sum = new float[size];
    for (int i = 0; i < states.length; i++) {
      sum[i % size] += states[i];
    }
    return sum;
  }

  private static float[] normalized(final float... vector) {
    double square = 0;
    for (final float value : vector) {
      square += value * value;
    }
    final double length = Math.sqrt(square);
    final float[] result = new float[vector.length];
    for (int i = 0; i < vector.length; i++) {
      result[i] = (float) (vector[i] / length);
    }
    return result;
  }

  @Override
  public void close() {
    session.close();
  }
}
