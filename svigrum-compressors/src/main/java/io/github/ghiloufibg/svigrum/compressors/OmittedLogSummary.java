// Ported from Headroom 0.46.0: crates/headroom-core/src/transforms/log_compressor.rs
// Copyright 2025 Headroom Contributors. Licensed under the Apache License, Version 2.0.
package io.github.ghiloufibg.svigrum.compressors;

import java.util.ArrayList;
import java.util.List;
import java.util.NavigableSet;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;

/** Names the files and exception types that only appear in the omitted lines. */
final class OmittedLogSummary {
  private static final int NAMES_SHOWN = 5;

  private OmittedLogSummary() {}

  /** An empty text, or a description that starts with a colon. */
  static String of(final List<LogLine> all, final List<LogLine> kept, final Set<Integer> numbers) {
    final NavigableSet<String> errors = new TreeSet<>();
    final NavigableSet<String> files = new TreeSet<>();
    for (final LogLine line : all) {
      if (!numbers.contains(line.number())) {
        errorType(line.content()).ifPresent(errors::add);
        sourceFile(line.content()).ifPresent(files::add);
      }
    }
    for (final LogLine line : kept) {
      errorType(line.content()).ifPresent(errors::remove);
      sourceFile(line.content()).ifPresent(files::remove);
    }
    final List<String> parts = new ArrayList<>();
    if (!files.isEmpty()) {
      parts.add(files.size() + (files.size() == 1 ? " file" : " files"));
    }
    if (!errors.isEmpty()) {
      final String names = String.join(", ", errors.stream().limit(NAMES_SHOWN).toList());
      parts.add(
          errors.size()
              + (errors.size() == 1 ? " exception type (" : " exception types (")
              + names
              + (errors.size() > NAMES_SHOWN ? ", ...)" : ")"));
    }
    return parts.isEmpty() ? "" : ": " + String.join(", ", parts);
  }

  private static Optional<String> errorType(final String line) {
    final String trimmed = Text.trim(line);
    final int bracket = trimmed.indexOf(']');
    if (trimmed.startsWith("error[") && bracket > 6) {
      final String code = trimmed.substring(6, bracket);
      if (Text.isMadeOf(code, "")) {
        return Optional.of(code);
      }
    }
    final String detail = trimmed.startsWith("E ") ? Text.trimStart(trimmed.substring(2)) : trimmed;
    final int colon = detail.indexOf(':');
    if (colon <= 0) {
      return Optional.empty();
    }
    final String head = detail.substring(0, colon);
    final boolean named =
        head.endsWith("Error") || head.endsWith("Exception") || head.endsWith("Warning");
    final boolean capital = head.charAt(0) >= 'A' && head.charAt(0) <= 'Z';
    return named && capital && Text.isMadeOf(head, "_.") ? Optional.of(head) : Optional.empty();
  }

  private static Optional<String> sourceFile(final String line) {
    final String trimmed = Text.trim(line);
    if (trimmed.startsWith("File \"")) {
      final int end = trimmed.indexOf('"', 6);
      if (end >= 0) {
        return Optional.of(trimmed.substring(6, end));
      }
    }
    final int arrow = trimmed.indexOf("--> ");
    if (arrow < 0) {
      return Optional.empty();
    }
    final String file = trimmed.substring(arrow + 4).split(":", -1)[0];
    return file.contains(".") ? Optional.of(file) : Optional.empty();
  }
}
