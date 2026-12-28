// Ported from Headroom 0.46.0: headroom/transforms/content_router.py
// Copyright 2025 Headroom Contributors. Licensed under the Apache License, Version 2.0.
package io.github.ghiloufibg.svigrum.transforms;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/** Tells from a command line whether it prints a file, searches, or lists files. */
final class ShellCommands {
  private static final Set<String> SHELLS = Set.of("sh", "bash", "zsh", "dash");
  private static final Set<String> POWERSHELLS = Set.of("pwsh", "powershell");
  private static final Set<String> SCRIPT_OPTIONS = Set.of("-c", "-lc", "-lic", "-ic");
  private static final Set<String> READERS =
      Set.of("cat", "head", "tail", "nl", "bat", "less", "more");
  private static final Set<String> SEARCHERS =
      Set.of("grep", "egrep", "fgrep", "rg", "ripgrep", "ag", "ack");
  private static final Set<String> WRAPPERS =
      Set.of(
          "rtk", "sudo", "env", "time", "nice", "ionice", "nohup", "stdbuf", "command", "timeout",
          "xargs");
  private static final Pattern LOCK_FILE =
      PythonText.regex(
          "(^|[\\s/])(bun\\.lock|bun\\.lockb|package-lock\\.json|npm-shrinkwrap\\.json|yarn\\.lock"
              + "|pnpm-lock\\.yaml|uv\\.lock|poetry\\.lock|Pipfile\\.lock|requirements\\.txt\\.lock"
              + "|Cargo\\.lock|go\\.sum|Gemfile\\.lock|composer\\.lock|flake\\.lock"
              + "|Package\\.resolved|gradle\\.lockfile|packages\\.lock\\.json)(\\s|$)",
          Pattern.CASE_INSENSITIVE);
  private static final Pattern CHANGE_FOLDER =
      PythonText.regex("^cd\\s+[^&;|]+(?:&&|;)\\s*(.*)$", Pattern.DOTALL);
  private static final Pattern HERE_DOCUMENT = PythonText.regex("(^|\\s)<<");
  private static final Pattern SEPARATOR = PythonText.regex("\\|\\||&&|;|\\n");
  private static final Pattern OUTPUT_FILE = PythonText.regex("(^|\\s)(>>?|tee\\b)");
  private static final Pattern POSITIONAL_CALL =
      PythonText.regex(
          "(?<wrappers>(?:[\\w./=+-]+\\s+)*)(?:[\\w./-]*/)?(?:sh|bash|zsh|dash)(?:\\s+--[\\w-]+)*"
              + "\\s+-(?:c|lc|lic|ic)\\s+'(?<script>[^']*)'"
              + "(?:\\s+(?:[\\w./-]+|'[^']*'|\"[^\"$`\\\\]*\"))+\\s*");
  private static final Pattern POSITIONAL_READ =
      PythonText.regex("\\s*([a-z]+)\\s+(?:--\\s+)?\"\\$(?:([1-9])|\\{([1-9])\\})\"\\s*");
  private static final Pattern GIT_FILE =
      PythonText.regex("(?:[^:]*@\\{[^}]+\\}:|:[0-3]:|[^:]*:)(.+)");
  private static final List<String> SED_WORDS =
      List.of(
          "quiet",
          "silent",
          "expression=",
          "file=",
          "line-length=",
          "regexp-extended",
          "separate",
          "unbuffered",
          "null-data",
          "binary",
          "posix",
          "sandbox",
          "debug",
          "follow-symlinks",
          "in-place");
  private static final Pattern FENCED =
      PythonText.regex("```(?:[\\w.-]+)?[ \\t]*\\n(.*?)```", Pattern.DOTALL);

  private record Filter(String letters, List<String> words) {}

