package io.github.ghiloufibg.svigrum.transforms;

import java.util.List;
import java.util.function.UnaryOperator;

/** The lines of a text, and whether the last one ends with a line feed. */
record Rows(List<String> rows, boolean endsLine) {
  static Rows of(final String text) {
    if (text.isEmpty()) {
      return new Rows(List.of(), false);
    }
    final boolean endsLine = text.endsWith("\n");
    return new Rows(
        PythonText.lines(endsLine ? text.substring(0, text.length() - 1) : text), endsLine);
  }

  Rows map(final UnaryOperator<List<String>> change) {
    return new Rows(change.apply(rows), endsLine);
  }

  String join() {
    final String text = String.join("\n", rows);
    return endsLine ? text + "\n" : text;
  }
}
