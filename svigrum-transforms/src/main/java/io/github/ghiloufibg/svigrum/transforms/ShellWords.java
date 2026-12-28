package io.github.ghiloufibg.svigrum.transforms;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/** Splits a command line into words the way a POSIX shell does. */
final class ShellWords {
  private static final String SPACES = " \t\r\n";
  private static final char NONE = 0;

  private ShellWords() {}

  /** Returns nothing when a quote is not closed or the text ends with a lone backslash. */
  static Optional<List<String>> split(final String text, final boolean withEscapes) {
    final List<String> words = new ArrayList<>();
    final StringBuilder word = new StringBuilder();
    boolean started = false;
    char quote = NONE;
    for (int i = 0; i < text.length(); i++) {
      final char c = text.charAt(i);
      if (c == '\\' && withEscapes && quote != '\'') {
        if (++i == text.length()) {
          return Optional.empty();
        }
        final char next = text.charAt(i);
        if (quote == '"' && next != '\\' && next != '"') {
          word.append(c);
        }
        word.append(next);
        started = true;
      } else if (quote != NONE) {
        if (c == quote) {
          quote = NONE;
        } else {
          word.append(c);
        }
      } else if (c == '"' || c == '\'') {
        quote = c;
        started = true;
      } else if (SPACES.indexOf(c) >= 0) {
        if (started) {
          words.add(word.toString());
        }
        word.setLength(0);
        started = false;
      } else {
        word.append(c);
        started = true;
      }
    }
    if (started) {
      words.add(word.toString());
    }
    return quote == NONE ? Optional.of(words) : Optional.empty();
  }
}