  private static final Filter HEAD_TAIL =
      new Filter(
          "n:c:qvz", List.of("lines=", "bytes=", "quiet", "silent", "verbose", "zero-terminated"));
  private static final Map<String, Filter> ROW_FILTERS =
      Map.of(
          "head",
          HEAD_TAIL,
          "tail",
          HEAD_TAIL,
          "sort",
          new Filter(
              "bdfghiMnRrsuVk:t:S:",
              List.of(
                  "ignore-leading-blanks",
                  "dictionary-order",
                  "ignore-case",
                  "general-numeric-sort",
                  "human-numeric-sort",
                  "ignore-nonprinting",
                  "month-sort",
                  "numeric-sort",
                  "random-sort",
                  "reverse",
                  "version-sort",
                  "stable",
                  "unique",
                  "key=",
                  "field-separator=",
                  "buffer-size=",
                  "parallel=")),
          "uniq",
          new Filter(
              "dDuif:s:w:",
              List.of(
                  "repeated",
                  "all-repeated",
                  "unique",
                  "ignore-case",
                  "skip-fields=",
                  "skip-chars=",
                  "check-chars=")));

  private record Cmdlet(Set<String> switches, Set<String> valued) {}

  private static final Map<String, Cmdlet> CMDLETS =
      Map.of(
          "sort-object",
          new Cmdlet(
              Set.of("descending", "unique", "casesensitive", "stable"),
              Set.of("top", "bottom", "culture")),
          "select-object",
          new Cmdlet(
              Set.of("unique", "caseinsensitive", "wait"),
              Set.of("first", "last", "skip", "skiplast", "index", "skipindex")));
  private static final Set<String> POWERSHELL_COMMANDS =
      Set.of("get-childitem", "gci", "resolve-path", "sort-object", "select-object", "select");

  private record Search(
      String valueLetters, Set<String> valueWords, String letters, Set<String> names) {}

  private static final Search RIPGREP =
      new Search(
          "ABCEMdefgjmrtT",
          Set.of(
              "--regexp",
              "--file",
              "--replace",
              "--glob",
              "--iglob",
              "--ignore-file",
              "--pre",
              "--pre-glob",
              "--context-separator",
              "--field-context-separator",
              "--field-match-separator",
              "--path-separator"),
          "l",
          Set.of("--files-with-matches", "--files-without-match", "--files"));
  private static final Search GREP =
      new Search(
          "ABCDdefm",
          Set.of(
              "--regexp",
              "--file",
              "--label",
              "--group-separator",
              "--include",
              "--exclude",
              "--exclude-dir",
              "--exclude-from"),
          "lL",
          Set.of("--files-with-matches", "--files-without-match"));

