package org.assemblyengine.lsp;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.StringJoiner;
import java.util.TreeMap;
import java.util.function.Function;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonBoolean;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.editor.EditorQuery;
import org.assemblyengine.engine.editor.EditorResult.Source;
import org.assemblyengine.lsp.SourcePositions.Encoding;
import org.assemblyengine.lsp.SourcePositions.Position;

/// Projects the Engine's captured editor query results into the selected LSP encoding.
///
/// Each document is indexed and named the first time a location lies in it, since an answer can
/// hold one location for every use of a name. One instance answers one message and is not shared
/// between threads.
final class EditorProjection {
  private final Function<String, Optional<Source>> sources;
  private final Function<String, String> uri;
  private final Encoding encoding;
  private final Map<String, SourcePositions> positions = new LinkedHashMap<>();
  private final Map<String, String> uris = new LinkedHashMap<>();

  EditorProjection(Map<String, Source> sources, Function<String, String> uri, Encoding encoding) {
    this(lookup(Map.copyOf(sources)), uri, encoding);
  }

  /// A projection that asks for each document's captured text as it needs it.
  EditorProjection(
      Function<String, Optional<Source>> sources, Function<String, String> uri, Encoding encoding) {
    this.sources = sources;
    this.uri = uri;
    this.encoding = encoding;
  }

  private static Function<String, Optional<Source>> lookup(Map<String, Source> sources) {
    return path -> Optional.ofNullable(sources.get(path));
  }

  /// Keep declarations in order. Other categories retain code point order by label.
  JsonObject completion(List<EditorQuery.Completion> completions) {
    var unique = completions.stream().distinct();
    if (completions.stream().noneMatch(item -> item.info().isPresent())) {
      unique =
          unique.sorted(
              Comparator.comparing(EditorQuery.Completion::label, CodePointOrder.INSTANCE));
    }
    var items = new ArrayList<JsonValue>();
    unique.forEachOrdered(item -> items.add(completionItem(item, items.size())));
    return new JsonObject(Map.of("isIncomplete", JsonBoolean.FALSE, "items", new JsonArray(items)));
  }

  /// Projects hover content in the markup the client prefers, and its token range.
  JsonObject hover(EditorQuery.Hover hover, Initialize.Markup markup) {
    String kind = markup == Initialize.Markup.MARKDOWN ? "markdown" : "plaintext";
    var contents =
        new JsonObject(
            Map.of(
                "kind",
                new JsonString(kind),
                "value",
                new JsonString(HoverMarkup.render(hover.doc(), markup))));
    return new JsonObject(Map.of("contents", contents, "range", range(hover.range())));
  }

  /// Projects unique locations in URI and position order.
  JsonArray locations(List<EditorQuery.Range> ranges) {
    List<JsonValue> locations =
        ranges.stream().distinct().sorted(locationOrder()).map(this::location).toList();
    return new JsonArray(locations);
  }

  /// Projects the replacement of each word as a workspace edit, by URI and in position order.
  JsonObject rename(List<EditorQuery.Range> words, String newName) {
    var changes = new TreeMap<String, List<JsonValue>>(CodePointOrder.INSTANCE);
    words.stream()
        .distinct()
        .sorted(locationOrder())
        .forEach(word ->
            changes
                .computeIfAbsent(uri(word.path()), _ -> new ArrayList<>())
                .add(
                    new JsonObject(
                        Map.of("range", range(word), "newText", new JsonString(newName)))));
    var byUri = new LinkedHashMap<String, JsonValue>();
    changes.forEach((document, edits) -> byUri.put(document, new JsonArray(edits)));
    return new JsonObject(Map.of("changes", new JsonObject(byUri)));
  }

  /// Projects named top-level symbols in source order.
  JsonArray symbols(List<EditorQuery.Symbol> symbols) {
    List<JsonValue> values = symbols.stream().map(this::symbol).toList();
    return new JsonArray(values);
  }

  /// Projects one whole-document canonical formatting edit.
  JsonArray format(String path, String canonical) {
    String source = source(path);
    var positions = new SourcePositions(source, encoding);
    Position end = positions.atOffset(source.length()).orElseThrow();
    var range = new JsonObject(Map.of("start", position(new Position(0, 0)), "end", position(end)));
    var edit = new JsonObject(Map.of("range", range, "newText", new JsonString(canonical)));
    return new JsonArray(List.of(edit));
  }

