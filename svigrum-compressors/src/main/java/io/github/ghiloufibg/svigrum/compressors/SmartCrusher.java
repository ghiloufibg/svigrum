// Ported from Headroom 0.46.0:
// crates/headroom-core/src/transforms/smart_crusher/{crusher,crushers,classifier}.rs
// Copyright 2025 Headroom Contributors. Licensed under the Apache License, Version 2.0.
package io.github.ghiloufibg.svigrum.compressors;

import io.github.ghiloufibg.svigrum.core.json.Json;
import io.github.ghiloufibg.svigrum.core.json.JsonReader;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.SortedSet;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

/**
 * Compresses a JSON document. Arrays of similar objects become tables; when that does not save
 * enough, only the most telling items stay. Everything left out can be retrieved by its marker.
 */
public final class SmartCrusher {
  private static final int MAX_DEPTH = 50;
  private static final int SMALLEST_ARRAY = 5;
  private static final int SMALLEST_SAMPLED = 9;
  private static final int MIN_ITEMS = 3;
  private static final int MAX_ITEMS = 15;
  private static final double START_SHARE = 0.3;
  private static final double END_SHARE = 0.15;
  private static final int WINDOW = 5;
  private static final double MIN_TABLE_SAVINGS = 0.15;
  private static final int MAX_LEFT_OUT = 1000;
  private static final Pattern REFERENCE = Pattern.compile("(?:<<ccr:|\"_ccr\":\")([0-9a-fA-F]+)");

  private final boolean withMarker;
  private final boolean lossless;

  /**
   * @param withMarker whether left-out content is replaced by a marker
   * @param lossless whether only rewrites that need no marker are allowed
   */
  public SmartCrusher(final boolean withMarker, final boolean lossless) {
    this.withMarker = withMarker;
    this.lossless = lossless;
  }

  /**
   * @param query the question the document should answer
   * @param bias how many items to keep, relative to the usual number
   */
  public Crushed crush(final String content, final String query, final double bias) {
    return StrictJson.parse(content)
        .or(() -> StrictJson.parseSequence(content))
        .flatMap(document -> crush(content, document, new Crush(query, bias)))
        .orElseGet(() -> Crushed.unchanged(content));
  }

  private static Optional<Crushed> crush(
      final String content, final Json document, final Crush crush) {
    final Json crushed = crush.value(document, 0);
    if (crushed.equals(document) || JsonReader.hasDuplicateNames(content)) {
      return Optional.empty();
    }
    final Set<String> references = references(crushed);
    final Map<String, String> originals = new HashMap<>(crush.originals);
    originals.keySet().retainAll(references);
    references.removeAll(originals.keySet());
    return references(document).containsAll(references)
        ? Optional.of(new Crushed(StrictJson.write(crushed), originals))
        : Optional.empty();
  }

  private static Set<String> references(final Json value) {
    final Set<String> references = new HashSet<>();
    addReferences(value, references);
    return references;
  }

  private static void addReferences(final Json value, final Set<String> references) {
    switch (value) {
      case Json.Str(final String text) -> addReferences(text, references);
      case Json.Arr(final List<Json> items) ->
          items.forEach(item -> addReferences(item, references));
      case Json.Obj(final Map<String, Json> members) ->
          members.forEach(
              (name, member) -> {
                addReferences(name, references);
                addReferences(member, references);
              });
      default -> {}
    }
  }

  private static void addReferences(final String text, final Set<String> references) {
    if (text.contains("ccr")) {
      final Matcher matcher = REFERENCE.matcher(text);
      while (matcher.find()) {
        references.add(matcher.group(1));
      }
    }
  }

  private enum Kind {
    OBJECT,
    STRING,
    NUMBER,
    BOOLEAN,
    ARRAY,
    NULL;

