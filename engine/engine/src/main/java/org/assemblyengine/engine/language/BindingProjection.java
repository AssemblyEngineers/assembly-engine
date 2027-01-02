package org.assemblyengine.engine.language;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.core.RowSource;
import org.assemblyengine.engine.core.SourceChain;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.language.syntax.Numbers;
import org.assemblyengine.engine.language.syntax.SourceText;
import org.assemblyengine.engine.language.syntax.Syntax;
import org.assemblyengine.engine.language.syntax.Tokens;
import org.assemblyengine.extension.api.space.Position;

/// Copies the accepted values and their source positions without keeping component code.
final class BindingProjection {
  private BindingProjection() {}

  /// Copies each settings block and its values.
  static List<EditorResult.Setting> settings(
      List<BoundFile> files, Map<String, Map<Integer, Integer>> ends) {
    var result = new ArrayList<EditorResult.Setting>();
    for (BoundFile file : files) {
      SourceText source = file.parsed().source();
      for (BoundFile.Classified block : file.blocks()) {
        if (block instanceof BoundFile.Classified.Settings setting) {
          result.add(
              new EditorResult.Setting(
                  setting.group(),
                  setting.component(),
                  position(source, setting.block().type().offset()),
                  position(source, setting.block().end()),
                  members(source, setting, Objects.requireNonNull(ends.get(source.path())))));
        }
      }
    }
    return List.copyOf(result);
  }

  /// Copies each accepted member and its value range.
  static Map<String, EditorResult.Value> members(
      SourceText source, BoundFile.Classified block, Map<Integer, Integer> ends) {
    return members(source, block, ends, Map.of());
  }

  /// Project bound members with their supplying file's token ranges.
  static Map<String, EditorResult.Value> members(
      SourceText source,
      BoundFile.Classified block,
      Map<Integer, Integer> ends,
      Map<String, SourceChain> expanded) {
    var result = new LinkedHashMap<String, EditorResult.Value>();
    var paths = memberPaths(expanded);
    for (Syntax.Member member : Shapes.members(block.block().body())) {
      var accepted = block.members().byName().get(member.name().text());
      if (accepted != null) {
        Syntax.Value syntax = member.value();
        var origins =
            block instanceof BoundFile.Classified.Extension extension
                ? extension.rowSources().getOrDefault(member.name().text(), List.of())
                : List.<RowSource>of();
        String name = member.name().text();
        var projected = value(accepted.value(), syntax);
        var originsByPath = paths.getOrDefault(name, Map.of());
        var chain = originsByPath.get("");
        if (chain != null) {
          result.put(
              name,
              new EditorResult.Value(
                  projected, chain.token().start(), chain.token().end(), origins, originsByPath));
        } else {
          result.put(name, written(source, syntax, ends, projected, origins, originsByPath));
        }
      }
    }
    return Map.copyOf(result);
  }

  /// Split once by the first path segment so similarly named members stay independent.
  private static Map<String, Map<String, SourceChain>> memberPaths(
      Map<String, SourceChain> expanded) {
    var paths = new LinkedHashMap<String, Map<String, SourceChain>>();
    expanded.forEach((path, chain) -> {
      if (path.isEmpty()) return;
      int end = 0;
      while (end < path.length() && path.charAt(end) != '.' && path.charAt(end) != '[') end++;
      paths
          .computeIfAbsent(path.substring(0, end), _ -> new LinkedHashMap<>())
          .put(path.substring(end), chain);
    });
    return paths;
  }

  /// Use the original value token when a substitution crossed a file boundary.
  private static EditorResult.Value written(
      SourceText source,
      Syntax.Value syntax,
      Map<Integer, Integer> ends,
      JsonValue projected,
      List<RowSource> origins,
      Map<String, SourceChain> paths) {
    if (origins.isEmpty()) {
      return new EditorResult.Value(
          projected,
          position(source, syntax.offset()),
          position(source, Objects.requireNonNull(ends.get(syntax.offset()))),
          origins,
          paths);
    }
    var end =
        origins.stream()
            .map(RowSource::end)
            .max(
                Comparator.comparingInt(Place.Position::line)
                    .thenComparingInt(Place.Position::column))
            .orElseThrow();
    return new EditorResult.Value(projected, origins.getFirst().block(), end, origins, paths);
  }

  /// Indexes the end of each token and each complete nested value in one pass per source.
  static Map<String, Map<Integer, Integer>> ends(List<BoundFile> files) {
    var filesByPath = new LinkedHashMap<String, Map<Integer, Integer>>();
    for (BoundFile file : files) {
      var source = file.parsed().source();
      filesByPath.put(source.path(), ends(source));
    }
    return Map.copyOf(filesByPath);
  }

