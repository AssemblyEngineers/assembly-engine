package org.assemblyengine.engine.solve;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;
import org.assemblyengine.canonical.json.CanonicalStream;
import org.assemblyengine.canonical.json.CanonicalStream.NotCanonical;
import org.assemblyengine.canonical.json.CanonicalStream.Token;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;

/// The additional observations recorded in a solved file and checked against a planning binding.
public final class SolveInputs {
  private static final Comparator<Query> POSITIONS =
      Comparator.comparingInt(Query::x).thenComparingInt(Query::y).thenComparingInt(Query::z);
  private static final Comparator<Area> AREAS =
      Comparator.comparing(Area::element, CodePointOrder.INSTANCE)
          .thenComparing(Area::member, CodePointOrder.INSTANCE);
  private static final Pattern AREA_PATH =
      Pattern.compile("[a-z][a-z0-9_]*(?:\\[(0|[1-9][0-9]*)\\]\\.[a-z][a-z0-9_]*)?");

  private SolveInputs() {}

  /// A marked box and its member path on another bound extension element.
  public record Area(String element, String kind, String member, EditorResult.Box box) {}

  /// Which projection is visible at one queried position.
  public enum Read {
    BIOME("biome"),
    ENTITY("entity"),
    STATE("state");

    private final String wire;

    Read(String wire) {
      this.wire = wire;
    }
  }

  /// The deterministic key for a distinct world query.
  public record Query(int x, int y, int z, Read read) implements Comparable<Query> {
    @Override
    public int compareTo(Query other) {
      int order = POSITIONS.compare(this, other);
      return order == 0 ? read.compareTo(other.read) : order;
    }

    /// Encodes the observed value with its replay key.
    public JsonValue entry(JsonValue value) {
      return new JsonArray(List.of(new JsonString(read.wire), encode(x, y, z), value));
    }
  }

  /// Encodes a known cell's block and exactly the properties supplied by the stored snapshot.
  public static JsonArray state(CapturedWorld.State state) {
    var properties = new LinkedHashMap<String, JsonValue>();
    state.properties().forEach((key, value) -> properties.put(key, new JsonString(value)));
    return new JsonArray(List.of(new JsonString(state.block()), new JsonObject(properties)));
  }

  /// Projects other elements of the solver's kinds using only binding values.
  public static List<Area> areas(
      EditorResult.SolvedBinding binding, String target, List<String> kinds) {
    var declarations = new LinkedHashMap<String, Map<String, EditorResult.Kind>>();
    var scope = Set.copyOf(kinds);
    for (EditorResult.Kind kind : binding.metadata().kinds()) {
      if (scope.contains(kind.name())) {
        declarations
            .computeIfAbsent(kind.name(), _ -> new LinkedHashMap<>())
            .put(kind.component(), kind);
      }
    }

    var areas = new ArrayList<Area>();
    for (EditorResult.Element element : binding.elements()) {
      if (element.name().equals(target)
          || element.component().equals("kernel")
          || !scope.contains(element.kind())) continue;
      var byComponent = Objects.requireNonNull(declarations.get(element.kind()));
      var kind = Objects.requireNonNull(byComponent.get(element.component()));
      for (var declaration : kind.peerAreas().entrySet()) {
        String member = declaration.getKey();
        var value = element.members().get(member);
        if (value == null) continue;
        if (declaration.getValue().isEmpty()) areas.add(area(element, member, value.value()));
        else addRecordAreas(areas, element, declaration, (JsonArray) value.value());
      }
    }
    areas.sort(AREAS);
    return List.copyOf(areas);
  }

  /// Includes the original record index, even when preceding records had no projected fields.
  private static void addRecordAreas(
      List<Area> areas,
      EditorResult.Element element,
      Map.Entry<String, List<String>> declaration,
      JsonArray records) {
    int index = 0;
    for (JsonValue value : records.elements()) {
      var record = (JsonObject) value;
      for (String field : declaration.getValue()) {
        JsonValue box = record.members().get(field);
        if (box != null) {
          String path = declaration.getKey() + "[" + index + "]." + field;
          areas.add(area(element, path, box));
        }
      }
      index++;
    }
  }

  /// Converts bound geometry without relying on the text layout of the source.
  private static Area area(EditorResult.Element element, String path, JsonValue value) {
    var box = (JsonObject) value;
    var min = position(Objects.requireNonNull(box.members().get("min")));
    var max = position(Objects.requireNonNull(box.members().get("max")));
    return new Area(element.name(), element.kind(), path, box(min, max));
  }

  /// Encodes the area scope, even when its projection is empty.
  public static JsonArray areaObservation(List<String> kinds, List<Area> areas) {
    return new JsonArray(List.of(encodeKinds(kinds), encodeAreas(areas)));
  }

  static JsonArray encodeKinds(List<String> kinds) {
    return new JsonArray(kinds.stream().<JsonValue>map(JsonString::new).toList());
  }

  static JsonArray encodeAreas(List<Area> areas) {
    return new JsonArray(areas.stream().<JsonValue>map(SolveInputs::encode).toList());
  }