    static Kind of(final Json value) {
      return switch (value) {
        case Json.Obj _ -> OBJECT;
        case Json.Str _ -> STRING;
        case Json.Num _ -> NUMBER;
        case Json.Bool _ -> BOOLEAN;
        case Json.Arr _ -> ARRAY;
        case Json.Null() -> NULL;
      };
    }
  }

  /** One run over a document. */
  private final class Crush {
    private final String query;
    private final double bias;
    private final Map<String, String> originals = new HashMap<>();

    Crush(final String query, final double bias) {
      this.query = query;
      this.bias = bias;
    }

    Json value(final Json value, final int depth) {
      if (depth >= MAX_DEPTH) {
        return value;
      }
      return switch (value) {
        case Json.Arr(final List<Json> items) when items.size() >= SMALLEST_ARRAY ->
            array(items, depth);
        case Json.Arr(final List<Json> items) -> each(items, depth);
        case final Json.Obj object -> {
          final Map<String, Json> members = new LinkedHashMap<>();
          object.members().forEach((name, member) -> members.put(name, value(member, depth + 1)));
          yield new Json.Obj(members);
        }
        case Json.Str(final String text) -> string(text, depth);
        default -> value;
      };
    }

    private Json each(final List<Json> items, final int depth) {
      return new Json.Arr(items.stream().map(item -> value(item, depth + 1)).toList());
    }

    private Json array(final List<Json> items, final int depth) {
      final Set<Kind> kinds = items.stream().map(Kind::of).collect(Collectors.toSet());
      return switch (kinds.size() == 1 ? kinds.iterator().next() : null) {
        case OBJECT -> objects(items, depth);
        case STRING -> sampled(items, strings(items));
        case NUMBER -> sampled(items, numbers(items));
        case BOOLEAN, ARRAY, NULL -> each(items, depth);
        case null -> sampled(items, mixed(items));
      };
    }

    private Json objects(final List<Json> items, final int depth) {
      final List<Json.Obj> objects = TableBuilder.objects(items);
      final List<String> texts = objects.stream().map(StrictJson::write).toList();
      final int limit = AdaptiveSizer.optimalCount(texts, bias, MIN_ITEMS, MAX_ITEMS);
      if (items.size() <= limit) {
        return each(items, depth);
      }
      final Optional<Json> table = table(objects, texts).map(Json::of);
      if (table.isPresent()) {
        return table.get();
      }
      final List<Json> kept = new ArrayList<>(sample(objects, texts, limit));
      final int dropped = items.size() - kept.size();
      if (dropped > 0 && withMarker) {
        kept.add(
            Json.object(
                "_ccr_dropped",
                Json.of("<<ccr:" + store(items) + " " + dropped + "_rows_offloaded>>")));
      }
      return new Json.Arr(kept);
    }

    private Optional<String> table(final List<Json.Obj> items, final List<String> texts) {
      final Map<String, String> leftOut = new HashMap<>();
      final Table table = new TableBuilder(withMarker && !lossless, leftOut).build(items);
      final String written = TableWriter.write(table);
      final int length = texts.stream().mapToInt(Text::byteLength).sum() + texts.size() + 1;
      if (1 - (double) Text.byteLength(written) / length < MIN_TABLE_SAVINGS
          || leftOut.size() > MAX_LEFT_OUT
          || !TableReader.restores(written, items, leftOut)) {
        return Optional.empty();
      }
      originals.putAll(leftOut);
      return Optional.of(written);
    }

    private List<Json.Obj> sample(
        final List<Json.Obj> items, final List<String> texts, final int limit) {
      return lossless
          ? items
          : new ItemSampler(items, texts, query, limit)
              .sample()
              .map(kept -> kept.stream().map(items::get).toList())
              .orElse(items);
    }