  private static final Pattern AFTER_PIPE = PythonText.regex("(?<=\\|)\\s+");
  private static final Pattern SCRIPT =
      PythonText.regex(
          "(?<!\\S)-(?:c|lc|lic|ic|command)\\s+(.+)", Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
  private static final Pattern RUNS_COMMAND = PythonText.regex("--exec|-[A-Za-z]*[xX]");
  private static final Pattern LINE_COUNT = PythonText.regex("-\\d+");

  private ShellCommands() {}

  private record Program(String name, List<String> arguments) {
    static final Program NONE = new Program("", List.of());
  }

  /** The command in the first code block of a message, for agents that write commands as text. */
  static String fenced(final String message) {
    final Matcher matcher = FENCED.matcher(message);
    return message.contains("```") && matcher.find() ? PythonText.strip(matcher.group(1)) : "";
  }

  static boolean readsFile(final String command) {
    return readsFile(command, null);
  }

  /** Whether a command prints {@code gitTree}, or any file when that is {@code null}. */
  static boolean readsFile(final String command, final String gitTree) {
    final String text = withoutFolderChange(command);
    if (HERE_DOCUMENT.matcher(text).find()) {
      return false;
    }
    final List<String> segments = segments(text);
    return (gitTree == null || segments.size() == 1)
        && segments.stream().anyMatch(segment -> segmentReadsFile(segment, gitTree));
  }

  private static String withoutFolderChange(final String command) {
    String text = PythonText.strip(command);
    Matcher matcher = CHANGE_FOLDER.matcher(text);
    while (matcher.lookingAt()) {
      text = PythonText.strip(matcher.group(1));
      matcher = CHANGE_FOLDER.matcher(text);
    }
    return text;
  }

  private static List<String> segments(final String command) {
    final String masked = masked(command);
    final List<String> segments = new ArrayList<>();
    final Matcher matcher = SEPARATOR.matcher(masked);
    int start = 0;
    while (matcher.find()) {
      final String before = PythonText.stripEnd(masked.substring(start, matcher.start()));
      if (matcher.group().equals("\n") && (before.endsWith("|") || before.endsWith("|&"))) {
        continue;
      }
      if (!before.isEmpty()) {
        segments.add(PythonText.strip(command.substring(start, matcher.start())));
      }
      start = matcher.end();
    }
    if (!PythonText.isBlank(masked.substring(start))) {
      segments.add(PythonText.strip(command.substring(start)));
    }
    return segments;
  }

  /** Overwrites everything quoted or escaped by underscores, and comments by spaces. */
  private static String masked(final String command) {
    final char[] out = command.toCharArray();
    char quote = 0;
    boolean wordStart = true;
    for (int i = 0; i < out.length; i++) {
      final char c = command.charAt(i);
      final boolean last = i + 1 == out.length;
      if (c == '\\' && quote != '\'') {
        final boolean continuation = !last && command.charAt(i + 1) == '\n';
        out[i] = continuation ? ' ' : '_';
        if (!last) {
          out[i + 1] = out[i];
        }
        wordStart = continuation;
        i++;
      } else if (quote != 0) {
        if (c == quote) {
          quote = 0;
        } else {
          out[i] = '_';
        }
      } else if (c == '\'' || c == '"') {
        quote = c;
        wordStart = false;
      } else if (c == '#' && wordStart) {
        while (i < out.length && command.charAt(i) != '\n') {
          out[i++] = ' ';
        }
        i--;
      } else {
        wordStart = PythonText.isSpace(c) || ";&|()".indexOf(c) >= 0;
      }
    }
    return new String(out);
  }

  private static boolean segmentReadsFile(final String segment, final String gitTree) {
    final String masked = masked(segment);
    if (OUTPUT_FILE.matcher(masked).find()) {
      return false;
    }
    final int pipe = masked.indexOf('|');
    if (pipe >= 0 && gitTree != null) {
      return false;
    }
    final String command =
        PythonText.strip(joined(pipe < 0 ? segment : segment.substring(0, pipe)));
    final Program program = program(PythonText.words(command));
    if (SHELLS.contains(program.name()) && !program.arguments().isEmpty()) {
      return scriptReadsFile(command, gitTree);
    }
    if (program.name().equals("git")) {
      return gitShowsFile(program.arguments(), gitTree);
    }
    return gitTree == null
        && (READERS.contains(program.name())
            || (program.name().equals("sed") && sedOnlyPrints(program.arguments())))
        && !LOCK_FILE.matcher(command).find();
  }

  private static boolean scriptReadsFile(final String command, final String gitTree) {
    final List<String> arguments =
        ShellWords.split(withoutComment(joined(command)), true)
            .map(words -> program(words).arguments())
            .orElse(List.of());
    for (int i = 0; i + 1 < arguments.size(); i++) {
      if (SCRIPT_OPTIONS.contains(arguments.get(i))) {
        final String script = arguments.get(i + 1);
        return !readsPositionalLockFile(command, script, arguments.subList(i + 2, arguments.size()))
            && readsFile(script, gitTree);
      }
    }
    return false;
  }

  /** Recognises {@code sh -c 'cat "$1"' _ package-lock.json}. */
  private static boolean readsPositionalLockFile(
      final String command, final String script, final List<String> arguments) {
    final Matcher call = POSITIONAL_CALL.matcher(withoutComment(command));
    final Matcher read = POSITIONAL_READ.matcher(script);
    if (arguments.size() < 2
        || !call.matches()
        || !call.group("script").equals(script)
        || !read.matches()
        || !READERS.contains(read.group(1))) {
      return false;
    }
    final List<String> wrappers = PythonText.words(call.group("wrappers"));
    if (!program(wrappers).name().isEmpty()
        || wrappers.stream().anyMatch(word -> baseName(word).equals("xargs"))) {
      return false;
    }
    final int position = Integer.parseInt(read.group(2) == null ? read.group(3) : read.group(2));
    return position < arguments.size()
        && LOCK_FILE.matcher(fileName(arguments.get(position))).matches();
  }

  private static boolean gitShowsFile(final List<String> arguments, final String gitTree) {
    final List<String> words = new ArrayList<>(words(arguments));
    if (!words.isEmpty() && words.getFirst().equals("--no-pager")) {
      words.removeFirst();
    }
    if (words.isEmpty() || !words.removeFirst().equals("show")) {
      return false;
    }
    if (!words.isEmpty() && words.getLast().equals("--")) {
      words.removeLast();
    }
    words.removeIf(word -> word.equals("--no-color") || word.equals("--color=never"));
    if (words.size() != 1
        || words.getFirst().startsWith("-")
        || (gitTree != null && !words.getFirst().equals(gitTree))) {
      return false;
    }
    final Matcher file = GIT_FILE.matcher(words.getFirst());
    return file.matches() && !LOCK_FILE.matcher(file.group(1)).find();
  }

  private static List<String> words(final List<String> arguments) {
    return ShellWords.split(withoutComment(String.join(" ", arguments)), true).orElse(List.of());
  }

  private static String withoutComment(final String command) {
    char quote = 0;
    boolean wordStart = true;
    for (int i = 0; i < command.length(); i++) {
      final char c = command.charAt(i);
      if (c == '\\' && quote != '\'') {
        i++;
        wordStart = false;
      } else if (quote != 0) {
        quote = c == quote ? 0 : quote;
      } else if (c == '\'' || c == '"') {
        quote = c;
        wordStart = false;
      } else if (c == '#' && wordStart) {
        return command.substring(0, i);
      } else {
        wordStart = PythonText.isSpace(c);
      }
    }
    return command;
  }

  /** Joins lines that end with a backslash. */
  private static String joined(final String command) {
    if (!command.contains("\\\n")) {
      return command;
    }
    final String masked = masked(command);
    final StringBuilder out = new StringBuilder();
    int copied = 0;
    for (int i = command.indexOf("\\\n"); i >= 0; i = command.indexOf("\\\n", i + 2)) {
      if (masked.startsWith("  ", i)) {
        out.append(command, copied, i);
        copied = i + 2;
      }
    }
    return out.append(command.substring(copied)).toString();
  }

  private static boolean sedOnlyPrints(final List<String> arguments) {
    boolean quiet = false;
    // GNU and BSD versions of sed accept different options.
    for (final String letters : List.of("anErsuzbiIe:f:l:", "anErsuzbliIe:f:")) {
      final List<String> names =
          Options.parse(words(arguments), letters, SED_WORDS).map(Options::names).orElse(List.of());
      if (Stream.of("-i", "-I", "--in-place").anyMatch(names::contains)) {
        return false;
      }
      quiet |= Stream.of("-n", "--quiet", "--silent").anyMatch(names::contains);
    }
    return quiet;
  }

  private static String fileName(final String path) {
    return path.substring(path.lastIndexOf('/') + 1);
  }

  private static String baseName(final String path) {
    return fileName(path).toLowerCase(Locale.ROOT);
  }

  /** The program that a command runs, after variables and wrappers such as {@code sudo}. */
  private static Program program(final List<String> words) {
    int i = 0;
    while (i < words.size()) {
      final String word = words.get(i);
      if (word.indexOf('=') >= 0 && !word.startsWith("-")) {
        i++;
      } else if (WRAPPERS.contains(baseName(word))) {
        i++;
        while (i < words.size() && isWrapperOption(words.get(i))) {
          i++;
        }
      } else {
        return new Program(baseName(word), words.subList(i + 1, words.size()));
      }
    }
    return Program.NONE;
  }

  private static boolean isWrapperOption(final String word) {
    final String digits = word.replaceFirst("\\.", "");
    return word.startsWith("-")
        || (!digits.isEmpty() && digits.chars().allMatch(Character::isDigit));
  }

  static boolean searches(final String command) {
    final Program program = program(PythonText.words(withoutFolderChange(command)));
    final List<String> arguments = program.arguments();
    if (SHELLS.contains(program.name()) && !arguments.isEmpty()) {
      for (int i = 0; i + 1 < arguments.size(); i++) {
        if (SCRIPT_OPTIONS.contains(arguments.get(i))) {
          return searches(
              PythonText.strip(
                  String.join(" ", arguments.subList(i + 1, arguments.size())), "'\""));
        }
      }
      return false;
    }
    return SEARCHERS.contains(program.name())
        || (program.name().equals("git")
            && !arguments.isEmpty()
            && arguments.getFirst().toLowerCase(Locale.ROOT).equals("grep"));
  }

  static boolean listsFiles(final String command) {
    return listsFiles(command, false);
  }

  private static boolean listsFiles(final String command, final boolean startedInPowershell) {
    final List<String> segments = segments(withoutFolderChange(command));
    if (segments.size() != 1) {
      return false;
    }
    final String masked = maskedPipeline(segments.getFirst());
    if (masked.indexOf('\n') >= 0
        || !shape(masked).equals(shape(maskedPipeline(segments.getFirst().replace('\\', '/'))))) {
      return false;
    }
    final List<String> stages = stages(withoutComment(segments.getFirst()), masked);
    final Program raw = program(PythonText.words(stages.getFirst()));
    final String afterFolder = raw.name().substring(raw.name().lastIndexOf('\\') + 1);
    final String name =
        afterFolder.endsWith(".exe")
            ? afterFolder.substring(0, afterFolder.length() - 4)
            : afterFolder;
    final List<List<String>> filters = new ArrayList<>();
    for (final String stage : stages.subList(1, stages.size())) {
      final List<List<String>> readings = readings(stage);
      if (readings.isEmpty()) {
        return false;
      }
      readings.forEach(words -> filters.add(words.isEmpty() ? List.of("") : words));
    }
    final boolean powershell =
        startedInPowershell
            || POWERSHELL_COMMANDS.contains(name)
            || filters.stream().anyMatch(words -> POWERSHELL_COMMANDS.contains(commandName(words)));
    boolean relative = false;
    for (final List<String> words : filters) {
      if (commandName(words).equals("resolve-path")) {
        relative = has(words.subList(1, words.size()), "-relative");
      } else if (!passesRows(commandName(words), words.subList(1, words.size()), powershell)) {
        return false;
      }
    }
    return listsFiles(name, raw.arguments(), stages.getFirst(), relative);
  }

  private static boolean listsFiles(
      final String name,
      final List<String> arguments,
      final String command,
      final boolean relative) {
    if (SHELLS.contains(name) || POWERSHELLS.contains(name)) {
      final Matcher script = SCRIPT.matcher(command);
      return script.find()
          && listsFiles(
              PythonText.strip(PythonText.strip(script.group(1)), "'\""),
              POWERSHELLS.contains(name));
    }
    return switch (name) {
      case "get-childitem", "gci" -> relative || has(arguments, "-name");
      case "resolve-path" -> has(arguments, "-relative");
      case "fd", "fdfind" ->
          arguments.stream().noneMatch(word -> RUNS_COMMAND.matcher(word).lookingAt());
      case "rg", "ripgrep" -> printsNames(arguments, RIPGREP);
      case "grep" -> printsNames(arguments, GREP);
      default -> false;
    };
  }

  private static boolean printsNames(final List<String> arguments, final Search search) {
    final List<List<String>> readings = readings(String.join(" ", arguments));
    return !readings.isEmpty()
        && readings.stream().allMatch(words -> printsNamesOnly(words, search));
  }

  private static boolean printsNamesOnly(final List<String> words, final Search search) {
    for (int i = 0; i < words.size(); i++) {
      final String word = words.get(i);
      if (word.equals("--")) {
        return false;
      }
      if (search.names().contains(word)) {
        return true;
      }
      if (search.valueWords().contains(word)) {
        i++;
      } else if (word.startsWith("-") && !word.startsWith("--")) {
        for (int at = 1; at < word.length(); at++) {
          if (search.letters().indexOf(word.charAt(at)) >= 0) {
            return true;
          }
          if (search.valueLetters().indexOf(word.charAt(at)) >= 0) {
            i += at + 1 == word.length() ? 1 : 0;
            break;
          }
        }
      }
    }
    return false;
  }

  private static String commandName(final List<String> words) {
    return words.getFirst().toLowerCase(Locale.ROOT);
  }

  private static boolean has(final List<String> words, final String option) {
    return words.stream().anyMatch(word -> word.toLowerCase(Locale.ROOT).equals(option));
  }

  private static String maskedPipeline(final String command) {
    return AFTER_PIPE
        .matcher(masked(command))
        .replaceAll(spaces -> " ".repeat(spaces.group().length()));
  }

  /** Where the pipes and separators of a command are. */
  private static String shape(final String masked) {
    final StringBuilder shape = new StringBuilder();
    masked.chars().forEach(c -> shape.append("|&;\n".indexOf(c) < 0 ? '_' : (char) c));
    return shape.toString();
  }

  private static List<String> stages(final String command, final String masked) {
    final List<String> stages = new ArrayList<>();
    int start = 0;
    for (int i = 0; i <= masked.length(); i++) {
      if (i == masked.length() || masked.charAt(i) == '|') {
        stages.add(
            command.substring(Math.min(start, command.length()), Math.min(i, command.length())));
        start = i + 1;
      }
    }
    return stages;
  }

  /** The words of a command as a POSIX shell and as PowerShell read it. */
  private static List<List<String>> readings(final String text) {
    int backslashes = 0;
    while (backslashes < text.length() && text.charAt(text.length() - 1 - backslashes) == '\\') {
      backslashes++;
    }
    return Stream.of(
            ShellWords.split(backslashes % 2 == 0 ? text : text + "\\", true),
            ShellWords.split(text, false))
        .flatMap(Optional::stream)
        .toList();
  }

  /** Whether a command only leaves out or reorders lines. */
  private static boolean passesRows(
      final String program, final List<String> arguments, final boolean powershell) {
    final String name = program.equals("select") ? "select-object" : program;
    if (name.equals("sort") && powershell) {
      return passesRows("sort-object", arguments, false) && passesRows("sort", arguments, false);
    }
    if (CMDLETS.containsKey(name)) {
      return hasOnlyParameters(arguments, CMDLETS.get(name));
    }
    final Filter filter = ROW_FILTERS.get(name);
    if (filter == null) {
      return false;
    }
    final List<String> words =
        filter == HEAD_TAIL
            ? arguments.stream()
                .map(word -> LINE_COUNT.matcher(word).matches() ? "-n" + word.substring(1) : word)
                .toList()
            : arguments;
    return Options.parse(words, filter.letters(), filter.words())
        .filter(options -> options.operands().isEmpty())
        .isPresent();
  }

  private static boolean hasOnlyParameters(final List<String> arguments, final Cmdlet cmdlet) {
    int i = 0;
    while (i < arguments.size()) {
      final String argument = arguments.get(i).toLowerCase(Locale.ROOT);
      final int colon = argument.indexOf(':');
      final String word = colon < 0 ? argument : argument.substring(0, colon);
      final String name = word.startsWith("-") ? word.substring(1) : "";
      final Set<String> found = new HashSet<>(cmdlet.switches());
      found.addAll(cmdlet.valued());
      if (found.contains(name)) {
        found.retainAll(Set.of(name));
      } else {
        found.removeIf(known -> name.isEmpty() || !known.startsWith(name));
      }
      if (found.size() != 1) {
        return false;
      }
      final boolean valueFollows =
          colon < 0 ? cmdlet.valued().containsAll(found) : colon + 1 == argument.length();
      i += valueFollows ? 2 : 1;
    }
    return i == arguments.size();
  }
}
