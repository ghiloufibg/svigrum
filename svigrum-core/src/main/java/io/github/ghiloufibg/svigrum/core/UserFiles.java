package io.github.ghiloufibg.svigrum.core;

import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/** Changes files that belong to the user and hold more than our own settings. */
public final class UserFiles {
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
        move(draft, target);
      } finally {
        Files.deleteIfExists(draft);
      }
    } catch (final IOException e) {
      throw new SvigrumConfigException("Cannot change " + path + ": " + e, e);
    }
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