  /// Projects a completion's fixed category and detail.
  private static JsonValue completionItem(EditorQuery.Completion item, int index) {
    int kind =
        switch (item.kind()) {
          case BLOCK -> 7;
          case MEMBER -> 10;
          case ELEMENT -> 18;
          case RESOURCE_ID -> 12;
          case CHOICE -> 20;
          case LOCAL_NAME -> 6;
        };
    var values = new LinkedHashMap<String, JsonValue>();
    values.put("label", new JsonString(item.label()));
    values.put("kind", new JsonInteger(kind));
    values.put("detail", new JsonString(item.detail()));
    item.info()
        .ifPresent(info -> {
          values.put("sortText", new JsonString(String.format(Locale.ROOT, "%010d", index)));
          var data = new LinkedHashMap<String, JsonValue>();
          var documentation = new StringJoiner("\n");
          if (info instanceof EditorQuery.FieldInfo field) {
            data.put("required", field.required() ? JsonBoolean.TRUE : JsonBoolean.FALSE);
            documentation.add(field.required() ? "Required" : "Optional");
            field
                .unit()
                .ifPresent(unit -> {
                  data.put("unit", new JsonString(unit));
                  documentation.add("Unit: " + unit);
                });
            field
                .minimum()
                .ifPresent(value -> {
                  data.put("minimum", value);
                  documentation.add("Suggested minimum: " + spelling(value));
                });
            field
                .maximum()
                .ifPresent(value -> {
                  data.put("maximum", value);
                  documentation.add("Suggested maximum: " + spelling(value));
                });
            field
                .defaultValue()
                .ifPresent(value -> {
                  data.put("default", value);
                  documentation.add("Default: " + spelling(value));
                });
          } else if (info instanceof EditorQuery.ChoiceInfo choice && choice.isDefault()) {
            data.put("default", JsonBoolean.TRUE);
            documentation.add("Default");
          }
          info.description()
              .ifPresent(description -> {
                data.put("description", new JsonString(description));
                documentation.add(description);
              });
          values.put("data", new JsonObject(data));
          if (documentation.length() > 0) {
            values.put("documentation", new JsonString(documentation.toString()));
          }
        });
    return new JsonObject(values);
  }

  private static String spelling(JsonValue value) {
    if (value instanceof JsonInteger number) return Long.toString(number.value());
    if (value instanceof JsonString text) return text.value();
    throw new IllegalArgumentException("Expected an integer or string");
  }

  /// Orders locations by URI and by the source offsets that preserve position order.
  private Comparator<EditorQuery.Range> locationOrder() {
    Comparator<EditorQuery.Range> byDocument =
        (first, second) ->
            first.path().equals(second.path())
                ? 0
                : CodePointOrder.INSTANCE.compare(uri(first.path()), uri(second.path()));
    return byDocument
        .thenComparingInt(EditorQuery.Range::start)
        .thenComparingInt(EditorQuery.Range::end);
  }

  private JsonValue location(EditorQuery.Range range) {
    return new JsonObject(Map.of("uri", new JsonString(uri(range.path())), "range", range(range)));
  }

  private String uri(String path) {
    return uris.computeIfAbsent(path, uri);
  }

  /// Projects one named element with its complete location.
  private JsonValue symbol(EditorQuery.Symbol symbol) {
    return new JsonObject(
        Map.of(
            "name",
            new JsonString(symbol.name()),
            "kind",
            new JsonInteger(19),
            "location",
            location(symbol.range())));
  }

  /// Converts code-point offsets through the retained text to LSP positions.
  JsonObject range(EditorQuery.Range range) {
    // The start of a file is the same position in any text, and the compile need not hold that of a
    // file a location leads to.
    if (range.end() == 0) {
      JsonObject start = position(new Position(0, 0));
      return new JsonObject(Map.of("start", start, "end", start));
    }
    SourcePositions document =
        positions.computeIfAbsent(
            range.path(), path -> new SourcePositions(source(path), encoding));
    int start = document.offsetOfCodePoint(range.start());
    int end = document.offsetOfCodePoint(range.end());
    return new JsonObject(
        Map.of(
            "start",
            position(document.atOffset(start).orElseThrow()),
            "end",
            position(document.atOffset(end).orElseThrow())));
  }

  /// Projects a zero-based line and character pair.
  private static JsonObject position(Position position) {
    return new JsonObject(
        Map.of(
            "line",
            new JsonInteger(position.line()),
            "character",
            new JsonInteger(position.character())));
  }

  /// Reads the source captured by the compile that produced these query results.
  private String source(String path) {
    Source source =
        sources
            .apply(path)
            .orElseThrow(
                () -> new IllegalStateException("editor result has no captured source: " + path));
    return new String(source.bytes(), StandardCharsets.UTF_8);
  }
}
