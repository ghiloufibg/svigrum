package io.github.ghiloufibg.svigrum.core;

import java.io.IOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;

/** Files with content that is nobody else's business. */
public final class PrivateFiles {
  private PrivateFiles() {}

  /**
   * Creates an empty file that only its owner can read, if there is none. On Windows, it inherits
   * the rights of its folder, which in a user's profile exclude other users.
   */
  public static void create(final Path path) throws IOException {
    final Path folder = path.toAbsolutePath().getParent();
    if (folder != null) {
      Files.createDirectories(folder);
    }
    try {
      if (path.getFileSystem().supportedFileAttributeViews().contains("posix")) {
        Files.createFile(
            path,
            PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
      } else {
        Files.createFile(path);
      }
    } catch (final FileAlreadyExistsException e) {
      // Another process was faster.
    }
  }
}
