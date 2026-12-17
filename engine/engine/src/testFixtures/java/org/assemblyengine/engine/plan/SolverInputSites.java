package org.assemblyengine.engine.plan;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.solve.CapturedWorld;
import org.assemblyengine.extension.api.space.Position;

/// The bound elements and sparse cell selection used by the solver input fixtures.
public final class SolverInputSites {
  private static final String COMPONENT = "fixture.areas";
  private static final Place.Position AT = new Place.Position("design.ae", 1, 1);

  private SolverInputSites() {}

  /// Creates the bound extension values and their declarations from the case's design rows.
  public static EditorResult.SolvedBinding binding(
      JsonValue rows,
      String target,
      String kind,
      String solvedMember,
      EditorResult.SiteConstraints constraints) {
    var declarations = new LinkedHashMap<String, Map<String, String>>();
    declarations.put(kind, new LinkedHashMap<>(Map.of(solvedMember, "DATA_FILE")));
    var elements = new ArrayList<EditorResult.Element>();
    for (JsonValue row : array(rows)) {
      var fields = array(row);
      String name = text(fields.get(0));
      String elementKind = text(fields.get(1));
      var members = new LinkedHashMap<String, EditorResult.Value>();
      var types = declarations.computeIfAbsent(elementKind, _ -> new LinkedHashMap<>());
      ((JsonObject) fields.get(2))
          .members()
          .forEach((member, raw) -> {
            types.put(member, "BOX");
            var corners = array(raw);
            var box = new JsonObject(Map.of("min", corners.get(0), "max", corners.get(1)));
            members.put(member, new EditorResult.Value(box, AT, AT));
          });
      elements.add(element(name, elementKind, members));
    }
    if (elements.stream().noneMatch(e -> e.name().equals(target))) {
      elements.add(element(target, kind, Map.of()));
    }

    var kinds =
        declarations.entrySet().stream()
            .map(e ->
                new EditorResult.Kind(
                    COMPONENT,
                    e.getKey(),
                    e.getValue(),
                    List.of(),
                    List.of(),
                    Optional.empty(),
                    Set.copyOf(e.getValue().keySet()),
                    Map.of(),
                    Map.of(),
                    Optional.of(
                        e.getValue().containsKey(solvedMember) ? Set.of(solvedMember) : Set.of()),
                    declaredBoxes(e.getValue())))
            .toList();
    var metadata = new EditorResult.Metadata(kinds, Map.of(), List.of());
    return new EditorResult.SolvedBinding(
        metadata, List.of(COMPONENT), constraints, elements, List.of());
  }

  /// The original solver input fixtures explicitly opt their top-level boxes in.
  private static Map<String, List<String>> declaredBoxes(Map<String, String> members) {
    var boxes = new LinkedHashMap<String, List<String>>();
    members.forEach((name, type) -> {
      if (type.equals("BOX")) boxes.put(name, List.of());
    });
    return boxes;
  }

  private static EditorResult.Element element(
      String name, String kind, Map<String, EditorResult.Value> members) {
    return new EditorResult.Element(
        name, kind, COMPONENT, AT, AT, AT, AT, Optional.empty(), Optional.empty(), members);
  }

  /// A case can describe just the known cells whose observations matter to its result.
  public static CapturedWorld world(JsonValue rows) {
    var cells = new LinkedHashMap<Position, Cell>();
    for (JsonValue row : array(rows)) {
      var fields = array(row);
      var at = position(fields.getFirst());
      var properties = new LinkedHashMap<String, String>();
      ((JsonObject) fields.get(2))
          .members()
          .forEach((key, value) -> properties.put(key, text(value)));
      var state = new CapturedWorld.State(text(fields.get(1)), properties);
      cells.put(at, new Cell(state, fields.get(3) != JsonNull.NULL));
    }
    return new CaseWorld(cells);
  }

  /// Reads a three-dimensional fixture coordinate.
  public static Position position(JsonValue raw) {
    var xyz = array(raw);
    return new Position(integer(xyz.get(0)), integer(xyz.get(1)), integer(xyz.get(2)));
  }

  /// The two exposed projections of a stored cell.
  private record Cell(CapturedWorld.State state, boolean entity) {}

  /// A sparse fixture snapshot with no implicit air outside its rows.
  private record CaseWorld(Map<Position, Cell> cells) implements CapturedWorld {
    @Override
    public String block(int x, int y, int z) {
      return state(x, y, z).orElseThrow().block();
    }

    @Override
    public Optional<State> state(int x, int y, int z) {
      return Optional.ofNullable(cells.get(new Position(x, y, z))).map(Cell::state);
    }

    @Override
    public Optional<Boolean> entity(int x, int y, int z) {
      return Optional.ofNullable(cells.get(new Position(x, y, z))).map(Cell::entity);
    }

    @Override
    public Optional<String> biome(int x, int y, int z) {
      return Optional.empty();
    }
  }

  /// Reads a fixture row or a saved context.
  public static JsonObject parse(String source) {
    var result =
        (ReadResult.Accepted) CanonicalJson.readValue(source.getBytes(StandardCharsets.UTF_8));
    return (JsonObject) result.value();
  }

  /// Reads fixture text.
  public static String text(JsonValue value) {
    return ((JsonString) value).value();
  }

  private static long integer(JsonValue value) {
    return ((JsonInteger) value).value();
  }

  /// Reads a fixture tuple.
  public static List<JsonValue> array(JsonValue value) {
    return ((JsonArray) value).elements();
  }
}