    private Json sampled(final List<Json> items, final SortedSet<Integer> indexes) {
      final List<Json> kept = new ArrayList<>(indexes.stream().map(items::get).toList());
      final int dropped = items.size() - kept.size();
      if (dropped > 0 && withMarker) {
        kept.add(
            Json.of(
                "… "
                    + dropped
                    + " more items <<ccr:"
                    + store(items)
                    + " "
                    + dropped
                    + "_items_offloaded>>"));
      }
      return new Json.Arr(kept);
    }

    private String store(final List<Json> items) {
      final String original = StrictJson.write(new Json.Arr(items));
      final String key = StrictJson.retrievalKey(original);
      originals.put(key, original);
      return key;
    }

    private Json string(final String text, final int depth) {
      final Optional<Json> container = StrictJson.parseContainer(text);
      if (container.isPresent()) {
        final Json crushed = value(container.get(), depth + 1);
        if (crushed.equals(container.get()) || JsonReader.hasDuplicateNames(text)) {
          return Json.of(text);
        }
        return crushed instanceof Json.Str ? crushed : Json.of(StrictJson.write(crushed));
      }
      final CellContent content =
          withMarker && !lossless ? CellContent.of(text) : CellContent.PLAIN;
      if (content == CellContent.PLAIN) {
        return Json.of(text);
      }
      final String key = StrictJson.retrievalKey(text);
      originals.put(key, text);
      return Json.of(content.marker(key, text));
    }

    private SortedSet<Integer> strings(final List<Json> items) {
      final int size = items.size();
      if (size < SMALLEST_SAMPLED || lossless) {
        return all(size);
      }
      final List<String> texts = items.stream().map(item -> ((Json.Str) item).value()).toList();
      final Split split = split(texts);
      final SortedSet<Integer> errors = UnusualItems.errors(texts);
      final SortedSet<Integer> lengths =
          unusual(
              texts.stream()
                  .<Json>map(text -> Json.of(text.codePointCount(0, text.length())))
                  .toList());
      final SortedSet<Integer> kept = split.ends(size);
      kept.addAll(errors);
      kept.addAll(lengths);
      final Set<String> seen = kept.stream().map(texts::get).collect(Collectors.toSet());
      final int maximum = split.total() + errors.size() + lengths.size();
      final int step = step(size, split.total() - kept.size());
      for (int i = 0; i < size && kept.size() < maximum; i += step) {
        if (seen.add(texts.get(i))) {
          kept.add(i);
        }
      }
      return kept;
    }

    private SortedSet<Integer> numbers(final List<Json> items) {
      final int size = items.size();
      if (size < SMALLEST_SAMPLED || lossless || Statistics.numbers(items).isEmpty()) {
        return all(size);
      }
      final Split split = split(items.stream().map(StrictJson::write).toList());
      final SortedSet<Integer> unusual = unusual(items);
      final SortedSet<Integer> kept = split.ends(size);
      kept.addAll(unusual);
      kept.addAll(changes(items));
      final int maximum = split.total() + unusual.size();
      final int step = step(size, split.total() - kept.size());
      for (int i = 0; i < size && kept.size() < maximum; i += step) {
        kept.add(i);
      }
      return kept;
    }

    /** The distance between items that fill the free places, or past the end when none is free. */
    private static int step(final int size, final int free) {
      return free > 0 ? Math.max(1, (size - 1) / (free + 1)) : size;
    }

    private static SortedSet<Integer> changes(final List<Json> items) {
      final SortedSet<Integer> changes = new TreeSet<>();
      final double limit = Statistics.UNUSUAL * Statistics.deviation(Statistics.numbers(items));
      for (int i = WINDOW; i < items.size() - WINDOW && limit > 0; i++) {
        final List<Double> before = Statistics.numbers(items.subList(i - WINDOW, i));
        final List<Double> after = Statistics.numbers(items.subList(i, i + WINDOW));
        if (!before.isEmpty()
            && !after.isEmpty()
            && Math.abs(Statistics.mean(after) - Statistics.mean(before)) > limit) {
          changes.add(i);
        }
      }
      return changes;
    }

