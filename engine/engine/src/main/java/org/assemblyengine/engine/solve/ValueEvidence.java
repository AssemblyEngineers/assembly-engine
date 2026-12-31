package org.assemblyengine.engine.solve;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.CanonicalStream;
import org.assemblyengine.canonical.json.CanonicalStream.NotCanonical;
import org.assemblyengine.canonical.json.CanonicalStream.Token;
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

  /// Read the declaration before allocating cells from a stored publication.
  public static ValueEvidence read(CanonicalStream input) throws NotCanonical {
    var fields = new LinkedHashMap<String, JsonValue>();
    for (var token = input.next(); token != Token.END_OBJECT; token = input.next()) {
      if (token != Token.KEY) throw ValueCodec.invalid();
      var name = input.string();
      var start = input.next();
      if (name.equals("publications")) {
        if (start != Token.START_ARRAY) throw ValueCodec.invalid();
        var declarations = ValueCodec.readDeclarations(ValueCodec.field(fields, "declarations"));
        fields.put(name, publications(input, declarations));
      } else {
        fields.put(name, input.value());
      }
    }
    return read(new JsonObject(fields));
  }

  /// The defining identity selects the actual limit. A forged projection cannot enlarge it.
  private static JsonArray publications(CanonicalStream input, ValueDeclarations declarations)
      throws NotCanonical {
    var rows = new ArrayList<JsonValue>();
    var seen = new LinkedHashSet<ValueKey>();
    for (var token = input.next(); token != Token.END_ARRAY; token = input.next()) {
      if (token != Token.START_ARRAY || rows.size() >= declarations.publications().size()) {
        throw ValueCodec.invalid();
      }
      var row = new ArrayList<JsonValue>();
      for (int i = 0; i < 5; i++) {
        var field = input.next();
        if (field != Token.STRING && field != Token.INTEGER) throw ValueCodec.invalid();
        row.add(input.value());
      }
      var key =
          ValueCodec.readKey(
              new JsonArray(List.of(row.getFirst(), row.get(1), row.get(3), row.get(2))));
      if (!seen.add(key)) throw ValueCodec.invalid();
      var declaration =
          declarations.publications().stream()
              .filter(p -> p.key().equals(key))
              .findFirst()
              .orElseThrow(ValueCodec::invalid);
      if (ValueCodec.number(row.getLast()) != declaration.limit()) throw ValueCodec.invalid();
      row.add(readValue(input, declaration.limit()));
      if (input.next() != Token.END_ARRAY) throw ValueCodec.invalid();
      rows.add(new JsonArray(row));
    }
    return new JsonArray(rows);
  }

  /// Stop at the first triple that exceeds the budget, before allocating a larger set.
  private static JsonValue readValue(CanonicalStream input, int limit) throws NotCanonical {
    var token = input.next();
    if (token == Token.INTEGER) return input.value();
    if (token != Token.START_ARRAY) throw ValueCodec.invalid();
    int start = input.offset() - 1;
    var cells = new ArrayList<JsonValue>();
    for (token = input.next(); token != Token.END_ARRAY; token = input.next()) {
      if (token == Token.STRING && cells.isEmpty()) {
        var marker = input.value();
        if (input.next() != Token.INTEGER) throw ValueCodec.invalid();
        var size = input.value();
        if (input.next() != Token.INTEGER) throw ValueCodec.invalid();
        var maximum = input.value();
        if (input.next() != Token.END_ARRAY) throw ValueCodec.invalid();
        return new JsonArray(List.of(marker, size, maximum));
      }
      if (token != Token.START_ARRAY || input.offset() - start >= limit) throw ValueCodec.invalid();
      var triple = new ArrayList<JsonValue>();
      for (int i = 0; i < 3; i++) {
        if (input.next() != Token.INTEGER) throw ValueCodec.invalid();
        triple.add(input.value());
      }
      if (input.next() != Token.END_ARRAY || input.offset() - start >= limit)
        throw ValueCodec.invalid();
      cells.add(new JsonArray(triple));
    }
    return new JsonArray(cells);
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

  /// The proposal rule covers every peer selection, including empty results.
  public boolean asked(String owner, String peerKind) {
    if (!solver.equals(owner)) return false;
    return observations.keySet().stream()
        .anyMatch(question -> {
          var row = question.elements();
          var tag = ValueCodec.text(row.getFirst());
          return (tag.equals("near") || tag.equals("members"))
              && peerKind.equals(ValueCodec.text(row.get(2)));
        });
  }

  /// The accepted record includes the actual slot of each known or oversized answer.
  public List<JsonArray> sources() {
    var result = new ArrayList<JsonArray>();
    observations.forEach((question, answer) -> {
      if (!question.elements().getFirst().equals(new JsonString("value"))) return;
      var parts = ValueCodec.array(answer);
      if (parts.size() > 1) result.add((JsonArray) parts.get(1));
    });
    return List.copyOf(result);
  }

  /// A requested declaration can only be supplied by its owning member.
  public PublishedValue publication(ValueKey key) {
    return publications.stream()
        .filter(p -> p.declaration().key().equals(key))
        .findFirst()
        .orElseThrow(ValueCodec::invalid);
  }
}
