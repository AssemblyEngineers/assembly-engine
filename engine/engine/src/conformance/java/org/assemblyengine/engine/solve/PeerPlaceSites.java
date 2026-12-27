package org.assemblyengine.engine.solve;

import static org.assemblyengine.engine.plan.SolverInputSites.array;
import static org.assemblyengine.engine.plan.SolverInputSites.parse;
import static org.assemblyengine.engine.plan.SolverInputSites.text;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.PeerPlace;
import org.junit.jupiter.api.DynamicTest;

/// The bound members and declarations in the nearby-peer geometry and network cases.
final class PeerPlaceSites {
  static final String COMPONENT = "fixture.near";
  static final Place.Position AT = new Place.Position("design.ae", 1, 1);
  private static final JsonArray EMPTY = new JsonArray(List.of());
  private static final JsonArray ZERO =
      new JsonArray(List.of(new JsonInteger(0), new JsonInteger(0), new JsonInteger(0)));
  private static final JsonObject GEOMETRY =
      new JsonObject(Map.of("path", new JsonString("POSITIONS")));
  private static final EditorResult.SiteConstraints CONSTRAINTS =
      new EditorResult.SiteConstraints(new EditorResult.Box(0, 0, 0, 1, 1, 1), Map.of());

  private PeerPlaceSites() {}

  /// Reads every fixture line and reports its id with the result.
  static List<DynamicTest> cases(String filename, Consumer<Map<String, JsonValue>> check)
      throws IOException {
    var file = Path.of(System.getProperty("assembly.fixtureRoot"), "solver-peers-near", filename);
    var lines = Files.readAllLines(file, StandardCharsets.UTF_8);
    assertFalse(lines.isEmpty());
    return lines.stream()
        .map(line -> {
          var row = parse(line).members();
          return DynamicTest.dynamicTest(text(row.get("id")), () -> check.accept(row));
        })
        .toList();
  }

  static long number(JsonValue value) {
    return ((JsonInteger) value).value();
  }

  static Map<String, JsonValue> object(Map<String, JsonValue> row, String key) {
    return ((JsonObject) row.getOrDefault(key, new JsonObject(Map.of()))).members();
  }

  private static List<Name> names(Map<String, JsonValue> row, String key) {
    return array(row.getOrDefault(key, EMPTY)).stream()
        .map(value -> new Name(text(value)))
        .toList();
  }

  /// A mark can override its reach or defaults independently of the queried traces.
  static EditorResult.Kind kind(Map<String, JsonValue> row, String name) {
    var types =
        new LinkedHashMap<String, String>(
            Map.of(
                "path",
                "POSITIONS",
                "span",
                "INTEGER",
                "radii",
                "INTEGERS",
                "style",
                "ELEMENT",
                "anchor",
                "ELEMENT",
                "link",
                "ELEMENT",
                "supports",
                "ELEMENTS",
                "parts",
                "RECORDS"));
    var geometry = row.getOrDefault("geometry", GEOMETRY);
    if (geometry instanceof JsonObject shape) {
      shape.members().forEach((member, type) -> types.put(member, text(type)));
    }
    var defaults =
        object(
            row,
            name.equals("mark") && row.containsKey("subjectDefaults")
                ? "subjectDefaults"
                : "defaults");
    var facts = new LinkedHashMap<String, EditorResult.MemberPresentation>();
    defaults.forEach((member, value) -> facts.put(member, facts("default", value)));
    object(row, "inherits").forEach((member, value) -> facts.put(member, facts("inherits", value)));
    var reads =
        names(row, "reads").stream()
            .map(member ->
                new EditorResult.KindRead(member.text(), EditorResult.ReadKind.DIGEST, ""))
            .toList();
    return new EditorResult.Kind(
        COMPONENT,
        name,
        types,
        List.of(),
        reads,
        Optional.empty(),
        types.keySet(),
        Map.of(),
        Map.of("parts", List.of(new EditorResult.Field("link", "ELEMENT", true, List.of()))),
        Optional.empty(),
        Map.of(),
        new EditorResult.Presentation(facts, List.of()),
        Map.of(),
        Set.of(),
        place(row, name, geometry));
  }

  /// The fixture distinguishes an omitted declaration from a present one with zero reach.
  private static Optional<PeerPlace> place(
      Map<String, JsonValue> row, String name, JsonValue geometry) {
    if (geometry == JsonNull.NULL) return Optional.empty();
    var members = ((JsonObject) geometry).members().keySet().stream().map(Name::new).toList();
    var reach =
        array(
            row.getOrDefault(
                name.equals("mark") && row.containsKey("subjectReach") ? "subjectReach" : "reach",
                ZERO));
    var distances = new java.util.ArrayList<>(names(row, "distances"));
    distances.addAll(names(row, "lists"));
    return Optional.of(
        new PeerPlace(
            members,
            number(reach.get(0)),
            number(reach.get(1)),
            number(reach.get(2)),
            distances,
            names(row, "zero"),
            names(row, "covered")));
  }

  private static EditorResult.MemberPresentation facts(String key, JsonValue value) {
    return new EditorResult.MemberPresentation(new JsonObject(Map.of(key, value)), Map.of());
  }

  /// Converts the fixture's paired corners into the binding's named corners.
  static EditorResult.Element element(
      EditorResult.Kind kind, String name, Map<String, JsonValue> members) {
    var values = new LinkedHashMap<String, EditorResult.Value>();
    members.forEach((member, value) -> {
      JsonValue bound = value;
      if ("BOX".equals(kind.members().get(member))) {
        var corners = array(value);
        bound = new JsonObject(Map.of("min", corners.getFirst(), "max", corners.getLast()));
      }
      values.put(member, new EditorResult.Value(bound, AT, AT));
    });
    return new EditorResult.Element(
        name, kind.name(), COMPONENT, AT, AT, AT, AT, Optional.empty(), Optional.empty(), values);
  }

  /// The nearest query needs no solved bytes, own digests or world observations.
  static EditorResult.SolvedBinding binding(
      Map<String, JsonValue> row,
      List<EditorResult.Kind> kinds,
      List<EditorResult.Element> elements) {
    var types = new LinkedHashMap<String, String>();
    object(row, "inherits").values().forEach(setting -> types.put(text(setting), "INTEGER"));
    var defaults = new LinkedHashMap<String, EditorResult.MemberPresentation>();
    object(row, "settingDefaults")
        .forEach((name, value) -> defaults.put(name, facts("default", value)));
    var group =
        new EditorResult.Group(
            COMPONENT,
            "style",
            types,
            types.keySet(),
            Map.of(),
            Map.of(),
            new EditorResult.Presentation(defaults, List.of()));
    var written = new LinkedHashMap<String, EditorResult.Value>();
    object(row, "settings")
        .forEach((name, value) -> written.put(name, new EditorResult.Value(value, AT, AT)));
    var settings = new EditorResult.Setting("style", COMPONENT, AT, AT, written);
    var metadata = new EditorResult.Metadata(kinds, Map.of(), List.of(), List.of(group));
    return new EditorResult.SolvedBinding(
        metadata, List.of(COMPONENT), CONSTRAINTS, elements, List.of(settings));
  }
}
