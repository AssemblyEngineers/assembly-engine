package org.assemblyengine.engine.solve;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.layout.ElementScope;
import org.assemblyengine.engine.layout.WorldFormat;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.ValueDeclarations;
import org.assemblyengine.extension.api.ValueKey;

/// The checked, feature-gated part of one solved file.
public record ValueEvidence(
    String element,
    String member,
    String component,
    String kind,
    String solver,
    ValueDeclarations declarations,
    List<PublishedValue> publications,
    Map<JsonArray, JsonValue> observations) {
  private static final Comparator<PublishedValue> ORDER =
      Comparator.comparing((PublishedValue p) -> p.declaration().key().component())
          .thenComparing(p -> p.declaration().key().name().text());

  /// Every returned member must supply precisely the declarations belonging to its slot.
  public ValueEvidence {
    int dot = element.indexOf('.');
    if (dot < 1) throw ValueCodec.invalid();
    ElementScope.of(element.substring(0, dot)).requireFull(element);
    new Name(member);
    new Name(kind);
    publications = publications.stream().sorted(ORDER).toList();
    observations = Map.copyOf(observations);
    var expected =
        declarations.publications().stream().filter(p -> p.member().text().equals(member)).toList();
    if (publications.size() != expected.size()
        || !Set.copyOf(publications.stream().map(PublishedValue::declaration).toList())
            .equals(Set.copyOf(expected))) throw ValueCodec.invalid();
    ValueQueries.validate(element, solver, declarations, observations);
  }

  /// The record includes the exact declaration and all observations, even when both lists are
  /// empty.
  public JsonObject encode() {
    var questions = new ArrayList<>(observations.keySet());
    questions.sort((left, right) ->
        java.util.Arrays.compareUnsigned(CanonicalJson.write(left), CanonicalJson.write(right)));
    var rows =
        questions.stream()
            .<JsonValue>map(q -> new JsonArray(List.of(q, observations.get(q))))
            .toList();
    return new JsonObject(
        Map.of(
            "format", new JsonInteger(2),
            "features", new JsonArray(List.of(new JsonString(WorldFormat.PUBLISHED_VALUES))),
            "pair", pair(element, member),
            "writer", pair(component, kind),
            "solver", new JsonString(solver),
            "declarations", ValueCodec.declarations(declarations),
            "observations", new JsonArray(rows),
            "publications",
                new JsonArray(
                    publications.stream().<JsonValue>map(PublishedValue::projection).toList())));
  }

  /// Full element and member, or component and kind.
  static JsonArray pair(String first, String second) {
    return new JsonArray(List.of(new JsonString(first), new JsonString(second)));
  }

  /// Structural validation precedes payload access. Re-encoding also checks sorting and extra keys.
  public static ValueEvidence read(JsonValue value) {
    try {
      var fields = ((JsonObject) value).members();
      var pair = ValueCodec.array(ValueCodec.field(fields, "pair"));
      var writer = ValueCodec.array(ValueCodec.field(fields, "writer"));
      var declarations = ValueCodec.readDeclarations(ValueCodec.field(fields, "declarations"));
      var observations = new LinkedHashMap<JsonArray, JsonValue>();
      for (var entry : ValueCodec.array(ValueCodec.field(fields, "observations"))) {
        var row = ValueCodec.array(entry);
        if (row.size() != 2
            || observations.put((JsonArray) row.getFirst(), row.getLast()) != null) {
          throw ValueCodec.invalid();
        }
      }
      var publications = new ArrayList<PublishedValue>();
      for (var projection : ValueCodec.array(ValueCodec.field(fields, "publications"))) {
        var row = ValueCodec.array(projection);
        if (row.size() != 6) throw ValueCodec.invalid();
        var key =
            ValueCodec.readKey(
                new JsonArray(List.of(row.getFirst(), row.get(1), row.get(3), row.get(2))));
        var declaration =
            declarations.publications().stream()
                .filter(p -> p.key().equals(key))
                .findFirst()
                .orElseThrow(ValueCodec::invalid);
        publications.add(PublishedValue.read(declaration, projection));
      }
      var result =
          new ValueEvidence(
              ValueCodec.text(pair.getFirst()),
              ValueCodec.text(pair.getLast()),
              ValueCodec.text(writer.getFirst()),
              ValueCodec.text(writer.getLast()),
              ValueCodec.text(ValueCodec.field(fields, "solver")),
              declarations,
              publications,
              observations);
      if (!result.encode().equals(value)) throw ValueCodec.invalid();
      return result;
    } catch (ClassCastException
        | NullPointerException
        | java.util.NoSuchElementException malformed) {
      throw ValueCodec.invalid();
    }
  }

  /// A requested declaration can only be supplied by its owning member.
  public PublishedValue publication(ValueKey key) {
    return publications.stream()
        .filter(p -> p.declaration().key().equals(key))
        .findFirst()
        .orElseThrow(ValueCodec::invalid);
  }
}
