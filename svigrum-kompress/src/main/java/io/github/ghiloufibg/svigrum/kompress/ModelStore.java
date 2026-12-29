package io.github.ghiloufibg.svigrum.kompress;

import io.github.ghiloufibg.svigrum.core.SvigrumCompressionException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/** Keeps the runtime and the models in a folder, and downloads what is missing. */
final class ModelStore {
  private static final System.Logger LOG = System.getLogger(ModelStore.class.getName());
  private static final Duration ANSWER_TIMEOUT = Duration.ofMinutes(1);
  private static final int PROGRESS_STEP = 25;
  private static final int BLOCK = 1 << 16;
  private static final int MEGABYTE = 1_000_000;

  private final Path folder;
  private final Predicate<URI> mayDownload;
  private final Supplier<HttpClient> client;

  ModelStore(
      final Path folder, final Predicate<URI> mayDownload, final Supplier<HttpClient> client) {
    this.folder = folder;
    this.mayDownload = mayDownload;
    this.client = client;
  }

  /** Where the file is, or would be put. */
  Path path(final ModelFile file) {
    return folder.resolve(file.name());
  }

  /** Whether the file is there, and its content is right. */
  boolean has(final ModelFile file) {
    final Path path = path(file);
    try {
      return Files.isRegularFile(path) && file.sha256().equals(sha256(path));
    } catch (final IOException e) {
      return false;
    }
  }

  /** The file's path, once its content is known to be right. */
  Path get(final ModelFile file) {
    final Path path = folder.resolve(file.name());
    try {
      if (Files.isRegularFile(path)) {
        if (file.sha256().equals(sha256(path))) {
          return path;
        }
        LOG.log(System.Logger.Level.WARNING, "{0} is damaged and will be replaced", path);
      }
      if (!mayDownload.test(file.source())) {
        throw new DownloadNotAllowed(
            path
                + " is missing, and downloads from "
                + file.source().getHost()
                + " are not allowed: put the file there, name a mirror, or set"
                + " SVIGRUM_ALLOW_PUBLIC_DOWNLOADS=1");
      }
      download(file, path);
      return path;
    } catch (final IOException e) {
      throw new SvigrumCompressionException("Cannot get " + file.name() + ": " + e, e);
    } catch (final InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new SvigrumCompressionException("Interrupted while getting " + file.name(), e);
    }
  }

  private void download(final ModelFile file, final Path path)
      throws IOException, InterruptedException {
    LOG.log(
        System.Logger.Level.INFO,
        "Downloading {0} ({1} MB) from {2}",
        file.name(),
        Math.ceilDiv(file.size(), MEGABYTE),
        file.source().getHost());
    Files.createDirectories(path.getParent());
    final Path partial = Files.createTempFile(path.getParent(), "download-", ".part");
    try {
      final HttpResponse<InputStream> response =
          client
              .get()
              .send(
                  HttpRequest.newBuilder(file.source()).timeout(ANSWER_TIMEOUT).build(),
                  HttpResponse.BodyHandlers.ofInputStream());
      try (InputStream body = response.body()) {
        if (response.statusCode() != 200) {
          throw new IOException("the server answered " + response.statusCode());
        }
        final InputStream content = file.entry().isPresent() ? entry(body, file) : body;
        final String sum = copy(content, partial, file);
        if (!sum.equals(file.sha256())) {
          throw new IOException("its checksum is " + sum + ", not " + file.sha256());
        }
      }
      // Windows does not replace a library that another process has loaded in the meantime.
      if (!Files.isRegularFile(path) || !file.sha256().equals(sha256(path))) {
        Files.move(
            partial, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
      }
    } finally {
      Files.deleteIfExists(partial);
    }
  }

  private static InputStream entry(final InputStream archive, final ModelFile file)
      throws IOException {
    final ZipInputStream zip = new ZipInputStream(archive);
    for (ZipEntry entry = zip.getNextEntry(); entry != null; entry = zip.getNextEntry()) {
      if (entry.getName().equals(file.entry().orElseThrow())) {
        return zip;
      }
    }
    throw new IOException("the archive does not hold " + file.entry().orElseThrow());
  }

  /** Stops as soon as there is more than expected. */
  private static String copy(final InputStream source, final Path target, final ModelFile file)
      throws IOException {
    final MessageDigest digest = digest();
    final byte[] block = new byte[BLOCK];
    long copied = 0;
    long reported = 0;
    try (OutputStream out = Files.newOutputStream(target)) {
      for (int count = source.read(block); count >= 0; count = source.read(block)) {
        copied += count;
        if (copied > file.size()) {
          throw new IOException("it is larger than expected");
        }
        digest.update(block, 0, count);
        out.write(block, 0, count);
        final long percent = copied * 100 / file.size();
        if (percent >= reported + PROGRESS_STEP) {
          reported = percent - percent % PROGRESS_STEP;
          LOG.log(System.Logger.Level.DEBUG, "{0}: {1}%", file.name(), reported);
        }
      }
    }
    return HexFormat.of().formatHex(digest.digest());
  }

  private static String sha256(final Path path) throws IOException {
    try (DigestInputStream in = new DigestInputStream(Files.newInputStream(path), digest())) {
      final byte[] block = new byte[BLOCK];
      while (in.read(block) >= 0) {
        // Reading is what computes the sum.
      }
      return HexFormat.of().formatHex(in.getMessageDigest().digest());
    }
  }

  private static MessageDigest digest() {
    try {
      return MessageDigest.getInstance("SHA-256");
    } catch (final NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }
}
