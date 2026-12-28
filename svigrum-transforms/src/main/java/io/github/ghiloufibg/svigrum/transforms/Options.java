package io.github.ghiloufibg.svigrum.transforms;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/** The options and operands of a command, read like GNU's {@code getopt}. */
record Options(List<String> names, List<String> operands) {
  /**
   * @param letters the accepted letters, each followed by a colon if it takes a value
   * @param words the accepted long names, each followed by {@code =} if it takes a value
   */
  static Optional<Options> parse(
      final List<String> arguments, final String letters, final List<String> words) {
    final List<String> names = new ArrayList<>();
    final List<String> operands = new ArrayList<>();
    int i = 0;
    while (i < arguments.size()) {
      final String argument = arguments.get(i++);
      if (argument.equals("--")) {
        operands.addAll(arguments.subList(i, arguments.size()));
        break;
      }
      final int used;
      if (argument.startsWith("--")) {
        used = readWord(argument.substring(2), words, names);
      } else if (argument.startsWith("-") && argument.length() > 1) {
        used = readLetters(argument.substring(1), letters, names);
      } else {
        operands.add(argument);
        continue;
      }
      if (used < 0 || i + used > arguments.size()) {
        return Optional.empty();
      }
      i += used;
    }
    return Optional.of(new Options(names, operands));
  }

  /** Returns how many of the next arguments belong to this one, or -1 if it is not accepted. */
  private static int readWord(
      final String argument, final List<String> words, final List<String> names) {
    final int equals = argument.indexOf('=');
    final String name = equals < 0 ? argument : argument.substring(0, equals);
    final List<String> found =
        words.contains(name) || words.contains(name + "=")
            ? words.stream().filter(word -> word.equals(name) || word.equals(name + "=")).toList()
            : words.stream().filter(word -> word.startsWith(name)).toList();
    if (found.size() != 1) {
      return -1;
    }
    final boolean takesValue = found.getFirst().endsWith("=");
    names.add("--" + (takesValue ? found.getFirst().replace("=", "") : found.getFirst()));
    if (!takesValue) {
      return equals < 0 ? 0 : -1;
    }
    return equals < 0 ? 1 : 0;
  }

  private static int readLetters(
      final String argument, final String letters, final List<String> names) {
    for (int i = 0; i < argument.length(); i++) {
      final char letter = argument.charAt(i);
      final int known = letter == ':' ? -1 : letters.indexOf(letter);
      if (known < 0) {
        return -1;
      }
      names.add("-" + letter);
      if (letters.startsWith(":", known + 1)) {
        return i + 1 == argument.length() ? 1 : 0;
      }
    }
    return 0;
  }
}
