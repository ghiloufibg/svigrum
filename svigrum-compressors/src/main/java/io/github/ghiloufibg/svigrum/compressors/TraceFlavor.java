// Ported from Headroom 0.46.0: crates/headroom-core/src/transforms/log_compressor.rs
// Copyright 2025 Headroom Contributors. Licensed under the Apache License, Version 2.0.
package io.github.ghiloufibg.svigrum.compressors;

import java.util.Optional;
import java.util.regex.Pattern;

/** The kinds of stack traces, with the lines that open, continue and end each of them. */
enum TraceFlavor {
  PYTHON {
    @Override
    boolean opens(final String line, final String trimmed) {
      return trimmed.startsWith("Traceback (most recent call last)")
          || (trimmed.startsWith("File \"")
              && trimmed.contains("\", line ")
              && Text.isDigit(trimmed.charAt(trimmed.length() - 1)));
    }

    @Override
    boolean continues(final String line, final String trimmed, final int length) {
      return line.isEmpty()
          || LogLine.isIndented(line)
          || trimmed.startsWith("Traceback")
          || trimmed.startsWith("File ")
          || trimmed.startsWith("During handling")
          || trimmed.startsWith("The above exception")
          || (!trimmed.isEmpty() && Character.isUpperCase(trimmed.codePointAt(0)));
    }
  },
  DOT_NET {
    @Override
    boolean opens(final String line, final String trimmed) {
      return trimmed.startsWith("Unhandled exception.")
          || (trimmed.startsWith("at ") && trimmed.contains(") in ") && trimmed.contains(":line "));
    }

    @Override
    boolean continues(final String line, final String trimmed, final int length) {
      return line.isEmpty()
          || trimmed.startsWith("at ")
          || trimmed.startsWith("--->")
          || trimmed.startsWith("--- End of")
          || isExceptionHead(trimmed);
    }

    private static boolean isExceptionHead(final String trimmed) {
      final int colon = trimmed.indexOf(':');
      final String head = colon < 0 ? "" : trimmed.substring(0, colon);
      return head.endsWith("Exception") && head.contains(".") && Text.isMadeOf(head, "._`+");
    }
  },
  JAVASCRIPT {
    @Override
    boolean opens(final String line, final String trimmed) {
      return trimmed.startsWith("at ")
          && trimmed.contains("(")
          && trimmed.contains(")")
          && POSITION.matcher(trimmed).find();
    }

    @Override
    boolean continues(final String line, final String trimmed, final int length) {
      return line.isEmpty() || trimmed.startsWith("at ");
    }
  },
  JAVA {
    @Override
    boolean opens(final String line, final String trimmed) {
      final int parenthesis = trimmed.indexOf('(');
      return trimmed.startsWith("at ")
          && parenthesis > 3
          && Text.isMadeOf(trimmed.substring(3, parenthesis), "._$/");
    }

    @Override
    boolean continues(final String line, final String trimmed, final int length) {
      return line.isEmpty()
          || trimmed.startsWith("at ")
          || trimmed.startsWith("Caused by:")
          || trimmed.startsWith("Suppressed:")
          || isMoreFrames(trimmed);
    }

    private static boolean isMoreFrames(final String trimmed) {
      if (!trimmed.startsWith("... ")) {
        return false;
      }
      final String rest = trimmed.substring(4);
      final int digits = Text.leadingDigits(rest);
      return digits > 0 && Text.trim(rest.substring(digits)).equals("more");
    }
  },
  RUST_ERROR {
    @Override
    boolean opens(final String line, final String trimmed) {
      return trimmed.startsWith("--> ") && POSITION.matcher(trimmed).find();
    }

    @Override
    boolean continues(final String line, final String trimmed, final int length) {
      return line.isEmpty() || trimmed.startsWith("--> ");
    }
  },
  RUST_BACKTRACE {
    @Override
    boolean opens(final String line, final String trimmed) {
      return (trimmed.startsWith("thread '") && trimmed.contains("panicked at"))
          || trimmed.startsWith("stack backtrace:")
          || isRustFrame(line);
    }

    @Override
    boolean continues(final String line, final String trimmed, final int length) {
      return line.isEmpty()
          || length == 1
          || Text.leadingDigits(trimmed) > 0
          || LogLine.isIndented(line)
          || trimmed.startsWith("stack backtrace:")
          || trimmed.startsWith("note: run with");
    }
  },
  GO_PANIC {
    @Override
    boolean opens(final String line, final String trimmed) {
      return line.startsWith("panic: ")
          || line.startsWith("fatal error: ")
          || GOROUTINE.matcher(line).lookingAt();
    }

    @Override
    boolean continues(final String line, final String trimmed, final int length) {
      return line.isEmpty()
          || line.startsWith("\t")
          || line.startsWith("[signal ")
          || opens(line, trimmed)
          || isGoCall(line);
    }
  };

  private static final Pattern POSITION = Pattern.compile(":[0-9]+:[0-9]");
  private static final Pattern GOROUTINE = Pattern.compile("goroutine [0-9]+ \\[");
  private static final Pattern RUST_FRAME = Pattern.compile("[0-9]+: *0x[0-9a-fA-F]");

  abstract boolean opens(String line, String trimmed);

  abstract boolean continues(String line, String trimmed, int length);

  /** Whether a trace of {@code length} lines so far includes this next line. */
  final boolean includes(final String line, final int length) {
    return continues(line, Text.trimStart(line), length);
  }

  static Optional<TraceFlavor> openedBy(final String line) {
    final String trimmed = Text.trimStart(line);
    for (final TraceFlavor flavor : values()) {
      if (flavor.opens(line, trimmed)) {
        return Optional.of(flavor);
      }
    }
    return Optional.empty();
  }

  static boolean isFrame(final String line) {
    final String trimmed = Text.trimStart(line);
    return trimmed.startsWith("at ")
        || (trimmed.startsWith("File \"") && trimmed.contains("\", line "))
        || isRustFrame(line)
        || (line.startsWith("\t") && line.contains(".go:") && line.contains(" +0x"))
        || isGoCall(line);
  }

  private static boolean isRustFrame(final String line) {
    return RUST_FRAME.matcher(Text.trimStart(line)).lookingAt();
  }

  private static boolean isGoCall(final String line) {
    if (line.startsWith("created by ")) {
      return true;
    }
    final int parenthesis = line.indexOf('(');
    if (LogLine.isIndented(line) || !line.endsWith(")") || parenthesis < 0) {
      return false;
    }
    final String symbol = line.substring(0, parenthesis);
    return symbol.contains(".") && Text.isMadeOf(symbol, "._/*");
  }
}
