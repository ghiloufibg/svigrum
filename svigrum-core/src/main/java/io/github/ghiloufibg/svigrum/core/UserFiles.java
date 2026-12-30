package io.github.ghiloufibg.svigrum.core;

import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.DirectoryNotEmptyException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.FileSystemException;
import java.nio.file.FileSystemLoopException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.NotDirectoryException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.concurrent.locks.LockSupport;

/** Changes files that belong to the user and hold more than our own settings. */
public final class UserFiles {
  private static final int MAX_ATTEMPTS = 10;

  private UserFiles() {}

  /** Replaces the content at once, and keeps the permissions and links of the file. */
  public static void replace(final Path path, final byte[] content) {
    try {
      // A link must keep pointing to the file, which some people keep in a repository.
      final Path target = Files.exists(path) ? path.toRealPath() : path;
      Files.createDirectories(target.toAbsolutePath().getParent());
      final Path draft = target.resolveSibling(target.getFileName() + ".svigrum");
      try {
        if (Files.exists(target)) {
          // This keeps the permissions: the file may hold secrets.
          Files.copy(
              target,
              draft,
              StandardCopyOption.COPY_ATTRIBUTES,
              StandardCopyOption.REPLACE_EXISTING);
        }
        Files.write(draft, content);
        patiently(() -> move(draft, target));
      } finally {
        Files.deleteIfExists(draft);
      }
    } catch (final IOException e) {
      throw new SvigrumConfigException("Cannot change " + path + ": " + e, e);
    }
  }

  interface Step {
    void run() throws IOException;
  }

  /** Windows refuses to replace a file while another program, such as a virus scanner, reads it. */
  static void patiently(final Step step) throws IOException {
    for (int attempt = 1; ; attempt++) {
      try {
        step.run();
        return;
      } catch (final FileSystemException e) {
        if (!mayClearUp(e) || attempt == MAX_ATTEMPTS) {
          throw e;
        }
        LockSupport.parkNanos(Duration.ofMillis(10L * attempt).toNanos());
      }
    }
  }

  /**
   * Whether waiting can help: another program holds the file. A missing file, or a directory where
   * a file is expected, stays that way, so those fail at once.
   */
  private static boolean mayClearUp(final FileSystemException e) {
    return !(e instanceof NoSuchFileException
        || e instanceof FileAlreadyExistsException
        || e instanceof NotDirectoryException
        || e instanceof DirectoryNotEmptyException
        || e instanceof FileSystemLoopException
        || e instanceof AtomicMoveNotSupportedException);
  }

  /** Without a moment in which there is no file. */
  private static void move(final Path draft, final Path target) throws IOException {
    try {
      Files.move(draft, target, StandardCopyOption.ATOMIC_MOVE);
    } catch (final AtomicMoveNotSupportedException e) {
      Files.move(draft, target, StandardCopyOption.REPLACE_EXISTING);
    }
  }
}
