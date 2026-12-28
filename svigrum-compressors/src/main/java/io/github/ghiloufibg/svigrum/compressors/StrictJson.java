package io.github.ghiloufibg.svigrum.compressors;

import io.github.ghiloufibg.svigrum.core.SvigrumWireFormatException;
import io.github.ghiloufibg.svigrum.core.json.Json;
import io.github.ghiloufibg.svigrum.core.json.JsonReader;
import io.github.ghiloufibg.svigrum.core.json.JsonWriter;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.regex.Pattern;

/** JSON as the reference's parser accepts and rewrites it. */
final class StrictJson {
  private static final int MAX_DEPTH = 127;
  private static final int KEY_BYTES = 6;
  private static final Pattern EXPONENT = Pattern.compile("[eE](?=(\\d)?)");

  private StrictJson() {}

  static Optional<Json> parse(final String text) {
    final Json value;
    try {
      value = JsonReader.read(text);
    } catch (final SvigrumWireFormatException e) {
      return Optional.empty();
    }
    return isAccepted(value, 0) ? Optional.of(withPlainExponents(value)) : Optional.empty();
  }

  /** Parses objects that follow each other without commas, as search tools print them. */
  static Optional<Json> parseSequence(final String text) {
    if (!Text.trimStart(text).startsWith("{")) {
      return Optional.empty();
    }
    final Json items;
    try {
      items = new Json.Arr(JsonReader.readSequence(text));
    } catch (final SvigrumWireFormatException e) {
      return Optional.empty();
    }
    return items instanceof Json.Arr(final List<Json> values)
            && values.size() > 1
            && values.stream().allMatch(Json.Obj.class::isInstance)
            && isAccepted(items, 0)
        ? Optional.of(withPlainExponents(items))
        : Optional.empty();
  }

  /** Parses a text that holds an object or an array, and nothing else. */
  static Optional<Json> parseContainer(final String text) {
    final String start = Text.trimStart(text);
    return start.startsWith("{") || start.startsWith("[") ? parse(text) : Optional.empty();
  }

  static String write(final Json value) {
    return JsonWriter.COMPACT.write(value);
  }

  /** A text that is the same for objects that differ only in the order of their members. */
  static String canonical(final Json value) {
    return JsonWriter.ASCII.write(sorted(value));
  }

  /** The key under which a left-out part of a document can be retrieved. */
  static String retrievalKey(final String original) {
    try {
      final byte[] digest =
          MessageDigest.getInstance("SHA-256").digest(original.getBytes(StandardCharsets.UTF_8));
      return HexFormat.of().formatHex(digest, 0, KEY_BYTES);
    } catch (final NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  private static boolean isAccepted(final Json value, final int depth) {
    return switch (value) {
      case Json.Str(final String text) -> isValidUnicode(text);
      case Json.Arr(final List<Json> items) ->
          depth < MAX_DEPTH && items.stream().allMatch(item -> isAccepted(item, depth + 1));
      case final Json.Obj object ->
          depth < MAX_DEPTH
              && object.members().entrySet().stream()
                  .allMatch(
                      member ->
                          isValidUnicode(member.getKey())
                              && isAccepted(member.getValue(), depth + 1));
      default -> true;
    };
  }

  private static boolean isValidUnicode(final String text) {
    for (int i = 0; i < text.length(); i++) {
      if (Character.isSurrogate(text.charAt(i))) {
        if (i + 1 == text.length()
            || !Character.isSurrogatePair(text.charAt(i), text.charAt(++i))) {
          return false;
        }
      }
    }
    return true;
  }

  private static Json withPlainExponents(final Json value) {
    return hasExponent(value) ? rewriteExponents(value) : value;
  }

  private static boolean hasExponent(final Json value) {
    return switch (value) {
      case Json.Num(final String source) -> source.indexOf('e') >= 0 || source.indexOf('E') >= 0;
      case Json.Arr(final List<Json> items) -> items.stream().anyMatch(StrictJson::hasExponent);
      case final Json.Obj object ->
          object.members().values().stream().anyMatch(StrictJson::hasExponent);
      default -> false;
    };
  }

  private static Json rewriteExponents(final Json value) {
    return switch (value) {
      case Json.Num(final String source) ->
          new Json.Num(EXPONENT.matcher(source).replaceAll(e -> e.group(1) == null ? "e" : "e+"));
      case Json.Arr(final List<Json> items) ->
          new Json.Arr(items.stream().map(StrictJson::rewriteExponents).toList());
      case final Json.Obj object -> {
        final Map<String, Json> members = new LinkedHashMap<>();
        object.members().forEach((name, member) -> members.put(name, rewriteExponents(member)));
        yield new Json.Obj(members);
      }
      default -> value;
    };
  }

  private static Json sorted(final Json value) {
    return switch (value) {
      case Json.Arr(final List<Json> items) ->
          new Json.Arr(items.stream().map(StrictJson::sorted).toList());
      case final Json.Obj object -> {
        final Map<String, Json> members = new TreeMap<>(Text.BY_CODE_POINT);
        object.members().forEach((name, member) -> members.put(name, sorted(member)));
        yield new Json.Obj(members);
      }
      default -> value;
    };
  }
}
