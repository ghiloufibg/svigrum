package io.github.ghiloufibg.svigrum.transforms;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/** The key under which the original of a shortened text can be retrieved. */
final class OriginalKey {
  private static final int BYTES = 12;

  private OriginalKey() {}

  static String of(final String original) {
    try {
      return HexFormat.of()
          .formatHex(
              MessageDigest.getInstance("SHA-256")
                  .digest(original.getBytes(StandardCharsets.UTF_8)),
              0,
              BYTES);
    } catch (final NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }
}