    private static SortedSet<Integer> unusual(final List<Json> items) {
      final List<Double> numbers = Statistics.numbers(items);
      final double mean = Statistics.mean(numbers);
      final double limit = Statistics.UNUSUAL * Statistics.deviation(numbers);
      final SortedSet<Integer> unusual = new TreeSet<>();
      for (int i = 0; i < items.size() && limit > 0; i++) {
        final var number = Statistics.number(items.get(i));
        if (number.isPresent() && Math.abs(number.getAsDouble() - mean) > limit) {
          unusual.add(i);
        }
      }
      return unusual;
    }

    /** Samples each kind of item on its own. */
    private SortedSet<Integer> mixed(final List<Json> items) {
      if (items.size() < SMALLEST_SAMPLED || lossless) {
        return all(items.size());
      }
      final Map<Kind, List<Integer>> groups =
          IntStream.range(0, items.size())
              .boxed()
              .collect(Collectors.groupingBy(i -> Kind.of(items.get(i))));
      final SortedSet<Integer> kept = new TreeSet<>();
      groups.forEach(
          (kind, indexes) -> {
            final List<Json> group = indexes.stream().map(items::get).toList();
            final Set<Integer> chosen =
                group.size() < SMALLEST_ARRAY
                    ? all(group.size())
                    : switch (kind) {
                      case OBJECT -> likeSampled(group);
                      case STRING -> withSameText(group, strings(group));
                      case NUMBER -> endsAndUnusual(group);
                      default -> all(group.size());
                    };
            chosen.forEach(i -> kept.add(indexes.get(i)));
          });
      return kept;
    }

    private Set<Integer> likeSampled(final List<Json> group) {
      final List<Json.Obj> objects = TableBuilder.objects(group);
      final List<String> texts = objects.stream().map(StrictJson::write).toList();
      final int limit = AdaptiveSizer.optimalCount(texts, bias, MIN_ITEMS, MAX_ITEMS);
      if (group.size() <= limit || table(objects, texts).isPresent()) {
        return all(group.size());
      }
      final Set<String> kept =
          sample(objects, texts, limit).stream()
              .map(StrictJson::canonical)
              .collect(Collectors.toSet());
      return IntStream.range(0, group.size())
          .filter(i -> kept.contains(StrictJson.canonical(group.get(i))))
          .boxed()
          .collect(Collectors.toSet());
    }

    private static Set<Integer> withSameText(
        final List<Json> group, final SortedSet<Integer> kept) {
      final Set<Json> texts = kept.stream().map(group::get).collect(Collectors.toSet());
      return IntStream.range(0, group.size())
          .filter(i -> texts.contains(group.get(i)))
          .boxed()
          .collect(Collectors.toSet());
    }

    private Set<Integer> endsAndUnusual(final List<Json> group) {
      final SortedSet<Integer> kept =
          split(group.stream().map(StrictJson::write).toList()).ends(group.size());
      kept.addAll(unusual(group));
      return kept;
    }

    private Split split(final List<String> texts) {
      final int total = AdaptiveSizer.optimalCount(texts, bias, MIN_ITEMS, MAX_ITEMS);
      final int start = Math.min(total, Math.max(1, (int) Math.rint(total * START_SHARE)));
      final int end = Math.min(total - start, Math.max(1, (int) Math.rint(total * END_SHARE)));
      return new Split(total, start, end);
    }

    private static SortedSet<Integer> all(final int size) {
      return IntStream.range(0, size).boxed().collect(Collectors.toCollection(TreeSet::new));
    }
  }

  /** How many items to keep in total, at the start and at the end. */
  private record Split(int total, int start, int end) {
    SortedSet<Integer> ends(final int size) {
      return IntStream.range(0, size)
          .filter(i -> i < start || i >= size - end)
          .boxed()
          .collect(Collectors.toCollection(TreeSet::new));
    }
  }
}
