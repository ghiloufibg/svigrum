package io.github.ghiloufibg.svigrum.ccr;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.InstantSource;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class OriginalStoreTest {
  private final AtomicReference<Instant> now =
      new AtomicReference<>(Instant.parse("2026-01-01T00:00:00Z"));
  private final InstantSource source = now::get;
  private final Clock clock = source.withZone(ZoneOffset.UTC);

  private OriginalStore store(final int entries, final Optional<StoreFile> file) {
    return new OriginalStore(Duration.ofMinutes(30), entries, clock, file);
  }

  private void pass(final int seconds) {
    now.updateAndGet(time -> time.plusSeconds(seconds));
  }

  @Test
  void entries_expire_unless_they_are_renewed() {
    final OriginalStore store = store(10, Optional.empty());
    store.store(Map.of("aaaaaaaaaaaa", "a", "bbbbbbbbbbbb", "b"));
    pass(1000);
    store.renew(Set.of("aaaaaaaaaaaa", "cccccccccccc"));
    pass(1000);
    assertThat(store.find("AAAAAAAAAAAA")).isEqualTo(new OriginalStore.Lookup.Found("a"));
    assertThat(store.find("bbbbbbbbbbbb"))
        .isEqualTo(
            new OriginalStore.Lookup.Missing(
                "Entry expired (CCR TTL: 1800 seconds; age: 2000 seconds)"));
    assertThat(store.find("bbbbbbbbbbbb"))
        .isEqualTo(new OriginalStore.Lookup.Missing("Entry not found (CCR TTL: 1800 seconds)"));
    assertThat(store.stats()).isEqualTo(new OriginalStore.Stats(1, 1, 3, 2));
  }

  @Test
  void the_entry_that_was_not_used_for_longest_goes_first() {
    final OriginalStore store = store(2, Optional.empty());
    store.store(Map.of("a", "a"));
    store.store(Map.of("b", "b"));
    store.renew(Set.of("a"));
    store.store(Map.of("c", "c"));
    assertThat(store.find("a")).isInstanceOf(OriginalStore.Lookup.Found.class);
    assertThat(store.find("b")).isInstanceOf(OriginalStore.Lookup.Missing.class);
  }

  @Test
  void a_marker_is_never_stored_as_an_original() {
    final OriginalStore store = store(2, Optional.empty());
    store.store(Map.of("a", "<<ccr:0123456789ab>>"));
    assertThat(store.stats().entries()).isZero();
  }

  @Test
  void a_file_keeps_entries_over_a_restart(@TempDir final Path folder) throws IOException {
    final Path path = folder.resolve("sub/originals.jsonl");
    final OriginalStore first = store(10, Optional.of(new StoreFile(path)));
    first.store(Map.of("old", "x"));
    pass(1500);
    first.store(Map.of("new", "line 1\nline 2 é"));
    Files.writeString(path, "damaged\n", StandardOpenOption.APPEND);
    pass(600);
    final OriginalStore second = store(10, Optional.of(new StoreFile(path)));
    assertThat(second.find("new")).isEqualTo(new OriginalStore.Lookup.Found("line 1\nline 2 é"));
    assertThat(second.find("old")).isInstanceOf(OriginalStore.Lookup.Missing.class);
    assertThat(Files.readAllLines(path)).hasSize(1);
    if (path.getFileSystem().supportedFileAttributeViews().contains("posix")) {
      assertThat(Files.getPosixFilePermissions(path)).hasSize(2);
    }
  }
}
