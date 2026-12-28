package io.github.ghiloufibg.svigrum.transforms;

import io.github.ghiloufibg.svigrum.core.json.Json;
import java.math.BigInteger;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Reads TOML 1.0 documents as JSON, with dates and times as ISO 8601 strings. */
final class Toml {
  private static final int MAX_DEPTH = 200;
  private static final int MAX_ESCAPE = 8;
  private static final String BLANKS = " \t";
  private static final String BLANKS_AND_LINES = " \t\n";
  private static final String TIME =
      "([01][0-9]|2[0-3]):([0-5][0-9]):([0-5][0-9])(?:\\.([0-9]{1,6})[0-9]*)?";
  private static final Pattern LOCAL_TIME = Pattern.compile(TIME);
  private static final Pattern DATE_TIME =
      Pattern.compile(
          "([0-9]{4})-(0[1-9]|1[0-2])-(0[1-9]|[12][0-9]|3[01])(?:[Tt ]"
              + TIME
              + "(?:([Zz])|([+-](?:[01][0-9]|2[0-3]):[0-5][0-9]))?)?");
  private static final Pattern NUMBER =
      Pattern.compile(
          "0(?:x([0-9A-Fa-f](?:_?[0-9A-Fa-f])*)|b([01](?:_?[01])*)|o([0-7](?:_?[0-7])*))"
              + "|[+-]?(?:0|[1-9](?:_?[0-9])*)"
              + "((?:\\.[0-9](?:_?[0-9])*)?(?:[eE][+-]?[0-9](?:_?[0-9])*)?)");
  private static final Pattern SPECIAL_NUMBER = Pattern.compile("([+-]?)(inf|nan)");

