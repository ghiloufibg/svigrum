// Ported from Headroom 0.46.0: crates/headroom-core/src/transforms/tag_protector.rs
// Copyright 2025 Headroom Contributors. Licensed under the Apache License, Version 2.0.
package io.github.ghiloufibg.svigrum.transforms;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * Replaces the parts of a text inside tags that are not HTML by placeholders. Agents wrap their
 * instructions in such tags, so these parts must stay as they are.
 */
record ProtectedTags(String text, Map<String, String> originals) {
  private static final Set<String> HTML =
      Set.of(
          ("html base head link meta style title body address article aside footer h1 h2 h3 h4 h5"
                  + " h6 header hgroup main nav section search blockquote dd div dl dt figcaption"
                  + " figure hr li menu ol p pre ul a abbr b bdi bdo br cite code data dfn em i"
                  + " kbd mark q rp rt ruby s samp small span strong sub sup time u var wbr area"
                  + " audio img map track video embed iframe object param picture portal source"
                  + " svg math canvas noscript script del ins caption col colgroup table tbody td"
                  + " tfoot th thead tr button datalist fieldset form input label legend meter"
                  + " optgroup option output progress select textarea details dialog summary slot"
                  + " template")
              .split(" "));
  private static final String PLACEHOLDER = "{{HEADROOM_TAG_";
  private static final String PLACEHOLDER_END = "}}";
  private static final int MAX_SALT = 16;

  static ProtectedTags of(final String text) {
    final Map<Integer, Integer> spans = text.indexOf('<') < 0 ? Map.of() : spans(text);
    if (spans.isEmpty()) {
      return new ProtectedTags(text, Map.of());
    }
    final String prefix = prefix(text);
    final Map<String, String> originals = new HashMap<>();
    final StringBuilder out = new StringBuilder();
    int copied = 0;
    for (final Map.Entry<Integer, Integer> span : spans.entrySet()) {
      final String placeholder = prefix + originals.size() + PLACEHOLDER_END;
      originals.put(placeholder, text.substring(span.getKey(), span.getValue()));
      out.append(text, copied, span.getKey()).append(placeholder);
      copied = span.getValue();
    }
    return new ProtectedTags(out.append(text.substring(copied)).toString(), originals);
  }

  /** Puts the protected parts back into a text that was made from {@link #text}. */
  String restore(final String changed) {
    if (originals.isEmpty()) {
      return changed;
    }
    final int longest = originals.keySet().stream().mapToInt(String::length).max().orElse(0);
    final StringBuilder out = new StringBuilder();
    int copied = 0;
    int start = changed.indexOf("{{");
    while (start >= 0) {
      final int close = changed.indexOf(PLACEHOLDER_END, start + 2);
      final int end = close + PLACEHOLDER_END.length();
      final String original =
          close < 0 || end - start > longest ? null : originals.get(changed.substring(start, end));
      if (original != null) {
        out.append(changed, copied, start).append(original);
        copied = end;
      }
      start = changed.indexOf("{{", original == null ? start + 1 : end);
    }
    return out.append(changed.substring(copied)).toString();
  }

  private static String prefix(final String text) {
    String prefix = PLACEHOLDER;
    for (int salt = 0; text.contains(prefix); salt++) {
      prefix = PLACEHOLDER + (salt < MAX_SALT ? salt + "_" : "FALLBACK_a4f1c7e2_");
      if (salt >= MAX_SALT) {
        break;
      }
    }
    return prefix;
  }

  private record OpenTag(String name, int start) {}

  /** Where each outermost element starts and ends. */
  private static Map<Integer, Integer> spans(final String text) {
    final TreeMap<Integer, Integer> spans = new TreeMap<>();
    final Deque<OpenTag> open = new ArrayDeque<>();
    final Map<String, Integer> openNames = new HashMap<>();
    final TagEnds tagEnds = new TagEnds(text);
    int i = text.indexOf('<');
    while (i >= 0) {
      final boolean closing = text.startsWith("/", i + 1);
      final int nameStart = i + (closing ? 2 : 1);
      final int nameEnd = nameEnd(text, nameStart);
      final int end =
          nameEnd == nameStart ? -1 : closing ? closingEnd(text, nameEnd) : tagEnds.from(nameEnd);
      if (end < 0) {
        i = text.indexOf('<', i + 1);
        continue;
      }
      final String name = text.substring(nameStart, nameEnd).toLowerCase(Locale.ROOT);
      if (!HTML.contains(name)) {
        if (closing) {
          if (openNames.getOrDefault(name, 0) > 0) {
            final int start = close(open, openNames, name);
            spans.tailMap(start, true).clear();
            spans.put(start, end);
          }
        } else if (text.charAt(end - 2) == '/') {
          spans.put(i, end);
        } else {
          openNames.merge(name, 1, Integer::sum);
          open.push(new OpenTag(name, i));
        }
      }
      i = text.indexOf('<', end);
    }
    return spans;
  }

  private static int close(
      final Deque<OpenTag> open, final Map<String, Integer> openNames, final String name) {
    while (true) {
      final OpenTag tag = open.pop();
      openNames.merge(tag.name(), -1, Integer::sum);
      if (tag.name().equals(name)) {
        return tag.start();
      }
    }
  }

  private static int nameEnd(final String text, final int start) {
    int end = start;
    while (end < text.length() && isNameCharacter(text.charAt(end), end == start)) {
      end++;
    }
    return end;
  }

  private static boolean isNameCharacter(final char c, final boolean first) {
    return (c >= 'a' && c <= 'z')
        || (c >= 'A' && c <= 'Z')
        || c == '_'
        || (!first && ((c >= '0' && c <= '9') || c == '-' || c == '.' || c == ':'));
  }

  private static int closingEnd(final String text, final int nameEnd) {
    int end = nameEnd;
    while (end < text.length() && " \t\n\f\r".indexOf(text.charAt(end)) >= 0) {
      end++;
    }
    return text.startsWith(">", end) ? end + 1 : -1;
  }

  /** Finds the end of tags whose attributes may hold {@code >} in quotes, reading each once. */
  private static final class TagEnds {
    private static final int UNKNOWN = -2;

    private final String text;
    private int[] ends = {};

    TagEnds(final String text) {
      this.text = text;
    }

    int from(final int start) {
      if (ends.length == 0) {
        ends = new int[text.length()];
        Arrays.fill(ends, UNKNOWN);
      }
      final List<Integer> quotes = new ArrayList<>();
      int end = UNKNOWN;
      int i = start;
      while (end == UNKNOWN) {
        while (i < text.length() && ">\"'".indexOf(text.charAt(i)) < 0) {
          i++;
        }
        if (i == text.length()) {
          end = -1;
        } else if (ends[i] != UNKNOWN) {
          end = ends[i];
        } else if (text.charAt(i) == '>') {
          end = i + 1;
        } else {
          quotes.add(i);
          final int close = text.indexOf(text.charAt(i), i + 1);
          if (close < 0) {
            end = -1;
          }
          i = close + 1;
        }
      }
      for (final int quote : quotes) {
        ends[quote] = end;
      }
      return end;
    }
  }
}
