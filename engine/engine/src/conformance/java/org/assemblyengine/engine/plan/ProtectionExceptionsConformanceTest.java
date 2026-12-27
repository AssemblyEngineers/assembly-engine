package org.assemblyengine.engine.plan;

import static org.assemblyengine.engine.plan.SolverInputSites.array;
import static org.assemblyengine.engine.plan.SolverInputSites.binding;
import static org.assemblyengine.engine.plan.SolverInputSites.parse;
import static org.assemblyengine.engine.plan.SolverInputSites.position;
import static org.assemblyengine.engine.plan.SolverInputSites.text;
import static org.assemblyengine.engine.plan.SolverInputSites.world;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonBoolean;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.editor.EditorResult.ProtectionsRead;
import org.assemblyengine.engine.editor.EditorResult.SolveState;
import org.assemblyengine.engine.language.Site;
import org.assemblyengine.engine.plan.element.SolvedData;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;

/// Checks which changes to a site's protections make a solved file stale, and what a solve records
/// of them.
class ProtectionExceptionsConformanceTest {
  private static final Path CASES =
      Path.of(System.getProperty("assembly.fixtureRoot"), "protection-exceptions", "cases.jsonl");
  private static final String ELEMENT = "current";
  private static final String KIND = "cut";
  private static final String MEMBER = "solved";
  private static final String DATA = "data/solution.bin";
  private static final int LIMIT = 128;

  @TestFactory
  List<DynamicTest> checksEveryProtectionCase() throws IOException {
    var lines = Files.readAllLines(CASES, StandardCharsets.UTF_8);
    assertFalse(lines.isEmpty());
    var tests = new ArrayList<DynamicTest>();
    for (String line : lines) {
      var fields = parse(line).members();
      tests.add(DynamicTest.dynamicTest(text(fields.get("id")), () -> run(fields)));
    }
    return tests;
  }

  /// A row with `asked` states what a solve of the `before` protections records. A row without it
  /// holds the context of a file an earlier solve wrote. Both are judged against `after`.
  private static void run(Map<String, JsonValue> row) {
    String context = text(row.get("context"));
    if (row.get("asked") instanceof JsonBoolean asked) {
      var before = bound(row.get("before"));
      var observed =
          row.get("newElement") == JsonBoolean.TRUE
              ? new JsonObject(
                  Map.of(
                      "protectionsForNewElement",
                      Engine.newElementProtectionRows(before.constraints())))
              : new JsonObject(Map.of());
      byte[] recorded =
          SolvedContext.of(
              before,
              ELEMENT,
              MEMBER,
              observed,
              asked == JsonBoolean.TRUE ? ProtectionsRead.ASKED : ProtectionsRead.NOT_ASKED);
      assertEquals(context, new String(recorded, StandardCharsets.UTF_8));
    }

    var files =
        Map.of(DATA, SolvedData.write(context.getBytes(StandardCharsets.UTF_8), new byte[] {7}));
    var prepared =
        SolvedPreflight.forPlan(
            site(), files, bound(row.get("after")), world(new JsonArray(List.of())), null);
    SolveState expected =
        switch (text(row.get("status"))) {
          case "fresh" -> SolveState.CURRENT;
          case "stale" -> SolveState.STALE;
          default -> throw new IllegalArgumentException("unexpected outcome");
        };

    assertEquals(
        expected == SolveState.STALE ? Map.of(ELEMENT, Cause.STALE) : Map.of(),
        prepared.failures());
  }

  /// The binding of a site whose protections are the rows of name, corners and allowed names.
  private static EditorResult.SolvedBinding bound(JsonValue rows) {
    var protections = new TreeMap<String, EditorResult.Box>(CodePointOrder.INSTANCE);
    var allows = new TreeMap<String, Set<String>>(CodePointOrder.INSTANCE);
    for (JsonValue value : array(rows)) {
      var row = array(value);
      var corners = array(row.get(1));
      String name = text(row.getFirst());
      protections.put(name, box(position(corners.getFirst()), position(corners.getLast())));
      if (row.getLast() != JsonNull.NULL) {
        allows.put(
            name,
            array(row.getLast()).stream().map(SolverInputSites::text).collect(Collectors.toSet()));
      }
    }
    var constraints =
        new EditorResult.SiteConstraints(
            new EditorResult.Box(-LIMIT, -LIMIT, -LIMIT, LIMIT, LIMIT, LIMIT),
            protections,
            Optional.empty(),
            Optional.empty(),
            allows);

    return binding(new JsonArray(List.of()), ELEMENT, KIND, MEMBER, constraints);
  }

  private static EditorResult.Box box(Position min, Position max) {
    return new EditorResult.Box(min.x(), min.y(), min.z(), max.x(), max.y(), max.z());
  }

  /// One element of the solved kind, whose member names the file under test.
  private static Site site() {
    var element =
        new Site.Extension(
            ELEMENT,
            new Place.Position("design.ae", 1, 1),
            "fixture.areas",
            KIND,
            Map.of(MEMBER, new Site.MemberValue.DataFileValue(DATA)),
            Map.of());
    var bounds = new Box(new Position(-LIMIT, -LIMIT, -LIMIT), new Position(LIMIT, LIMIT, LIMIT));
    return new Site(
        "minecraft:overworld", bounds, List.of(), List.of(element), List.of(), List.of());
  }
}
