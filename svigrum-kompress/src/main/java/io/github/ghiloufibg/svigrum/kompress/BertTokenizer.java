package io.github.ghiloufibg.svigrum.kompress;

import io.github.ghiloufibg.svigrum.core.SvigrumCompressionException;
import io.github.ghiloufibg.svigrum.core.json.Json;
import io.github.ghiloufibg.svigrum.core.json.JsonReader;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** The tokenizer of uncased BERT models. */
final class BertTokenizer {
  private static final Pattern IGNORED = Pattern.compile("[\\p{C}\\x{FFFD}&&[^\\t\\n\\r\\p{Cn}]]");
  private static final Pattern MARKS = Pattern.compile("\\p{Mn}+");
  private static final String IDEOGRAPH =
      "\\x{4E00}-\\x{9FFF}\\x{3400}-\\x{4DBF}\\x{20000}-\\x{2A6DF}\\x{2A700}-\\x{2B73F}"
          + "\\x{2B740}-\\x{2B81F}\\x{2B920}-\\x{2CEAF}\\x{F900}-\\x{FAFF}"
          + "\\x{2F800}-\\x{2FA1F}";
  private static final String PUNCTUATION = "\\p{P}!-/:-@\\[-`{-~";
  private static final Pattern WORD =
      Pattern.compile(
          "["
              + PUNCTUATION
              + IDEOGRAPH
              + "]|[^\\p{IsWhite_Space}"
              + PUNCTUATION
              + IDEOGRAPH
              + "]+");
  private static final int LONGEST_WORD = 100;
  private static final String CONTINUED = "##";

  private final Map<String, Integer> vocabulary = new HashMap<>();
  private final int unknown;
  private final int start;
  private final int end;

  /**
   * @param file a {@code tokenizer.json}
   */
  static BertTokenizer read(final Path file) {
    try {
      final Json.Obj model =
          (Json.Obj) ((Json.Obj) JsonReader.read(Files.readString(file))).get("model");
      return new BertTokenizer((Json.Obj) model.get("vocab"));
    } catch (final IOException e) {
      throw new SvigrumCompressionException("Cannot read " + file + ": " + e, e);
    }
  }

  BertTokenizer(final Json.Obj ids) {
    ids.members().forEach((token, id) -> vocabulary.put(token, (int) ((Json.Num) id).asDouble()));
    unknown = vocabulary.get("[UNK]");
    start = vocabulary.get("[CLS]");
    end = vocabulary.get("[SEP]");
  }

  /** Encodes as much of a text as fits into {@code limit} tokens. */
  long[] encode(final String text, final int limit) {
    final String clean = IGNORED.matcher(text).replaceAll("");
    final String plain =
        MARKS
            .matcher(Normalizer.normalize(clean, Normalizer.Form.NFD))
            .replaceAll("")
            .toLowerCase(Locale.ROOT);
    final List<Integer> tokens = new ArrayList<>();
    tokens.add(start);
    final Matcher word = WORD.matcher(plain);
    while (tokens.size() < limit - 1 && word.find()) {
      tokens.addAll(pieces(word.group()));
    }
    final List<Integer> kept = tokens.subList(0, Math.min(tokens.size(), limit - 1));
    kept.add(end);
    return kept.stream().mapToLong(Integer::longValue).toArray();
  }

  /** Always takes the longest beginning that the vocabulary knows. */
  private List<Integer> pieces(final String word) {
    final List<Integer> pieces = new ArrayList<>();
    if (word.codePointCount(0, word.length()) > LONGEST_WORD) {
      return List.of(unknown);
    }
    int from = 0;
    while (from < word.length()) {
      final String prefix = from == 0 ? "" : CONTINUED;
      int to = word.length();
      while (to > from && !vocabulary.containsKey(prefix + word.substring(from, to))) {
        to--;
      }
      if (to == from) {
        return List.of(unknown);
      }
      pieces.add(vocabulary.get(prefix + word.substring(from, to)));
      from = to;
    }
    return pieces;
  }
}
