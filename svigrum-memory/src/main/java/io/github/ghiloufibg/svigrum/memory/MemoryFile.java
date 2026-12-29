package io.github.ghiloufibg.svigrum.memory;

import io.github.ghiloufibg.svigrum.core.PrivateFiles;
import io.github.ghiloufibg.svigrum.core.SvigrumConfigException;
import io.github.ghiloufibg.svigrum.core.SvigrumWireFormatException;
import io.github.ghiloufibg.svigrum.core.UserFiles;
import io.github.ghiloufibg.svigrum.core.json.JsonReader;
import io.github.ghiloufibg.svigrum.core.json.JsonWriter;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.UnaryOperator;

/**
 * What is known about one project. Each line of the file holds one memory, the newest last. Several
 * proxies may use the file at the same time.
 */
public final class MemoryFile {
  private static final int ID_LENGTH = 8;

  /** The lock of a file only keeps other processes away. */
  private static final Object MONITOR = new Object();

  private final Path path;

  MemoryFile(final Path path) {
    this.path = path;
  }

  /** Oldest first. */
  public List<Memory> all() {
    return (Files.exists(path) ? locked(this::lines) : List.<String>of())
        .stream().map(MemoryFile::read).flatMap(Optional::stream).toList();
  }

  private List<String> lines() throws IOException {
    return Files.exists(path) ? Files.readAllLines(path) : List.of();
  }

  private static Optional<Memory> read(final String line) {
    try {
      return Memory.of(JsonReader.read(line));
    } catch (final SvigrumWireFormatException | DateTimeParseException e) {
      return Optional.empty();
    }
  }

  Memory add(final String text, final List<String> topics) {
    final Memory added =
        new Memory(
            UUID.randomUUID().toString().substring(0, ID_LENGTH), text, topics, Instant.now());
    change(
        lines -> {
          final List<String> all = new ArrayList<>(lines);
          all.add(write(added));
          return all;
        });
    return added;
  }

  /** Returns whether there was such a memory. */
  boolean replace(final String id, final String text) {
    final boolean[] isFound = {false};
    change(
        lines -> {
          final List<String> all = new ArrayList<>();
          Memory changed = null;
          for (final String line : lines) {
            final Optional<Memory> memory = read(line).filter(found -> found.id().equals(id));
            if (memory.isPresent()) {
              changed = new Memory(id, text, memory.get().topics(), Instant.now());
            } else {
              all.add(line);
            }
          }
          if (changed != null) {
            isFound[0] = true;
            all.add(write(changed));
          }
          return all;
        });
    return isFound[0];
  }

  /** Returns whether there was such a memory. */
  public boolean delete(final String id) {
    final boolean[] isFound = {false};
    change(
        lines -> {
          final List<String> kept =
              lines.stream()
                  .filter(line -> read(line).filter(memory -> memory.id().equals(id)).isEmpty())
                  .toList();
          isFound[0] = kept.size() < lines.size();
          return kept;
        });
    return isFound[0];
  }

  /** Forgets everything about the project. */
  public void clear() {
    change(lines -> List.of());
  }

  private static String write(final Memory memory) {
    return JsonWriter.COMPACT.write(memory.toJson());
  }

  /** Lines that cannot be read are kept. */
  private void change(final UnaryOperator<List<String>> edit) {
    locked(
        () -> {
          PrivateFiles.create(path);
          final List<String> before = lines();
          final List<String> after = edit.apply(before);
          if (!after.equals(before)) {
            final String text = after.isEmpty() ? "" : String.join("\n", after) + "\n";
            UserFiles.replace(path, text.getBytes(StandardCharsets.UTF_8));
          }
          return after;
        });
  }

  private interface Work {
    List<String> run() throws IOException;
  }

  private List<String> locked(final Work work) {
    final Path lock = path.resolveSibling(path.getFileName() + ".lock");
    synchronized (MONITOR) {
      try {
        PrivateFiles.create(lock);
        try (FileChannel channel = FileChannel.open(lock, StandardOpenOption.WRITE)) {
          // Closing the channel releases it.
          channel.lock();
          return work.run();
        }
      } catch (final IOException e) {
        throw new SvigrumConfigException("Cannot use the memories in " + path + ": " + e, e);
      }
    }
  }
}
