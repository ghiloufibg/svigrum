// Ported from Headroom 0.46.0: headroom/cache/compression_store.py
// Copyright 2025 Headroom Contributors. Licensed under the Apache License, Version 2.0.
package io.github.ghiloufibg.svigrum.ccr;

import io.github.ghiloufibg.svigrum.transforms.RequestCompressor;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

/** Keeps the originals of shortened texts until nobody needs them any more. */
public final class OriginalStore implements RequestCompressor.Originals {
  public static final Duration DEFAULT_LIFETIME = Duration.ofMinutes(30);
  public static final int DEFAULT_ENTRIES = 1000;
  private static final long MAX_LENGTH = 256_000_000;
  private static final Pattern BARE_MARKER =
      Pattern.compile(
          "<<ccr:[^>]+>>|\\[[^\\[\\]\\n]*Retrieve (?:more|original): hash=[0-9a-fA-F]+\\]");

  /** What a lookup found. */
  public sealed interface Lookup {
    record Found(String text) implements Lookup {}

    record Missing(String reason) implements Lookup {}
  }

  public record Stats(int entries, long length, long lookups, long misses) {}

  private record Entry(String text, Instant created, Instant used) {}

  private final Map<String, Entry> entries = new LinkedHashMap<>();
  private final Duration lifetime;
  private final int maxEntries;
  private final Clock clock;
  private final Optional<StoreFile> file;
  private long length;
  private long lookups;
  private long misses;

  public OriginalStore(
      final Duration lifetime,
      final int maxEntries,
      final Clock clock,
      final Optional<StoreFile> file) {
    this.lifetime = lifetime;
    this.maxEntries = maxEntries;
    this.clock = clock;
    this.file = file;
    file.ifPresent(
        saved ->
            saved
                .load(clock.instant().minus(lifetime))
                .forEach((key, text) -> put(key, text.text(), text.created())));
  }

  @Override
  public synchronized void store(final Map<String, String> originals) {
    final Instant now = clock.instant();
    originals.forEach(
        (key, text) -> {
          // Its marker would lead back to itself.
          if (!BARE_MARKER.matcher(text.strip()).matches()) {
            put(key, text, now);
            file.ifPresent(target -> target.append(key, text, now));
          }
        });
  }

  /** Entries that are shown to the model again last longer, unlike in the reference. */
  @Override
  public synchronized void renew(final Set<String> keys) {
    final Instant now = clock.instant();
    for (final String key : keys) {
      final Entry entry = entries.get(key);
      if (entry != null && !isExpired(entry, now)) {
        entries.remove(key);
        entries.put(key, new Entry(entry.text(), entry.created(), now));
      }
    }
  }

  @Override
  public synchronized Optional<String> original(final String key) {
    return Optional.ofNullable(entries.get(key.toLowerCase(Locale.ROOT)))
        .filter(entry -> !isExpired(entry, clock.instant()))
        .map(Entry::text);
  }

  private void put(final String key, final String text, final Instant created) {
    remove(key);
    entries.put(key, new Entry(text, created, created));
    length += text.length();
    final Iterator<Map.Entry<String, Entry>> oldest = entries.entrySet().iterator();
    while (entries.size() > maxEntries || (length > MAX_LENGTH && entries.size() > 1)) {
      length -= oldest.next().getValue().text().length();
      oldest.remove();
    }
  }

  private void remove(final String key) {
    final Entry previous = entries.remove(key);
    length -= previous == null ? 0 : previous.text().length();
  }

  private boolean isExpired(final Entry entry, final Instant now) {
    return Duration.between(entry.used(), now).compareTo(lifetime) > 0;
  }

  public synchronized Lookup find(final String key) {
    lookups++;
    final String wanted = key.toLowerCase(Locale.ROOT);
    final Entry entry = entries.get(wanted);
    if (entry == null) {
      misses++;
      return new Lookup.Missing("Entry not found (CCR TTL: " + lifetime.toSeconds() + " seconds)");
    }
    final Instant now = clock.instant();
    if (isExpired(entry, now)) {
      misses++;
      remove(wanted);
      return new Lookup.Missing(
          "Entry expired (CCR TTL: "
              + lifetime.toSeconds()
              + " seconds; age: "
              + Duration.between(entry.created(), now).toSeconds()
              + " seconds)");
    }
    return new Lookup.Found(entry.text());
  }

  public synchronized Stats stats() {
    return new Stats(entries.size(), length, lookups, misses);
  }
}
