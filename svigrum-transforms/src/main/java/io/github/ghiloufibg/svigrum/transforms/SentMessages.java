package io.github.ghiloufibg.svigrum.transforms;

import io.github.ghiloufibg.svigrum.core.json.Json;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.LongSupplier;

/**
 * Remembers how messages were sent, so that they are sent the same way again and the provider's
 * cache keeps working.
 *
 * <p>Each message is known by a hash of itself and all messages before it. Branches, compaction and
 * sub-agents therefore need no special handling: whatever part of the history is the same is found.
 */
final class SentMessages {
  private static final int MAX_MESSAGES = 50_000;
  private static final long MAX_LENGTH = 64_000_000;
  private static final Set<String> CACHE_MARKS = Set.of("cache_control", "copilot_cache_control");

  /**
   * How a message was sent.
   *
   * @param tokens how many tokens the original has
   * @param saved how many of them were not sent
   * @param keys what the markers in the message stand for
   */
  record Sent(List<Edit> edits, int tokens, int saved, Set<String> keys) {
    static final Sent UNCHANGED = new Sent(List.of(), 0, 0, Set.of());

    private long length() {
      long length = 100;
      for (final Edit edit : edits) {
        length += edit.value() instanceof Json.Str(final String text) ? text.length() : 1000;
      }
      return length;
    }
  }

  private static final class Entry {
    private final Sent sent;
    private long lastUsed;

    Entry(final Sent sent, final long lastUsed) {
      this.sent = sent;
      this.lastUsed = lastUsed;
    }
  }

  private final LongSupplier clock;
  private final Map<String, Entry> known = new LinkedHashMap<>(16, 0.75f, true);
  private long length;

  /**
   * @param clock the time in nanoseconds
   */
  SentMessages(final LongSupplier clock) {
    this.clock = clock;
  }

  /** The hash of each message together with those before it. */
  static List<String> hashes(final String start, final List<Json> messages) {
    final List<String> hashes = new ArrayList<>(messages.size());
    final MessageDigest digest = sha256();
    String previous = start;
    for (final Json message : messages) {
      feed(digest, previous);
      feed(digest, message, true);
      previous = HexFormat.of().formatHex(digest.digest(), 0, 16);
      hashes.add(previous);
    }
    return hashes;
  }

  private static MessageDigest sha256() {
    try {
      return MessageDigest.getInstance("SHA-256");
    } catch (final NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  private static void feed(final MessageDigest digest, final String text) {
    final byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
    digest.update(
        new byte[] {
          (byte) (bytes.length >> 24),
          (byte) (bytes.length >> 16),
          (byte) (bytes.length >> 8),
          (byte) bytes.length
        });
    digest.update(bytes);
  }

  private static void feed(
      final MessageDigest digest, final Json value, final boolean isWholeMessage) {
    switch (value) {
      case Json.Obj(final Map<String, Json> members) -> {
        digest.update((byte) '{');
        members.forEach(
            (name, member) -> {
              if (!CACHE_MARKS.contains(name)) {
                feed(digest, name);
                final Json.Obj block =
                    isWholeMessage && name.equals("content") ? Edit.onlyTextBlock(member) : null;
                feed(digest, block == null ? member : block.get("text"), false);
              }
            });
        digest.update((byte) '}');
      }
      case Json.Arr(final List<Json> items) -> {
        digest.update((byte) '[');
        items.forEach(item -> feed(digest, item, false));
        digest.update((byte) ']');
      }
      case Json.Str(final String text) -> {
        digest.update((byte) '"');
        feed(digest, text);
      }
      case Json.Num(final String source) -> {
        digest.update((byte) '0');
        feed(digest, source);
      }
      case Json.Bool(final boolean isTrue) -> digest.update((byte) (isTrue ? 't' : 'f'));
      case final Json.Null nothing -> digest.update((byte) 'n');
    }
  }

  /**
   * How the first messages were sent, up to the first one that is new.
   *
   * @param maxAge how long ago they may have been sent last
   */
  synchronized List<Sent> find(final List<String> hashes, final Duration maxAge) {
    final long now = clock.getAsLong();
    final List<Sent> found = new ArrayList<>();
    for (final String hash : hashes) {
      final Entry entry = known.get(hash);
      if (entry == null || now - entry.lastUsed > maxAge.toNanos()) {
        break;
      }
      entry.lastUsed = now;
      found.add(entry.sent);
    }
    return found;
  }

  synchronized void remember(final String hash, final Sent sent) {
    final Entry previous = known.put(hash, new Entry(sent, clock.getAsLong()));
    length += sent.length() - (previous == null ? 0 : previous.sent.length());
    final Iterator<Entry> oldest = known.values().iterator();
    while (known.size() > MAX_MESSAGES || (length > MAX_LENGTH && known.size() > 1)) {
      length -= oldest.next().sent.length();
      oldest.remove();
    }
  }
}
