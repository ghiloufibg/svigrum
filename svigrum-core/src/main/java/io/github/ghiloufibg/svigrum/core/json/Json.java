package io.github.ghiloufibg.svigrum.core.json;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** An immutable JSON value. Numbers keep their source text, so rewriting never changes them. */
public sealed interface Json {

  record Obj(Map<String, Json> members) implements Json {
    public Obj {
      members = Collections.unmodifiableMap(new LinkedHashMap<>(members));
    }

    public Json get(final String name) {
      return members.get(name);
    }

    /** The text of a string member, or {@code null} when it is absent or not a string. */
    public String text(final String name) {
      return members.get(name) instanceof Str(final String value) ? value : null;
    }

    public boolean isTrue(final String name) {
      return members.get(name) instanceof Bool(final boolean value) && value;
    }

    public List<Json> list(final String name) {
      return members.get(name) instanceof Arr(final List<Json> items) ? items : List.of();
    }

    public Obj with(final String name, final Json value) {
      final Map<String, Json> copy = new LinkedHashMap<>(members);
      copy.put(name, value);
      return new Obj(copy);
    }

    public Obj without(final String name) {
      final Map<String, Json> copy = new LinkedHashMap<>(members);
      copy.remove(name);
      return new Obj(copy);
    }
  }

  record Arr(List<Json> items) implements Json {
    public Arr {
      items = List.copyOf(items);
    }

    public Arr plus(final Json item) {
      final List<Json> copy = new ArrayList<>(items);
      copy.add(item);
      return new Arr(copy);
    }
  }

  record Str(String value) implements Json {}

  record Num(String source) implements Json {
    public boolean isInteger() {
      return source.chars().allMatch(c -> c == '-' || Character.isDigit(c));
    }

    public double asDouble() {
      return Double.parseDouble(source);
    }
  }

  record Bool(boolean value) implements Json {}

  record Null() implements Json {}

  Null NULL = new Null();

  static Str of(final String value) {
    return new Str(value);
  }

  static Num of(final long value) {
    return new Num(Long.toString(value));
  }

  static Bool of(final boolean value) {
    return new Bool(value);
  }

  static Arr array(final Json... items) {
    return new Arr(List.of(items));
  }

  /** Builds an object from alternating names and values. */
  static Obj object(final Object... namesAndValues) {
    final Map<String, Json> members = new LinkedHashMap<>();
    for (int i = 0; i < namesAndValues.length; i += 2) {
      members.put((String) namesAndValues[i], (Json) namesAndValues[i + 1]);
    }
    return new Obj(members);
  }
}
