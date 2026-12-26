package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.assemblyengine.authoring.OfferedSolver;
import org.assemblyengine.authoring.api.ElementArea;
import org.assemblyengine.authoring.api.ElementAreaPath;
import org.assemblyengine.authoring.api.SolverDeclaration;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonBoolean;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.plan.element.SolvedData;
import org.assemblyengine.engine.solve.SolveInputs;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.serve.ToolBinding;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;

/// Replays peer area fixtures through the registration API and the solver input projection.
class SolverPeerAreasConformanceTest {
  private static final Path FIXTURES =
      Path.of(System.getProperty("assembly.fixtureRoot"), "solver-peer-areas");
  private static final Place.Position AT = new Place.Position("design.ae", 1, 1);
  private static final JsonArray EMPTY = new JsonArray(List.of());
  private static final JsonArray ORIGIN =
      new JsonArray(List.of(new JsonInteger(0), new JsonInteger(0), new JsonInteger(0)));

  @TestFactory
  List<DynamicTest> checksEveryPeerAreaCase() throws IOException {
    var tests = new ArrayList<DynamicTest>();
    try (var files = Files.list(FIXTURES)) {
      for (Path directory : files.filter(Files::isDirectory).sorted().toList()) {
        List<String> lines =
            Files.readAllLines(directory.resolve("cases.jsonl"), StandardCharsets.UTF_8);
        assertFalse(lines.isEmpty(), directory.toString());
        for (String line : lines) {
          var row = parse(line);
          tests.add(DynamicTest.dynamicTest(text(row.get("id")), () -> check(row)));
        }
      }
    }
    assertFalse(tests.isEmpty());
    return tests;
  }

  private static void check(Map<String, JsonValue> row) {
    if (row.containsKey("operation")) {
      checkApi(row);
      return;
    }
    List<String> kinds =
        row.containsKey("kinds")
            ? names(row.get("kinds")).stream().sorted().toList()
            : List.of("earthwork");
    if (row.containsKey("queries")) {
      checkIntersections(row, kinds);
      return;
    }
    var scope = new JsonArray(kinds.stream().<JsonValue>map(JsonString::new).toList());
    var saved = new JsonArray(List.of(scope, row.get("saved")));
    String status = text(row.get("status"));
    if (status.equals("invalid")) {
      assertTrue(SolvedData.read(SolvedData.write(savedContext(saved), new byte[0])).isEmpty());
      return;
    }

    String target = text(row.get("target"));
    var captured = binding(row.get("elements"), row.get("roles"));
    var projection = SolveInputs.areas(captured, target, kinds);
    assertEquals(saved, SolveInputs.areaObservation(kinds, projection));

    byte[] context =
        row.containsKey("reads")
            ? savedByWorker(captured, target, kinds, names(row.get("reads")))
            : savedContext(saved);
    var envelope = SolvedData.read(SolvedData.write(context, new byte[0])).orElseThrow();
    var observed = envelope.areas().orElseThrow();
    assertEquals(saved, SolveInputs.areaObservation(observed.kinds(), observed.boxes()));
    assertTrue(observed.matches(captured, target));

    var plan =
        binding(
            row.getOrDefault("afterElements", row.get("elements")),
            row.getOrDefault("afterRoles", row.get("roles")));
    assertEquals(status.equals("fresh"), observed.matches(plan, target));
  }

  /// Checks the API result, minimal stored evidence and replay against independent fixture rows.
  private static void checkIntersections(Map<String, JsonValue> row, List<String> kinds) {
    String target = text(row.get("target"));
    var captured = binding(row.get("elements"), row.get("roles"));
    var calls = ((JsonArray) row.get("queries")).elements();
    var expected = expectedIntersections(row.get("saved"));
    var problem = workerProblem(captured, target, kinds);
    var answer = new Name("answer");
    for (JsonValue raw : calls) {
      var subjects = subjects(raw);
      var actual = problem.intersectingAreaPaths(subjects);
      assertEquals(expected.get(Set.copyOf(subjects)), actual);
      assertThrows(UnsupportedOperationException.class, actual::clear);
    }
    byte[] context = problem.context(answer);
    var reversed = workerProblem(captured, target, kinds);
    for (JsonValue raw : calls.reversed()) reversed.intersectingAreaPaths(subjects(raw));
    assertArrayEquals(context, reversed.context(answer));

    var observed = parse(new String(context, StandardCharsets.UTF_8));
    var scope = new JsonArray(kinds.stream().<JsonValue>map(JsonString::new).toList());
    assertEquals(
        new JsonArray(List.of(scope, row.get("saved"))), observed.get("areaIntersections"));
    assertFalse(observed.containsKey("areas"));
    assertFalse(observed.containsKey("world"));
    var saved = SolvedData.read(SolvedData.write(context, new byte[0])).orElseThrow();
    assertTrue(saved.areaIntersectionsMatch(captured, target));

    var plan =
        binding(
            row.getOrDefault("afterElements", row.get("elements")),
            row.getOrDefault("afterRoles", row.get("roles")));
    assertEquals(
        text(row.get("status")).equals("fresh"), saved.areaIntersectionsMatch(plan, target));
  }

