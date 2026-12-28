package io.github.ghiloufibg.svigrum.ccr;

import io.github.ghiloufibg.svigrum.core.SvigrumConfigException;
import io.github.ghiloufibg.svigrum.core.SvigrumWireFormatException;
import io.github.ghiloufibg.svigrum.core.json.Json;
import io.github.ghiloufibg.svigrum.core.json.JsonReader;
import io.github.ghiloufibg.svigrum.core.json.JsonWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Lets originals survive a restart of the proxy. Each line of the file holds one. */
public final class StoreFile {
  private static final System.Logger LOG = System.getLogger(StoreFile.class.getName());

  record Saved(String text, Instant created) {}

  private final Path path;

  public StoreFile(final Path path) {
    this.path = path;
  }

  /** Reads what is not older than {@code oldest}, and removes the rest from the file. */
  Map<String, Saved> load(final Instant oldest) {
    final Map<String, Saved> saved = new LinkedHashMap<>();
    final List<String> kept = new ArrayList<>();
    try {
      if (Files.exists(path)) {
        for (final String line : Files.readAllLines(path)) {
          read(line, oldest, saved, kept);
        }
      } else {
        createForOwner();
      }
      final byte[] content =
          kept.isEmpty()
              ? new byte[0]
              : (String.join("\n", kept) + "\n").getBytes(StandardCharsets.UTF_8);
      Files.write(path, content);
    } catch (final IOException e) {
      throw new SvigrumConfigException("Cannot use the store file " + path + ": " + e, e);
    }
    return saved;
  }

  private static void read(
      final String line,
      final Instant oldest,
      final Map<String, Saved> saved,
      final List<String> kept) {
    try {
      if (JsonReader.read(line) instanceof final Json.Obj entry
          && entry.text("key") != null
          && entry.text("text") != null
          && entry.get("created") instanceof Json.Num(final String seconds)) {
        final Instant created = Instant.ofEpochSecond(Long.parseLong(seconds));
        if (!created.isBefore(oldest)) {
          saved.put(entry.text("key"), new Saved(entry.text("text"), created));
          kept.add(line);
        }
      }
    } catch (final SvigrumWireFormatException | NumberFormatException e) {
      LOG.log(System.Logger.Level.WARNING, "Skipped a damaged line of the store file");
    }
  }

  private void createForOwner() throws IOException {
    if (path.toAbsolutePath().getParent() != null) {
      Files.createDirectories(path.toAbsolutePath().getParent());
    }
    if (path.getFileSystem().supportedFileAttributeViews().contains("posix")) {
      Files.createFile(
          path, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
    } else {
      Files.createFile(path);
    }
  }

  void append(final String key, final String text, final Instant created) {
    final Json line =
        Json.object(
            "key",
            Json.of(key),
            "created",
            Json.of(created.getEpochSecond()),
            "text",
            Json.of(text));
    try {
      Files.write(
          path,
          (JsonWriter.COMPACT.write(line) + "\n").getBytes(StandardCharsets.UTF_8),
          StandardOpenOption.APPEND);
    } catch (final IOException e) {
      LOG.log(System.Logger.Level.WARNING, "Cannot write to the store file: " + e);
    }
  }
}
