package io.github.ghiloufibg.svigrum.metrics;

import io.github.ghiloufibg.svigrum.core.PrivateFiles;
import io.github.ghiloufibg.svigrum.core.SvigrumConfigException;
import io.github.ghiloufibg.svigrum.core.SvigrumWireFormatException;
import io.github.ghiloufibg.svigrum.core.json.Json;
import io.github.ghiloufibg.svigrum.core.json.JsonReader;
import io.github.ghiloufibg.svigrum.core.json.JsonWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

/**
 * Keeps the figures of all requests on this machine, in a file for each month. Several proxies may
 * write at once, since each only appends whole lines.
 */
public final class RequestLog {
  private static final System.Logger LOG = System.getLogger(RequestLog.class.getName());
  private static final int MONTHS = 12;
  private static final String SUFFIX = ".jsonl";

  private final Path folder;
  private boolean hasFailed;

  /**
   * @param home Svigrúm's own directory
   */
  public RequestLog(final Path home) {
    folder = home.resolve("requests");
  }

  private Path file(final YearMonth month) {
    return folder.resolve(month + SUFFIX);
  }

  private static YearMonth month(final Instant time) {
    return YearMonth.from(time.atOffset(ZoneOffset.UTC));
  }

  /** Never fails: a request matters more than its figures. */
  public synchronized void append(final RequestRecord entry) {
    try {
      final Path file = file(month(entry.time()));
      if (!Files.exists(file)) {
        PrivateFiles.create(file);
        removeOld(month(entry.time()).minusMonths(MONTHS));
      }
      Files.writeString(
          file,
          JsonWriter.COMPACT.write(entry.toJson()) + "\n",
          StandardCharsets.UTF_8,
          StandardOpenOption.APPEND);
    } catch (final IOException e) {
      if (!hasFailed) {
        LOG.log(System.Logger.Level.WARNING, "Savings are not recorded: " + e);
      }
      hasFailed = true;
    }
  }

  private void removeOld(final YearMonth oldest) throws IOException {
    for (final Path file : files()) {
      if (file.getFileName().toString().compareTo(oldest + SUFFIX) < 0) {
        Files.deleteIfExists(file);
      }
    }
  }

  private List<Path> files() throws IOException {
    final List<Path> files = new ArrayList<>();
    if (Files.isDirectory(folder)) {
      try (DirectoryStream<Path> found =
          Files.newDirectoryStream(folder, "[0-9][0-9][0-9][0-9]-[0-9][0-9]" + SUFFIX)) {
        found.forEach(files::add);
      }
    }
    return files.stream().sorted().toList();
  }

  /** The requests since a point in time, oldest first. */
  public List<RequestRecord> since(final Instant start) {
    final List<RequestRecord> entries = new ArrayList<>();
    try {
      for (final Path file : files()) {
        if (file.getFileName().toString().compareTo(month(start) + SUFFIX) >= 0) {
          try (Stream<String> lines = Files.lines(file)) {
            lines.forEach(line -> read(line, start, entries));
          }
        }
      }
    } catch (final IOException e) {
      throw new SvigrumConfigException("Cannot read the recorded figures in " + folder, e);
    }
    return entries;
  }

  private static void read(
      final String line, final Instant start, final List<RequestRecord> entries) {
    try {
      if (JsonReader.read(line) instanceof final Json.Obj json) {
        final RequestRecord entry = RequestRecord.of(json);
        if (!entry.time().isBefore(start)) {
          entries.add(entry);
        }
      }
    } catch (final SvigrumWireFormatException e) {
      LOG.log(System.Logger.Level.DEBUG, "Skipped a damaged line");
    }
  }

  /** Forgets everything. */
  public void clear() {
    try {
      for (final Path file : files()) {
        Files.deleteIfExists(file);
      }
    } catch (final IOException e) {
      throw new SvigrumConfigException("Cannot delete the recorded figures in " + folder, e);
    }
  }
}
