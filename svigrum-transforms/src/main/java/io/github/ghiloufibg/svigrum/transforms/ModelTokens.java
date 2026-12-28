// Ported from Headroom 0.46.0: headroom/providers/openai.py, headroom/tokenizers/registry.py
// Copyright 2025 Headroom Contributors. Licensed under the Apache License, Version 2.0.
package io.github.ghiloufibg.svigrum.transforms;

import com.knuddels.jtokkit.Encodings;
import com.knuddels.jtokkit.api.Encoding;
import com.knuddels.jtokkit.api.EncodingType;

/** Counts tokens as OpenAI models do. For other models this is an approximation. */
public final class ModelTokens {
  private static final class Cl100k {
    static final Encoding ENCODING =
        Encodings.newLazyEncodingRegistry().getEncoding(EncodingType.CL100K_BASE);
  }

  private static final class O200k {
    static final Encoding ENCODING =
        Encodings.newLazyEncodingRegistry().getEncoding(EncodingType.O200K_BASE);
  }

  private ModelTokens() {}

  public static TokenCounter of(final String model) {
    final boolean isOld =
        model.startsWith("gpt-3.5")
            || (model.startsWith("gpt-4")
                && !model.startsWith("gpt-4o")
                && !model.startsWith("gpt-4.1"));
    return isOld
        ? text -> Cl100k.ENCODING.countTokensOrdinary(text)
        : text -> O200k.ENCODING.countTokensOrdinary(text);
  }
}