  /// Encodes an area with its identity and its ordered corners.
  private static JsonArray encode(Area area) {
    return new JsonArray(
        List.of(
            new JsonString(area.element()),
            new JsonString(area.kind()),
            new JsonString(area.member()),
            encodeBox(area.box())));
  }

  static void require(CanonicalStream input, Token expected) throws NotCanonical {
    if (input.next() != expected) throw invalid();
  }

  /// The scope and typed projection of a peer-area observation in the captured order.
  public record AreaObservation(List<String> kinds, List<Area> boxes) {
    /// Keeps the declaration scope and boxes independent of the reader.
    public AreaObservation {
      kinds = List.copyOf(kinds);
      boxes = List.copyOf(boxes);
    }

    /// Compares the projection for this particular target, even when a file is shared.
    public boolean matches(EditorResult.SolvedBinding binding, String target) {
      return boxes.equals(areas(binding, target, kinds));
    }
  }

  /// Reads the scope and rows after the caller has consumed the observation's opening array.
  public static AreaObservation readAreas(CanonicalStream input) throws NotCanonical {
    var kinds = readKinds(input);
    var boxes = readAreaRows(input, kinds);
    require(input, Token.END_ARRAY);
    return new AreaObservation(List.copyOf(kinds), boxes);
  }

  /// Keeps the declared kind scope in wire order so it can be retained exactly.
  static Set<String> readKinds(CanonicalStream input) throws NotCanonical {
    require(input, Token.START_ARRAY);
    var kinds = new LinkedHashSet<String>();
    String previous = "";
    for (Token kind = input.next(); kind != Token.END_ARRAY; kind = input.next()) {
      if (kind != Token.STRING) throw invalid();
      String name = new Name(input.string()).text();
      if (CodePointOrder.INSTANCE.compare(previous, name) >= 0) throw invalid();
      kinds.add(name);
      previous = name;
    }
    if (kinds.isEmpty()) throw invalid();
    return kinds;
  }

  /// An element's ordered paths must all describe the same kind in the captured scope.
  static List<Area> readAreaRows(CanonicalStream input, Set<String> kinds) throws NotCanonical {
    var previousArea = new Area("", "", "", new EditorResult.Box(0, 0, 0, 0, 0, 0));
    var boxes = new ArrayList<Area>();
    require(input, Token.START_ARRAY);
    for (Token row = input.next(); row != Token.END_ARRAY; row = input.next()) {
      if (row != Token.START_ARRAY) throw invalid();
      var entry = exact(input.value(), 4);
      var area =
          new Area(
              name(entry.get(0)),
              name(entry.get(1)),
              areaPath(entry.get(2)),
              readBox(entry.get(3)));
      if (!kinds.contains(area.kind()) || AREAS.compare(previousArea, area) >= 0) throw invalid();
      if (area.element().equals(previousArea.element()) && !area.kind().equals(previousArea.kind()))
        throw invalid();
      previousArea = area;
      boxes.add(area);
    }
    return List.copyOf(boxes);
  }

  /// Accepts legacy bare names and validates canonical indexed paths before replay.
  private static String areaPath(JsonValue value) {
    String path = text(value);
    var match = AREA_PATH.matcher(path);
    if (!match.matches()) throw invalid();
    if (match.start(1) >= 0) Integer.parseInt(path, match.start(1), match.end(1), 10);
    return path;
  }

  private static JsonArray encode(long x, long y, long z) {
    return new JsonArray(List.of(new JsonInteger(x), new JsonInteger(y), new JsonInteger(z)));
  }

  /// Uses the same corner order for a query's subject and for a declared area.
  static JsonArray encodeBox(EditorResult.Box box) {
    return new JsonArray(
        List.of(
            encode(box.minX(), box.minY(), box.minZ()),
            encode(box.maxX(), box.maxY(), box.maxZ())));
  }

  static EditorResult.Box readBox(JsonValue value) {
    var corners = exact(value, 2);
    return box(position(corners.getFirst()), position(corners.getLast()));
  }

  static Box spatialBox(EditorResult.Box box) {
    return new Box(
        new Position(box.minX(), box.minY(), box.minZ()),
        new Position(box.maxX(), box.maxY(), box.maxZ()));
  }

  private static EditorResult.Box box(Position min, Position max) {
    var box = new EditorResult.Box(min.x(), min.y(), min.z(), max.x(), max.y(), max.z());
    requireBox(box);
    return box;
  }

  static void requireBox(EditorResult.Box box) {
    if (box.minX() > box.maxX() || box.minY() > box.maxY() || box.minZ() > box.maxZ())
      throw invalid();
  }

  private static Position position(JsonValue value) {
    var axes = exact(value, 3);
    return new Position(integer(axes.get(0)), integer(axes.get(1)), integer(axes.get(2)));
  }

  private static List<JsonValue> exact(JsonValue value, int length) {
    var values = ((JsonArray) value).elements();
    if (values.size() != length) throw invalid();
    return values;
  }

  private static String name(JsonValue value) {
    return new Name(text(value)).text();
  }

  private static String text(JsonValue value) {
    return ((JsonString) value).value();
  }

  private static long integer(JsonValue value) {
    return ((JsonInteger) value).value();
  }

  static IllegalArgumentException invalid() {
    return new IllegalArgumentException("invalid solver inputs");
  }
}
