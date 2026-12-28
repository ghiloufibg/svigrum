package io.github.ghiloufibg.svigrum.core.json;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.core.StreamReadConstraints;
import io.github.ghiloufibg.svigrum.core.SvigrumWireFormatException;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class JsonReader {
  private static final int MAX_DEPTH = 900;
  private static final JsonFactory FACTORY =
      JsonFactory.builder()
          .streamReadConstraints(
              StreamReadConstraints.builder()
                  .maxStringLength(Integer.MAX_VALUE)
                  .maxNumberLength(Integer.MAX_VALUE)
                  .maxNameLength(Integer.MAX_VALUE)
                  .maxNestingDepth(MAX_DEPTH)
                  .build())
          .build();

  private JsonReader() {}

  public static Json read(final byte[] source) {
    try (JsonParser parser = FACTORY.createParser(source)) {
      return readDocument(parser);
    } catch (final IOException e) {
      throw invalid(e);
    }
  }

  public static Json read(final String source) {
    try (JsonParser parser = FACTORY.createParser(source)) {
      return readDocument(parser);
    } catch (final IOException e) {
      throw invalid(e);
    }
  }

  /** Reads documents that follow each other. */
  public static List<Json> readSequence(final String source) {
    final List<Json> documents = new ArrayList<>();
    try (JsonParser parser = FACTORY.createParser(source)) {
      for (JsonToken token = parser.nextToken(); token != null; token = parser.nextToken()) {
        documents.add(readValue(parser, token));
      }
      return documents;
    } catch (final IOException e) {
      throw invalid(e);
    }
  }

  public static Json.Obj readObject(final byte[] source) {
    if (read(source) instanceof final Json.Obj object) {
      return object;
    }
    throw new SvigrumWireFormatException("Expected a JSON object");
  }

  /** Whether an object somewhere in a valid document has the same name twice. */
  public static boolean hasDuplicateNames(final String source) {
    try (JsonParser parser = FACTORY.createParser(source)) {
      parser.enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION);
      while (parser.nextToken() != null) {}
      return false;
    } catch (final IOException e) {
      return true;
    }
  }

  // Jackson's own message quotes the source, which may contain secrets.
  private static SvigrumWireFormatException invalid(final IOException cause) {
    return new SvigrumWireFormatException(
        "Invalid JSON (" + cause.getClass().getSimpleName() + ")");
  }

  private static Json readDocument(final JsonParser parser) throws IOException {
    final JsonToken first = parser.nextToken();
    if (first == null) {
      throw new SvigrumWireFormatException("Empty JSON document");
    }
    final Json value = readValue(parser, first);
    if (parser.nextToken() != null) {
      throw new SvigrumWireFormatException("Unexpected content after the JSON document");
    }
    return value;
  }

  private static Json readValue(final JsonParser parser, final JsonToken token) throws IOException {
    return switch (token) {
      case START_OBJECT -> readMembers(parser);
      case START_ARRAY -> readItems(parser);
      case VALUE_STRING -> new Json.Str(parser.getText());
      case VALUE_NUMBER_INT, VALUE_NUMBER_FLOAT -> new Json.Num(parser.getText());
      case VALUE_TRUE -> new Json.Bool(true);
      case VALUE_FALSE -> new Json.Bool(false);
      case VALUE_NULL -> Json.NULL;
      default -> throw new SvigrumWireFormatException("Unexpected JSON token " + token);
    };
  }

  private static Json readMembers(final JsonParser parser) throws IOException {
    final Map<String, Json> members = new LinkedHashMap<>();
    while (parser.nextToken() == JsonToken.FIELD_NAME) {
      final String name = parser.currentName();
      members.put(name, readValue(parser, parser.nextToken()));
    }
    return new Json.Obj(members);
  }

  private static Json readItems(final JsonParser parser) throws IOException {
    final List<Json> items = new ArrayList<>();
    for (JsonToken token = parser.nextToken();
        token != JsonToken.END_ARRAY;
        token = parser.nextToken()) {
      items.add(readValue(parser, token));
    }
    return new Json.Arr(items);
  }
}
