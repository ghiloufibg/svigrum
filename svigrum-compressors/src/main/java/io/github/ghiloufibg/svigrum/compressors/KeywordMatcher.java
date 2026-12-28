package io.github.ghiloufibg.svigrum.compressors;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Finds the first keyword that stands as a whole word. As in the reference, a longer keyword hides
 * the shorter ones it starts with, and characters of a rejected match are not searched again.
 */
final class KeywordMatcher<T> {
  private final Map<String, T> keywords;
  private final boolean ignoreCase;

  KeywordMatcher(final Map<T, List<String>> categories, final boolean ignoreCase) {
    this.ignoreCase = ignoreCase;
    this.keywords = new LinkedHashMap<>();
    categories.forEach((category, words) -> words.forEach(word -> keywords.put(word, category)));
  }

  /** The category of the first match, or {@code null}. */
  T firstWord(final String line) {
    int position = 0;
    while (position < line.length()) {
      final String match = longestAt(line, position);
      if (match == null) {
        position++;
        continue;
      }
      final int end = position + match.length();
      final boolean whole =
          (position == 0 || !Text.isWordCharacter(line.charAt(position - 1)))
              && (end == line.length() || !Text.isWordCharacter(line.charAt(end)));
      if (whole) {
        return keywords.get(match);
      }
      position = end;
    }
    return null;
  }

  private String longestAt(final String line, final int position) {
    String longest = null;
    for (final String keyword : keywords.keySet()) {
      if ((longest == null || keyword.length() > longest.length())
          && matchesAt(line, position, keyword)) {
        longest = keyword;
      }
    }
    return longest;
  }

  private boolean matchesAt(final String line, final int position, final String keyword) {
    if (position + keyword.length() > line.length()) {
      return false;
    }
    for (int i = 0; i < keyword.length(); i++) {
      final char c = line.charAt(position + i);
      final char folded = ignoreCase && c >= 'A' && c <= 'Z' ? (char) (c + ' ') : c;
      if (folded != keyword.charAt(i)) {
        return false;
      }
    }
    return true;
  }
}
