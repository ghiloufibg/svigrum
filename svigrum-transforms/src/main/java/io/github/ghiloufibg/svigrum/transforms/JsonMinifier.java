// Ported from Headroom 0.46.0:
// crates/headroom-core/src/transforms/pipeline/reformats/json_minifier.rs
// Copyright 2025 Headroom Contributors. Licensed under the Apache License, Version 2.0.
package io.github.ghiloufibg.svigrum.transforms;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.StreamReadConstraints;
import java.io.IOException;
import java.util.Optional;

/** Removes the space between the tokens of a JSON document. */
final class JsonMinifier {
  private static final JsonFactory JSON =
      JsonFactory.builder()
          .streamReadConstraints(
              StreamReadConstraints.builder()
                  .maxNestingDepth(Integer.MAX_VALUE)
                  .maxNumberLength(Integer.MAX_VALUE)
                  .maxStringLength(Integer.MAX_VALUE)
                  .maxNameLength(Integer.MAX_VALUE)
                  .build())
          .build();

  private JsonMinifier() {}

  /** Returns nothing if the text is not valid JSON or has no such space. */
  static Optional<String> minify(final String text) {
    if (!isValid(text)) {
      return Optional.empty();
    }
    final StringBuilder out = new StringBuilder(text.length());
    boolean quoted = false;
    for (int i = 0; i < text.length(); i++) {
      final char c = text.charAt(i);
      if (quoted) {
        out.append(c);
        if (c == '\\') {
          i++;
          out.append(text.charAt(i));
        } else if (c == '"') {
          quoted = false;
        }
      } else if (c != ' ' && c != '\n' && c != '\r' && c != '\t') {
        out.append(c);
        quoted = c == '"';
      }
    }
    return out.length() == text.length() ? Optional.empty() : Optional.of(out.toString());
  }

  private static boolean isValid(final String text) {
    try (JsonParser parser = JSON.createParser(text)) {
      if (parser.nextToken() == null) {
        return false;
      }
      parser.skipChildren();
      return parser.nextToken() == null;
    } catch (final IOException e) {
      return false;
    }
  }
}