  private static Map<Set<Box>, List<ElementAreaPath>> expectedIntersections(JsonValue raw) {
    var results = new LinkedHashMap<Set<Box>, List<ElementAreaPath>>();
    for (JsonValue entry : ((JsonArray) raw).elements()) {
      var fields = ((JsonArray) entry).elements();
      var peers =
          ((JsonArray) fields.getLast())
              .elements().stream().map(SolverPeerAreasConformanceTest::areaPath).toList();
      results.put(Set.copyOf(subjects(fields.getFirst())), peers);
    }
    return results;
  }

  private static ElementAreaPath areaPath(JsonValue raw) {
    var fields = ((JsonArray) raw).elements();
    String path = text(fields.get(2));
    int index = path.indexOf('[');
    var area =
        new ElementArea(
            new Name(text(fields.get(0))),
            new Name(text(fields.get(1))),
            new Name(index < 0 ? path : path.substring(0, index)),
            spatialBox(fields.get(3)));
    return new ElementAreaPath(area, path);
  }

  private static List<Box> subjects(JsonValue raw) {
    return ((JsonArray) raw)
        .elements().stream().map(SolverPeerAreasConformanceTest::spatialBox).toList();
  }

  private static Box spatialBox(JsonValue raw) {
    var corners = ((JsonArray) raw).elements();
    return new Box(position(corners.getFirst()), position(corners.getLast()));
  }

  private static Position position(JsonValue raw) {
    var p = ((JsonArray) raw).elements();
    return new Position(
        ((JsonInteger) p.get(0)).value(),
        ((JsonInteger) p.get(1)).value(),
        ((JsonInteger) p.get(2)).value());
  }

  /// Frames fixture observations with valid constraints for the same reader that planning uses.
  private static byte[] savedContext(JsonArray areas) {
    return CanonicalJson.write(
        new JsonObject(
            Map.of(
                "areas", areas,
                "bounds", new JsonArray(List.of(ORIGIN, ORIGIN)),
                "groups", EMPTY,
                "member", new JsonString("answer"),
                "protections", EMPTY,
                "world", EMPTY)));
  }

  /// Runs the requested read order through the same capture builder a solver uses.
  private static byte[] savedByWorker(
      EditorResult.SolvedBinding capture, String target, List<String> kinds, List<String> reads) {
    var problem = workerProblem(capture, target, kinds);
    for (String read : reads) {
      switch (read) {
        case "otherAreas" -> problem.otherAreas();
        case "otherAreaPaths" -> problem.otherAreaPaths();
        default -> throw new AssertionError(read);
      }
    }
    return problem.context(new Name("answer"));
  }

  private static WorkerProblem workerProblem(
      EditorResult.SolvedBinding capture, String target, List<String> kinds) {
    var peer = capture.elements().getFirst();
    var current =
        new EditorResult.Element(
            target,
            peer.kind(),
            peer.component(),
            AT,
            AT,
            AT,
            AT,
            Optional.empty(),
            Optional.empty(),
            Map.of());
    var elements = new ArrayList<>(capture.elements());
    elements.add(current);
    var load =
        new EditorResult.RegisteredLoad(
            Map.of(peer.component(), "sha256:" + "0".repeat(64)),
            List.of(peer.component()),
            Optional.empty());

    var own = new EditorResult.Source(new byte[32]);
    var authoring =
        new EditorResult.AuthoringCapture(
            Map.of(),
            Map.of(target, Map.of()),
            Map.of(target, own),
            Map.of(target, own),
            Optional.of(capture.constraints()));
    var facts =
        new ToolBinding.Facts(
            elements, List.of(), Optional.of(List.of()), Optional.of(load), Optional.of(authoring));
    var binding =
        new ToolBinding(
            "fixture",
            Optional.empty(),
            Map.of(),
            Map.of(),
            Optional.of(capture.metadata()),
            facts,
            true);

    var world = Engine.capturedWorld(new EditorResult.WorldSelection.Absent()).orElseThrow();
    var solver =
        new SolverDeclaration(
            new Name("peer_solver"),
            kinds.stream().map(Name::new).toList(),
            (_, _) -> {
              throw new AssertionError("fixture calls the reads directly");
            });
    return WorkerProblem.create(binding, current, world, (removed, _) -> List.copyOf(removed))
        .orElseThrow()
        .forSolver(new OfferedSolver(peer.component(), solver));
  }

  /// The constructor and query operations available to a component at the solver boundary.
  private enum Operation {
    OPTIONAL_ROLE,
    ROLE,
    AREA_PATH
  }

  private static void checkApi(Map<String, JsonValue> row) {
    var operation = Operation.valueOf(text(row.get("operation")));
    JsonValue expected = row.get("expected");
    if (expected.equals(new JsonString("invalid"))) {
      assertThrows(IllegalArgumentException.class, () -> apiValue(operation, row));
    } else {
      assertEquals(expected, apiValue(operation, row));
    }
  }

