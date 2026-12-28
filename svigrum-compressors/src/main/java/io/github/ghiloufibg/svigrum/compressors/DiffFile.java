// Ported from Headroom 0.46.0: crates/headroom-core/src/transforms/diff_compressor.rs
// Copyright 2025 Headroom Contributors. Licensed under the Apache License, Version 2.0.
package io.github.ghiloufibg.svigrum.compressors;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;
import java.util.regex.Pattern;

/** The part of a diff about one file, filled line by line. */
final class DiffFile {
  private static final Pattern HEADER =
      Pattern.compile("diff --(?:git a/.+ b/.+|combined .+|cc .+)", Pattern.DOTALL);
  private static final Pattern OLD_NAME = Pattern.compile("--- (?:a/.+|/dev/null)", Pattern.DOTALL);
  private static final Pattern NEW_NAME =
      Pattern.compile("\\+\\+\\+ (?:b/.+|/dev/null)", Pattern.DOTALL);
  private static final Pattern BINARY = Pattern.compile("Binary files .+ differ", Pattern.DOTALL);
  private static final List<String> RENAMES =
      List.of("rename ", "similarity ", "copy ", "dissimilarity ");

  private final String header;
  private final List<String> renames = new ArrayList<>();
  private final List<DiffHunk> hunks = new ArrayList<>();
  private String oldName = "";
  private String newName = "";
  private boolean created;
  private boolean deleted;
  private boolean binary;

  DiffFile(final String header) {
    this.header = header;
  }

  static boolean isHeader(final String line) {
    return HEADER.matcher(line).matches();
  }

  List<DiffHunk> hunks() {
    return hunks;
  }

  void add(final String line) {
    created |= line.startsWith("new file mode");
    deleted |= line.startsWith("deleted file mode");
    if (RENAMES.stream().anyMatch(line::startsWith)) {
      renames.add(line);
    }
    binary |= BINARY.matcher(line).matches();
    if (OLD_NAME.matcher(line).matches()) {
      oldName = line;
    } else if (NEW_NAME.matcher(line).matches()) {
      newName = line;
    } else if (DiffHunk.isHeader(line)) {
      hunks.add(new DiffHunk(line, new ArrayList<>()));
    } else if (!hunks.isEmpty()) {
      hunks.getLast().lines().add(line);
    }
  }

  int additions() {
    return hunks.stream().mapToInt(DiffFile::additions).sum();
  }

  int deletions() {
    return hunks.stream().mapToInt(DiffFile::deletions).sum();
  }

  /** In a plain hunk, a line that starts with three signs does not count, as in the reference. */
  static int additions(final DiffHunk hunk) {
    return count(hunk, hunk::isAddition, "+++");
  }

  static int deletions(final DiffHunk hunk) {
    return count(hunk, hunk::isDeletion, "---");
  }

  private static int count(
      final DiffHunk hunk, final Predicate<String> change, final String notCounted) {
    final boolean plain = hunk.parents() == 1;
    return (int)
        hunk.lines().stream()
            .filter(change)
            .filter(line -> !plain || !line.startsWith(notCounted))
            .count();
  }

  void render(final List<DiffHunk> kept, final List<String> output) {
    output.add(header);
    output.addAll(renames);
    if (created) {
      output.add("new file mode 100644");
    } else if (deleted) {
      output.add("deleted file mode 100644");
    }
    if (binary) {
      output.add("Binary files differ");
      return;
    }
    if (!oldName.isEmpty()) {
      output.add(oldName);
    }
    if (!newName.isEmpty()) {
      output.add(newName);
    }
    for (final DiffHunk hunk : kept) {
      output.add(hunk.header());
      output.addAll(hunk.lines());
    }
  }
}