  private static final class InvalidException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    InvalidException() {
      super("Invalid TOML", null, false, false);
    }
  }

  private final String source;
  private int position;

  private Toml(final String source) {
    this.source = source;
  }

  static Optional<Json.Obj> read(final String text) {
    try {
      return Optional.of(object(new Toml(text.replace("\r\n", "\n")).document()));
    } catch (final InvalidException e) {
      return Optional.empty();
    }
  }

  private static Json.Obj object(final Table table) {
    final Map<String, Json> members = new LinkedHashMap<>();
    table.values.forEach((name, value) -> members.put(name, json(value)));
    return new Json.Obj(members);
  }

  private static Json json(final Object value) {
    return switch (value) {
      case final Table table -> object(table);
      case final Json json -> json;
      case final List<?> items -> new Json.Arr(items.stream().map(Toml::json).toList());
      default -> throw new IllegalStateException();
    };
  }

  private static final class Table {
    private final Map<String, Object> values = new LinkedHashMap<>();

    /** The table under a key, entering the last table of a list of tables. */
    Table nested(final List<String> key, final boolean entersLists) {
      Table table = this;
      for (final String part : key) {
        final Object next = table.values.computeIfAbsent(part, name -> new Table());
        table =
            switch (next) {
              case final Table found -> found;
              case final List<?> items
                  when entersLists
                      && !items.isEmpty()
                      && items.getLast() instanceof final Table last ->
                  last;
              default -> throw new InvalidException();
            };
      }
      return table;
    }

    void put(final String name, final Object value) {
      if (values.putIfAbsent(name, value) != null) {
        throw new InvalidException();
      }
    }

    @SuppressWarnings("unchecked")
    void append(final String name) {
      final Object list = values.computeIfAbsent(name, key -> new ArrayList<Object>());
      if (!(list instanceof List<?>)) {
        throw new InvalidException();
      }
      ((List<Object>) list).add(new Table());
    }
  }

  /** What may no longer be changed: values given inline, and tables that had their header. */
  private static final class Marks {
    private final Map<String, Marks> nested = new HashMap<>();
    private boolean declared;
    private boolean frozen;

    private Marks at(final List<String> key) {
      Marks marks = this;
      for (final String part : key) {
        marks = marks.nested.computeIfAbsent(part, name -> new Marks());
      }
      return marks;
    }

    void declare(final List<String> key) {
      at(key).declared = true;
    }

    void freeze(final List<String> key) {
      at(key).frozen = true;
    }

    void forget(final List<String> key) {
      at(key.subList(0, key.size() - 1)).nested.remove(key.getLast());
    }

    boolean isDeclared(final List<String> key) {
      Marks marks = this;
      for (final String part : key) {
        marks = marks.nested.get(part);
        if (marks == null) {
          return false;
        }
      }
      return marks.declared;
    }

    boolean isFrozen(final List<String> key) {
      Marks marks = this;
      for (final String part : key) {
        marks = marks.nested.get(part);
        if (marks == null) {
          return false;
        }
        if (marks.frozen) {
          return true;
        }
      }
      return false;
    }
  }

  private Table document() {
    final Table root = new Table();
    final Marks marks = new Marks();
    final Set<List<String>> pending = new HashSet<>();
    List<String> header = List.of();
    while (true) {
      skip(BLANKS);
      if (position == source.length()) {
        return root;
      }
      if (accept("\n")) {
        continue;
      }
      if (startsKey()) {
        entry(root, marks, pending, header);
        skip(BLANKS);
      } else if (peek() == '[') {
        pending.forEach(marks::declare);
        pending.clear();
        header = accept("[[") ? listHeader(root, marks) : tableHeader(root, marks);
        skip(BLANKS);
      } else if (peek() != '#') {
        throw new InvalidException();
      }
      skipComment();
      if (position < source.length()) {
        expect("\n");
      }
    }
  }

  private List<String> tableHeader(final Table root, final Marks marks) {
    position++;
    skip(BLANKS);
    final List<String> key = key();
    if (marks.isDeclared(key) || marks.isFrozen(key)) {
      throw new InvalidException();
    }
    marks.declare(key);
    root.nested(key, true);
    expect("]");
    return key;
  }

  private List<String> listHeader(final Table root, final Marks marks) {
    skip(BLANKS);
    final List<String> key = key();
    if (marks.isFrozen(key)) {
      throw new InvalidException();
    }
    marks.forget(key);
    marks.declare(key);
    root.nested(key.subList(0, key.size() - 1), true).append(key.getLast());
    expect("]]");
    return key;
  }

  private void entry(
      final Table root,
      final Marks marks,
      final Set<List<String>> pending,
      final List<String> header) {
    final List<String> key = key();
    expect("=");
    skip(BLANKS);
    final Object value = value(0);
    for (int i = 1; i < key.size(); i++) {
      final List<String> parent = join(header, key.subList(0, i));
      if (marks.isDeclared(parent)) {
        throw new InvalidException();
      }
      pending.add(parent);
    }
    final List<String> parent = join(header, key.subList(0, key.size() - 1));
    if (marks.isFrozen(parent)) {
      throw new InvalidException();
    }
    root.nested(parent, true).put(key.getLast(), value);
    if (isContainer(value)) {
      marks.freeze(join(header, key));
    }
  }

  private static boolean isContainer(final Object value) {
    return value instanceof Table || value instanceof List<?>;
  }

  private static List<String> join(final List<String> start, final List<String> end) {
    final List<String> joined = new ArrayList<>(start);
    joined.addAll(end);
    return joined;
  }

  private char peek() {
    if (position >= source.length()) {
      throw new InvalidException();
    }
    return source.charAt(position);
  }

  private boolean accept(final String wanted) {
    if (source.startsWith(wanted, position)) {
      position += wanted.length();
      return true;
    }
    return false;
  }

  private void expect(final String wanted) {
    if (!accept(wanted)) {
      throw new InvalidException();
    }
  }

  private void skip(final String characters) {
    while (position < source.length() && characters.indexOf(source.charAt(position)) >= 0) {
      position++;
    }
  }

  private void skipComment() {
    if (position < source.length() && source.charAt(position) == '#') {
      while (position < source.length() && source.charAt(position) != '\n') {
        checkCharacter(source.charAt(position++), false);
      }
    }
  }

  private static void checkCharacter(final char c, final boolean multiline) {
    if ((c < ' ' && c != '\t' && !(multiline && c == '\n')) || c == 0x7F) {
      throw new InvalidException();
    }
  }

  private void skipBetweenItems() {
    int before;
    do {
      before = position;
      skip(BLANKS_AND_LINES);
      skipComment();
    } while (position != before);
  }

  private boolean startsKey() {
    final char c = peek();
    return isBare(c) || c == '"' || c == '\'';
  }

  private static boolean isBare(final char c) {
    return (c >= 'a' && c <= 'z')
        || (c >= 'A' && c <= 'Z')
        || (c >= '0' && c <= '9')
        || c == '-'
        || c == '_';
  }

  private List<String> key() {
    final List<String> key = new ArrayList<>();
    do {
      skip(BLANKS);
      key.add(keyPart());
      skip(BLANKS);
    } while (accept("."));
    return key;
  }

  private String keyPart() {
    if (accept("'")) {
      return literalString();
    }
    if (accept("\"")) {
      return basicString(false);
    }
    final int start = position;
    while (position < source.length() && isBare(source.charAt(position))) {
      position++;
    }
    if (position == start) {
      throw new InvalidException();
    }
    return source.substring(start, position);
  }

  private Object value(final int depth) {
    if (depth > MAX_DEPTH) {
      throw new InvalidException();
    }
    return switch (peek()) {
      case '"' -> Json.of(accept("\"\"\"") ? multilineBasicString() : oneLineBasicString());
      case '\'' -> Json.of(accept("'''") ? multilineLiteralString() : oneLineLiteralString());
      case '[' -> array(depth);
      case '{' -> inlineTable(depth);
      default -> scalar();
    };
  }

  private Json scalar() {
    if (accept("true")) {
      return new Json.Bool(true);
    }
    if (accept("false")) {
      return new Json.Bool(false);
    }
    final Matcher date = DATE_TIME.matcher(source).region(position, source.length());
    if (date.lookingAt()) {
      position = date.end();
      return Json.of(dateTime(date));
    }
    final Matcher time = LOCAL_TIME.matcher(source).region(position, source.length());
    if (time.lookingAt()) {
      position = time.end();
      return Json.of(time(time, 1));
    }
    final Matcher number = NUMBER.matcher(source).region(position, source.length());
    if (number.lookingAt()) {
      position = number.end();
      return new Json.Num(number(number));
    }
    final Matcher special = SPECIAL_NUMBER.matcher(source).region(position, source.length());
    if (special.lookingAt()) {
      position = special.end();
      final String sign = special.group(1).equals("-") ? "-" : "";
      return new Json.Num(special.group(2).equals("nan") ? "NaN" : sign + "Infinity");
    }
    throw new InvalidException();
  }

  private static String number(final Matcher matcher) {
    final int[] radix = {0, 16, 2, 8};
    for (int group = 1; group < radix.length; group++) {
      if (matcher.group(group) != null) {
        return new BigInteger(matcher.group(group).replace("_", ""), radix[group]).toString();
      }
    }
    final String text = matcher.group().replace("_", "");
    return matcher.group(4).isEmpty()
        ? new BigInteger(text).toString()
        : PythonNumber.repr(Double.parseDouble(text));
  }

  private static String dateTime(final Matcher matcher) {
    final String date;
    try {
      date =
          LocalDate.of(
                  Integer.parseInt(matcher.group(1)),
                  Integer.parseInt(matcher.group(2)),
                  Integer.parseInt(matcher.group(3)))
              .toString();
    } catch (final DateTimeException e) {
      throw new InvalidException();
    }
    if (matcher.group(1).equals("0000")) {
      throw new InvalidException();
    }
    if (matcher.group(4) == null) {
      return date;
    }
    final String offset = matcher.group(9);
    final boolean utc = matcher.group(8) != null || "-00:00".equals(offset);
    return date + "T" + time(matcher, 4) + (utc ? "+00:00" : offset == null ? "" : offset);
  }

  private static String time(final Matcher matcher, final int group) {
    final String fraction = matcher.group(group + 3);
    final String micros = fraction == null ? "" : (fraction + "00000").substring(0, 6);
    return matcher.group(group)
        + ":"
        + matcher.group(group + 1)
        + ":"
        + matcher.group(group + 2)
        + (micros.isEmpty() || micros.equals("000000") ? "" : "." + micros);
  }

  private List<Object> array(final int depth) {
    position++;
    final List<Object> items = new ArrayList<>();
    skipBetweenItems();
    while (!accept("]")) {
      items.add(value(depth + 1));
      skipBetweenItems();
      if (accept("]")) {
        return items;
      }
      expect(",");
      skipBetweenItems();
    }
    return items;
  }

  private Table inlineTable(final int depth) {
    position++;
    final Table table = new Table();
    final Marks marks = new Marks();
    skip(BLANKS);
    if (accept("}")) {
      return table;
    }
    while (true) {
      final List<String> key = key();
      expect("=");
      skip(BLANKS);
      final Object value = value(depth + 1);
      if (marks.isFrozen(key)) {
        throw new InvalidException();
      }
      table.nested(key.subList(0, key.size() - 1), false).put(key.getLast(), value);
      skip(BLANKS);
      if (accept("}")) {
        return table;
      }
      expect(",");
      if (isContainer(value)) {
        marks.freeze(key);
      }
      skip(BLANKS);
    }
  }

  private String oneLineLiteralString() {
    position++;
    return literalString();
  }

  private String literalString() {
    final int start = position;
    while (peek() != '\'') {
      checkCharacter(source.charAt(position++), false);
    }
    return source.substring(start, position++);
  }

  private String multilineLiteralString() {
    accept("\n");
    final int start = position;
    while (!source.startsWith("'''", position)) {
      checkCharacter(peek(), true);
      position++;
    }
    final String text = source.substring(start, position);
    position += 3;
    return text + closingQuotes("'");
  }

  /** Up to two quotes may stand right before the three that end a string. */
  private String closingQuotes(final String quote) {
    return accept(quote) ? accept(quote) ? quote + quote : quote : "";
  }

  private String oneLineBasicString() {
    position++;
    return basicString(false);
  }

  private String multilineBasicString() {
    accept("\n");
    return basicString(true) + closingQuotes("\"");
  }

  private String basicString(final boolean multiline) {
    final StringBuilder text = new StringBuilder();
    while (!accept(multiline ? "\"\"\"" : "\"")) {
      final char c = peek();
      position++;
      if (c == '\\') {
        escape(text, multiline);
      } else {
        checkCharacter(c, multiline);
        text.append(c);
      }
    }
    return text.toString();
  }

  private void escape(final StringBuilder text, final boolean multiline) {
    final char c = peek();
    if (multiline && BLANKS_AND_LINES.indexOf(c) >= 0) {
      skip(BLANKS);
      if (position < source.length()) {
        expect("\n");
      }
      skip(BLANKS_AND_LINES);
      return;
    }
    position++;
    switch (c) {
      case 'b' -> text.append('\b');
      case 't' -> text.append('\t');
      case 'n' -> text.append('\n');
      case 'f' -> text.append('\f');
      case 'r' -> text.append('\r');
      case '"', '\\' -> text.append(c);
      case 'u' -> text.appendCodePoint(unicode(MAX_ESCAPE / 2));
      case 'U' -> text.appendCodePoint(unicode(MAX_ESCAPE));
      default -> throw new InvalidException();
    }
  }

  private int unicode(final int digits) {
    long value = 0;
    for (int i = 0; i < digits; i++) {
      final char c = peek();
      final int digit = c < 0x80 ? Character.digit(c, 16) : -1;
      if (digit < 0) {
        throw new InvalidException();
      }
      value = value * 16 + digit;
      position++;
    }
    if (value > Character.MAX_CODE_POINT
        || (value >= Character.MIN_SURROGATE && value <= Character.MAX_SURROGATE)) {
      throw new InvalidException();
    }
    return (int) value;
  }
}