  private static JsonValue apiValue(Operation operation, Map<String, JsonValue> row) {
    return switch (operation) {
      case OPTIONAL_ROLE -> {
        assertEquals(Member.Type.BOX, Member.Type.valueOf(text(row.get("type"))));
        yield declaration(Member.optional(Member.peerArea(new Name("box"))));
      }
      case ROLE ->
          declaration(
              new Member(
                  new Name("box"),
                  Member.Type.valueOf(text(row.get("type"))),
                  Member.Presence.REQUIRED,
                  List.of(),
                  List.of(),
                  Member.DataFileKind.RAW,
                  true));
      case AREA_PATH -> {
        var corner = new Position(0, 0, 0);
        var area =
            new ElementArea(
                new Name("peer"),
                new Name("earthwork"),
                new Name(text(row.get("member"))),
                new Box(corner, corner));
        var view = new ElementAreaPath(area, text(row.get("path")));
        yield new JsonObject(
            Map.of(
                "member",
                new JsonString(view.area().member().text()),
                "memberPath",
                new JsonString(view.memberPath())));
      }
    };
  }

  private static JsonObject declaration(Member member) {
    return new JsonObject(
        Map.of(
            "presence",
            new JsonString(member.presence().name()),
            "peerArea",
            member.peerArea() ? JsonBoolean.TRUE : JsonBoolean.FALSE));
  }

  /// Supplies the binding values and declarations described by a fixture, without a snapshot.
  private static EditorResult.SolvedBinding binding(JsonValue rows, JsonValue roles) {
    var elements = new ArrayList<EditorResult.Element>();
    var kinds = new LinkedHashMap<String, EditorResult.Kind>();
    for (JsonValue row : ((JsonArray) rows).elements()) {
      var columns = ((JsonArray) row).elements();
      String name = text(columns.get(0));
      String kind = text(columns.get(1));
      String component = text(columns.get(2));
      String key = component + ":" + kind;
      var members = members((JsonObject) columns.get(3));
      elements.add(
          new EditorResult.Element(
              name, kind, component, AT, AT, AT, AT, Optional.empty(), Optional.empty(), members));
      kinds.computeIfAbsent(key, _ -> kind(kind, component, object(roles).get(key)));
    }

    var metadata = new EditorResult.Metadata(List.copyOf(kinds.values()), Map.of(), List.of());
    var box = new EditorResult.Box(0, 0, 0, 0, 0, 0);
    var constraints = new EditorResult.SiteConstraints(box, Map.of());
    return new EditorResult.SolvedBinding(metadata, List.of(), constraints, elements, List.of());
  }

  private static EditorResult.Kind kind(String kind, String component, JsonValue raw) {
    var areaRoles = new LinkedHashMap<String, List<String>>();
    var types = new LinkedHashMap<String, String>();
    var fields = new LinkedHashMap<String, List<EditorResult.Field>>();
    var declaration = object(raw);
    for (String name : names(declaration.get("top"))) {
      areaRoles.put(name, List.of());
      types.put(name, "BOX");
    }
    object(declaration.get("records"))
        .forEach((name, values) -> {
          List<String> marked = names(values);
          areaRoles.put(name, marked);
          types.put(name, "RECORDS");
          fields.put(
              name,
              marked.stream()
                  .map(field -> new EditorResult.Field(field, "BOX", true, List.of()))
                  .toList());
        });
    return new EditorResult.Kind(
        component,
        kind,
        types,
        List.of(),
        List.of(),
        Optional.empty(),
        Set.of(),
        Map.of(),
        fields,
        Optional.empty(),
        areaRoles);
  }

  private static Map<String, EditorResult.Value> members(JsonObject values) {
    var bound = new LinkedHashMap<String, EditorResult.Value>();
    values
        .members()
        .forEach((name, raw) -> bound.put(name, new EditorResult.Value(boundValue(raw), AT, AT)));
    return bound;
  }

  private static JsonValue boundValue(JsonValue raw) {
    var values = ((JsonArray) raw).elements();
    if (!values.isEmpty() && values.getFirst() instanceof JsonArray) return box(raw);
    var records = new ArrayList<JsonValue>();
    for (JsonValue entry : values) {
      var record = new LinkedHashMap<String, JsonValue>();
      object(entry).forEach((name, corners) -> record.put(name, box(corners)));
      records.add(new JsonObject(record));
    }
    return new JsonArray(records);
  }

  private static JsonObject box(JsonValue raw) {
    var corners = ((JsonArray) raw).elements();
    return new JsonObject(Map.of("min", corners.getFirst(), "max", corners.getLast()));
  }

  private static List<String> names(JsonValue value) {
    return value instanceof JsonArray array
        ? array.elements().stream().map(SolverPeerAreasConformanceTest::text).toList()
        : List.of();
  }

  private static Map<String, JsonValue> object(JsonValue value) {
    return value instanceof JsonObject object ? object.members() : Map.of();
  }

  private static Map<String, JsonValue> parse(String line) {
    var result =
        (ReadResult.Accepted) CanonicalJson.readValue(line.getBytes(StandardCharsets.UTF_8));
    return ((JsonObject) result.value()).members();
  }

  private static String text(JsonValue value) {
    return ((JsonString) value).value();
  }
}
