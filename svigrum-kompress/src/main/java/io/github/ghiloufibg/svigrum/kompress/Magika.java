// Ported from Headroom 0.46.0: crates/headroom-core/src/transforms/magika_detector.rs
// Copyright 2025 Headroom Contributors. Licensed under the Apache License, Version 2.0.
// The input features and thresholds follow the crate "magika" 1.1.0.
// Copyright 2024 Google LLC. Licensed under the Apache License, Version 2.0.
package io.github.ghiloufibg.svigrum.kompress;

import io.github.ghiloufibg.svigrum.transforms.ContentType;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/** Recognizes the kind of a text by its first and last kilobyte. */
final class Magika implements AutoCloseable {
  private static final int BLOCK = 4096;
  private static final int PART = 1024;
  private static final int PADDING = 256;
  private static final int MIN_BYTES = 8;
  private static final int SQL = 165;
  private static final float MIN_SCORE = 0.5f;
  private static final float MIN_SQL_SCORE = 0.9f;
  private static final int INI = 76;
  private static final Map<Integer, ContentType> KINDS =
      Map.of(
          87, ContentType.JSON_ARRAY,
          88, ContentType.JSON_ARRAY,
          37, ContentType.GIT_DIFF,
          71, ContentType.HTML,
          206, ContentType.HTML);

  /** The positions of the programming and configuration languages among the model's labels. */
  private static final Set<Integer> CODE =
      Set.of(
          7, 12, 17, 21, 22, 26, 29, 31, 33, 41, 61, 63, 67, 68, INI, 81, 83, 84, 90, 95, 99, 130,
          131, 136, 143, 155, 156, 157, 161, SQL, 174, 181, 187, 193, 209);

  private static final int REMEMBERED = 256;

  private final OnnxSession session;

  /** A text is asked about several times per request, and each answer takes milliseconds. */
  private final Map<String, ContentType> remembered =
      Collections.synchronizedMap(
          new LinkedHashMap<>(REMEMBERED, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(final Map.Entry<String, ContentType> eldest) {
              return size() > REMEMBERED;
            }
          });

  Magika(final OnnxSession session) {
    this.session = session;
  }

  ContentType kind(final String text) {
    final int[] features = features(text);
    if (features[MIN_BYTES - 1] == PADDING) {
      return ContentType.PLAIN_TEXT;
    }
    final String key = new String(features, 0, features.length);
    final ContentType known = remembered.get(key);
    if (known != null) {
      return known;
    }
    final ContentType kind = classify(features);
    remembered.put(key, kind);
    return kind;
  }

  private ContentType classify(final int... features) {
    final float[] scores =
        session.run(Map.of("bytes", new OnnxSession.Ints(features, 1, 2 * PART)), "target_label");
    int best = 0;
    for (int i = 0; i < scores.length; i++) {
      if (scores[i] >= scores[best]) {
        best = i;
      }
    }
    if (scores[best] < (best == SQL ? MIN_SQL_SCORE : MIN_SCORE)) {
      return ContentType.PLAIN_TEXT;
    }
    return KINDS.getOrDefault(
        best, CODE.contains(best) ? ContentType.SOURCE_CODE : ContentType.PLAIN_TEXT);
  }

  private static int[] features(final String text) {
    // No more characters than this can matter, as each takes at least one byte.
    final byte[] head = bytes(text.substring(0, Math.min(text.length(), BLOCK + 1)));
    final byte[] tail = bytes(text.substring(Math.max(0, text.length() - BLOCK - 1)));
    final int headEnd = Math.min(head.length, BLOCK);
    final int tailStart = Math.max(0, tail.length - BLOCK);
    int first = 0;
    while (first < headEnd && isSpace(head[first])) {
      first++;
    }
    int last = tail.length;
    while (last > tailStart && isSpace(tail[last - 1])) {
      last--;
    }
    final int[] features = new int[2 * PART];
    Arrays.fill(features, PADDING);
    for (int i = 0; i < Math.min(PART, headEnd - first); i++) {
      features[i] = Byte.toUnsignedInt(head[first + i]);
    }
    for (int i = 1; i <= Math.min(PART, last - tailStart); i++) {
      features[2 * PART - i] = Byte.toUnsignedInt(tail[last - i]);
    }
    return features;
  }

  private static byte[] bytes(final String text) {
    return text.getBytes(StandardCharsets.UTF_8);
  }

  private static boolean isSpace(final byte b) {
    return b == ' ' || b >= '\t' && b <= '\r';
  }

  @Override
  public void close() {
    session.close();
  }
}