  /// The same token limits let a tool replace a value without moving its surrounding comments.
  static Map<Integer, Integer> ends(SourceText source) {
    var ends = new LinkedHashMap<Integer, Integer>();
    var open = new ArrayDeque<Tokens.Token>();
    for (Tokens.Token token : Tokens.scan(source)) {
      String spelling = token.spelling();
      if (spelling.equals("[") || spelling.equals("{")) open.push(token);
      // A diagnostic pass can index complete blocks on either side of an unmatched closer.
      else if (!open.isEmpty() && (spelling.equals("]") || spelling.equals("}")))
        ends.put(open.pop().start(), token.end());
      else ends.put(token.start(), token.end());
    }
    return Map.copyOf(ends);
  }

  private static Place.Position position(SourceText source, int offset) {
    var at = source.lineColumn(offset);
    return new Place.Position(source.path(), at.line(), at.column());
  }

  /// Projects a value in the shape its accepted type gives it.
  static JsonValue value(Site.MemberValue accepted, Syntax.Value syntax) {
    return switch (accepted) {
      case Site.MemberValue.IntegerValue integer -> new JsonInteger(integer.value());
      case Site.MemberValue.NumberValue _ -> new JsonString(number(syntax));
      case Site.MemberValue.BoxValue box ->
          new JsonObject(
              Map.of("min", position(box.box().min()), "max", position(box.box().max())));
      case Site.MemberValue.PositionsValue positions ->
          new JsonArray(
              positions.positions().stream().<JsonValue>map(BindingProjection::position).toList());
      case Site.MemberValue.ElementsValue elements ->
          new JsonArray(elements.names().stream().<JsonValue>map(JsonString::new).toList());
      case Site.MemberValue.IntegersValue integers ->
          new JsonArray(integers.values().stream().<JsonValue>map(JsonInteger::new).toList());
      case Site.MemberValue.RecordsValue records -> records(records, (Syntax.ListValue) syntax);
      case Site.MemberValue.ChoiceValue _,
          Site.MemberValue.ResourceIdValue _,
          Site.MemberValue.ElementValue _,
          Site.MemberValue.DataFileValue _,
          Site.MemberValue.SlotValue _,
          Site.MemberValue.NameValue _,
          Site.MemberValue.TextValue _ ->
          new JsonString(text(syntax));
      case Site.MemberValue.PropertiesValue properties -> propertiesObject(properties);
      case Site.MemberValue.TextsValue texts ->
          new JsonArray(texts.texts().stream().<JsonValue>map(JsonString::new).toList());
    };
  }

  private static JsonValue propertiesObject(Site.MemberValue.PropertiesValue properties) {
    var members = new LinkedHashMap<String, JsonValue>();
    properties.properties().forEach((name, value) -> members.put(name, new JsonString(value)));
    return new JsonObject(members);
  }

  /// The characters of a string or a word, which JSON holds the same way.
  private static String text(Syntax.Value syntax) {
    return switch (syntax) {
      case Syntax.StringValue string -> string.text();
      case Syntax.WordValue word -> word.text();
      case Syntax.IntegerValue _,
          Syntax.NumberValue _,
          Syntax.ListValue _,
          Syntax.RecordValue _,
          Syntax.Placeholder _ ->
          throw new IllegalStateException("a bound text has no string or word token");
    };
  }

  /// Preserves a number's form in its canonical spelling.
  private static String number(Syntax.Value syntax) {
    return switch (syntax) {
      case Syntax.IntegerValue integer -> integer.text();
      case Syntax.NumberValue number -> Numbers.canonical(number.text());
      case Syntax.StringValue _,
          Syntax.WordValue _,
          Syntax.ListValue _,
          Syntax.RecordValue _,
          Syntax.Placeholder _ ->
          throw new IllegalStateException("a bound number has no number token");
    };
  }

  /// Projects record fields in the order their records occur.
  private static JsonArray records(Site.MemberValue.RecordsValue records, Syntax.ListValue syntax) {
    var result = new ArrayList<JsonValue>();
    for (int i = 0; i < records.records().size(); i++) {
      var fields = new LinkedHashMap<String, JsonValue>();
      for (Syntax.Member field : Shapes.members((Syntax.RecordValue) syntax.items().get(i))) {
        fields.put(
            field.name().text(),
            value(
                Objects.requireNonNull(records.records().get(i).get(field.name().text())),
                field.value()));
      }
      result.add(new JsonObject(fields));
    }
    return new JsonArray(result);
  }

  /// The coordinates of a position in axis order.
  private static JsonArray position(Position position) {
    return new JsonArray(
        List.of(
            new JsonInteger(position.x()),
            new JsonInteger(position.y()),
            new JsonInteger(position.z())));
  }
}
