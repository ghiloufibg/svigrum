// Ported from Headroom 0.46.0: crates/headroom-core/src/transforms/smart_crusher/anchors.rs
// Copyright 2025 Headroom Contributors. Licensed under the Apache License, Version 2.0.
package io.github.ghiloufibg.svigrum.compressors;

import io.github.ghiloufibg.svigrum.core.json.Json;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/** The ids, host names, addresses and quoted words of a question. */
final class QueryTerms {
  private static final Pattern NAME =
      pattern("\\b[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}\\b");
  private static final Pattern NUMBER = pattern("\\b\\d{4,}\\b");
  private static final Pattern HOST =
      pattern("\\b[a-zA-Z0-9][-a-zA-Z0-9]*+\\.[a-zA-Z0-9][-a-zA-Z0-9]*(?:\\.[a-zA-Z]{2,})?\\b");
  private static final Pattern QUOTED = pattern("['\"]([^'\"]{1,50})['\"]");
  private static final Pattern EMAIL =
      pattern("\\b[A-Za-z0-9._%+-]++@[A-Za-z0-9.-]+\\.[A-Z|a-z]{2,}\\b");
  private static final Set<String> NOT_HOSTS = Set.of("e.g", "i.e");

  private final Set<String> terms = new HashSet<>();

  QueryTerms(final String query) {
    add(NAME, query);
    add(NUMBER, query);
    add(HOST, query);
    terms.removeAll(NOT_HOSTS);
    final Matcher quoted = QUOTED.matcher(query);
    while (quoted.find()) {
      if (Text.byteLength(Text.trim(quoted.group(1))) >= 2) {
        terms.add(quoted.group(1).toLowerCase(Locale.ROOT));
      }
    }
    if (query.indexOf('@') >= 0) {
      add(EMAIL, query);
    }
  }

  private static Pattern pattern(final String regex) {
    return Pattern.compile(regex, Pattern.UNICODE_CHARACTER_CLASS);
  }

  private void add(final Pattern pattern, final String query) {
    final Matcher matcher = pattern.matcher(query);
    while (matcher.find()) {
      terms.add(matcher.group().toLowerCase(Locale.ROOT));
    }
  }

  boolean isIn(final Json item) {
    if (terms.isEmpty()) {
      return false;
    }
    final String text = pythonText(item).toLowerCase(Locale.ROOT);
    return terms.stream().anyMatch(text::contains);
  }

  private static String pythonText(final Json value) {
    return switch (value) {
      case Json.Null() -> "None";
      case Json.Bool(final boolean flag) -> flag ? "True" : "False";
      case Json.Num(final String source) -> source;
      case Json.Str(final String text) -> "'" + text + "'";
      case Json.Arr(final List<Json> items) ->
          items.stream().map(QueryTerms::pythonText).collect(Collectors.joining(", ", "[", "]"));
      case Json.Obj(final Map<String, Json> members) ->
          members.entrySet().stream()
              .map(member -> "'" + member.getKey() + "': " + pythonText(member.getValue()))
              .collect(Collectors.joining(", ", "{", "}"));
    };
  }
}
