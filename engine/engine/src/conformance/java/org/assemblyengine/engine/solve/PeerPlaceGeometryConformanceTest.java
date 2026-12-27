package org.assemblyengine.engine.solve;

import static org.assemblyengine.engine.plan.SolverInputSites.array;
import static org.assemblyengine.engine.plan.SolverInputSites.parse;
import static org.assemblyengine.engine.plan.SolverInputSites.text;
import static org.assemblyengine.engine.solve.PeerPlaceSites.AT;
import static org.assemblyengine.engine.solve.PeerPlaceSites.COMPONENT;
import static org.assemblyengine.engine.solve.PeerPlaceSites.binding;
import static org.assemblyengine.engine.solve.PeerPlaceSites.element;
import static org.assemblyengine.engine.solve.PeerPlaceSites.kind;
import static org.assemblyengine.engine.solve.PeerPlaceSites.object;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.editor.EditorResult;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;

/// Projects the complete subject and candidate places for all geometry cases and their replays.
class PeerPlaceGeometryConformanceTest {
  private static final Map<String, JsonValue> DEFAULTS =
      parse("{\"subject\":{\"path\":[[0,0,0]]},\"boxes\":[[[0,0,0],[0,0,0]]]}").members();

  @TestFactory
  List<DynamicTest> everyGeometryCase() throws IOException {
    return PeerPlaceSites.cases("geometry.jsonl", PeerPlaceGeometryConformanceTest::run);
  }

  /// Keep the original boxes on replay, even when the subject or its declaration changes.
  private static void run(Map<String, JsonValue> row) {
    var boxes =
        array(row.getOrDefault("boxes", DEFAULTS.get("boxes"))).stream()
            .map(SolveInputs::readBox)
            .toList();
    var before = answer(row, boxes);
    assertEquals(names(row, "answer"), before);
    if (!row.containsKey("after")) return;
    var next = new LinkedHashMap<>(row);
    next.putAll(object(row, "after"));
    var after = answer(next, boxes);
    assertEquals(names(row, "replay"), after);
    // A changed written member changes the fixture's own digest even when the name stays.
    var changed =
        !before.equals(after)
            || before.stream()
                .anyMatch(name ->
                    !object(row, "candidates")
                        .get(name)
                        .equals(object(next, "candidates").get(name)));
    assertEquals(text(row.get("state")), changed ? "stale" : "current");
  }

  private static List<String> names(Map<String, JsonValue> row, String key) {
    return array(row.get(key)).stream().map(value -> text(value)).toList();
  }

  /// The full candidate set is rebuilt for every pass. Unknowns match even when the query is empty.
  private static List<String> answer(Map<String, JsonValue> row, List<EditorResult.Box> boxes) {
    var trace = kind(row, "trace");
    boolean mark = row.containsKey("subjectDefaults") || row.containsKey("subjectReach");
    var subjectKind = mark ? kind(row, "mark") : trace;
    var subject =
        element(
            subjectKind, "current", object(row.containsKey("subject") ? row : DEFAULTS, "subject"));
    var elements = new ArrayList<EditorResult.Element>();
    elements.add(subject);
    object(row, "candidates")
        .forEach(
            (name, values) -> elements.add(element(trace, name, ((JsonObject) values).members())));
    var kinds = mark ? List.of(trace, subjectKind) : List.of(trace);
    var binding = binding(row, kinds, elements);
    var query = PeerPlaces.place(binding, subjectKind, subject).query(boxes);
    return elements.stream()
        .skip(1)
        .filter(peer -> query.meets(PeerPlaces.place(binding, trace, peer)))
        .map(EditorResult.Element::name)
        .sorted(CodePointOrder.INSTANCE)
        .toList();
  }

  @Test
  void rawBoxesAreCanonicalAndStayUnexpandedForTheNextQuestion() {
    var row =
        parse(
                """
                {"geometry":{"path":"POSITIONS","pad":"BOX","at":"INTEGERS"},"reach":[2,5,1],
                 "subject":{"path":[[5,0,0],[3,0,0],[5,0,0],[5,0,0]],
                            "pad":[[0,2,0],[1,2,0]],"at":[0,0,0]}}
                """)
            .members();
    var trace = kind(row, "trace");
    var subject = element(trace, "current", object(row, "subject"));
    var place = PeerPlaces.place(binding(row, List.of(trace), List.of(subject)), trace, subject);
    var raw = place.raw().orElseThrow();
    assertEquals(
        List.of(
            new EditorResult.Box(0, 0, 0, 0, 0, 0),
            new EditorResult.Box(3, 0, 0, 5, 0, 0),
            new EditorResult.Box(5, 0, 0, 5, 0, 0),
            new EditorResult.Box(0, 2, 0, 1, 2, 0)),
        raw);
    assertEquals(
        place.geometry().orElseThrow().expanded(), place.query(raw).expanded().orElseThrow());
  }

  @Test
  void aKnownPlaceRequiresReadableGeometryAndEveryDistance() {
    var row = parse("{\"distances\":[\"span\"],\"lists\":[\"radii\"]}").members();
    var trace = kind(row, "trace");
    for (String values :
        List.of(
            "{\"path\":[[0,0,0]],\"span\":-1,\"radii\":[]}",
            "{\"path\":[[0,0,0]],\"span\":1,\"radii\":[-1]}",
            "{\"path\":[[0,0,0]],\"span\":1,\"radii\":\"bad\"}",
            "{\"path\":[[0,0,0]],\"span\":\"bad\",\"radii\":[]}",
            "{\"path\":[[0,0,0]],\"radii\":[]}",
            "{\"path\":[[0,0]],\"span\":1,\"radii\":[]}",
            "{\"path\":[[0,0,0],[4,0,0,1]],\"span\":1,\"radii\":[]}",
            "{\"path\":[[0,0,0]],\"span\":9223372036854775807,\"radii\":[1]}",
            "{\"path\":[[0,0,0]],\"span\":1,\"radii\":[],\"link\":[]}",
            "{\"path\":[[0,0,0]],\"span\":1,\"radii\":[],\"parts\":[1]}")) {
      var subject = element(trace, "current", parse(values).members());
      var place = PeerPlaces.place(binding(row, List.of(trace), List.of(subject)), trace, subject);
      assertTrue(place.raw().isEmpty(), values);
      assertTrue(place.query(List.of()).meets(place), values);
    }
  }

  @Test
  void anUncoveredRecordReferenceRemainsBroadEvenWithCoveredTopLevelReferences() {
    var row = parse("{\"covered\":[\"link\",\"supports\"]}").members();
    var trace = kind(row, "trace");
    var subject =
        element(
            trace,
            "current",
            parse(
                    """
                    {"path":[[40,0,0]],"link":"base","supports":["base"],"parts":[{}]}
                    """)
                .members());
    var withReference =
        element(
            trace,
            "other",
            parse(
                    """
                    {"path":[[40,0,0]],"link":"base","supports":["base"],"parts":[{"link":"base"}]}
                    """)
                .members());
    var site = binding(row, List.of(trace), List.of(subject, withReference));
    var known = PeerPlaces.place(site, trace, subject);
    assertFalse(known.raw().isEmpty());
    var unknown = PeerPlaces.place(site, trace, withReference);
    assertTrue(unknown.raw().isEmpty());
    assertTrue(known.query(List.of()).meets(unknown));
  }

  @Test
  void unusedOwnersReadOnlyTheirDefaultAndAmbiguousGroupsGiveNoDistance() {
    var row =
        parse(
                """
                {"distances":["span"],"inherits":{"span":"wide"},"settings":{"wide":7},
                 "settingDefaults":{"wide":3}}
                """)
            .members();
    var trace = kind(row, "trace");
    var subject = element(trace, "current", parse("{\"path\":[[40,0,0]]}").members());
    var site = binding(row, List.of(trace), List.of(subject));
    var group = site.metadata().groups().getFirst();
    var blocks = site.settings();
    var other =
        new EditorResult.Group(
            "fixture.other",
            "style",
            Map.of("wide", "INTEGER"),
            java.util.Set.of("wide"),
            Map.of(),
            Map.of());
    var both = List.of(group, other);
    var mixed = List.of(COMPONENT, "fixture.other");
    assertReach(site, trace, subject, 7);
    assertReach(capture(site, both, site.uses(), blocks), trace, subject, 7);
    assertReach(
        capture(
            site,
            both,
            List.of("fixture.other"),
            List.of(block("fixture.other", new JsonInteger(9)))),
        trace,
        subject,
        3);
    assertReach(capture(site, List.of(group), site.uses(), List.of()), trace, subject, 3);
    assertUnknown(capture(site, both, mixed, blocks), trace, subject);
    var different =
        new EditorResult.Group(
            "fixture.other",
            "style",
            Map.of("different", "INTEGER"),
            java.util.Set.of("different"),
            Map.of(),
            Map.of());
    assertUnknown(capture(site, List.of(group, different), mixed, blocks), trace, subject);
    assertUnknown(capture(site, List.of(group, group), site.uses(), blocks), trace, subject);
    assertUnknown(
        capture(site, List.of(group), site.uses(), List.of(blocks.getFirst(), blocks.getFirst())),
        trace,
        subject);
    var wrong =
        new EditorResult.Group(
            COMPONENT,
            "style",
            Map.of("wide", "NUMBER"),
            java.util.Set.of("wide"),
            Map.of(),
            Map.of());
    assertUnknown(capture(site, List.of(wrong), site.uses(), blocks), trace, subject);
    for (var invalid : List.of(new JsonInteger(-1), new JsonString("bad"))) {
      assertUnknown(
          capture(site, List.of(group), site.uses(), List.of(block(COMPONENT, invalid))),
          trace,
          subject);
    }
    var explicit = element(trace, "current", parse("{\"path\":[[40,0,0]],\"span\":1}").members());
    assertReach(capture(site, both, mixed, blocks), trace, explicit, 1);
  }

  private static EditorResult.Setting block(String owner, JsonValue value) {
    return new EditorResult.Setting(
        "style", owner, AT, AT, Map.of("wide", new EditorResult.Value(value, AT, AT)));
  }

  /// Changes only the group declarations and settings in an already bound design.
  private static EditorResult.SolvedBinding capture(
      EditorResult.SolvedBinding site,
      List<EditorResult.Group> groups,
      List<String> uses,
      List<EditorResult.Setting> settings) {
    var metadata = new EditorResult.Metadata(site.metadata().kinds(), Map.of(), List.of(), groups);
    return new EditorResult.SolvedBinding(
        metadata, uses, site.constraints(), site.elements(), settings);
  }

  private static void assertReach(
      EditorResult.SolvedBinding site,
      EditorResult.Kind kind,
      EditorResult.Element subject,
      long horizontal) {
    var place = PeerPlaces.place(site, kind, subject);
    assertEquals(horizontal, place.geometry().orElseThrow().reach().horizontal());
    assertFalse(place.query(List.of()).meets(place));
    var origin = element(kind, "origin", parse("{\"path\":[[0,0,0]],\"span\":0}").members());
    var query =
        PeerPlaces.place(site, kind, origin).query(List.of(new EditorResult.Box(0, 0, 0, 0, 0, 0)));
    assertFalse(query.meets(place));
  }

  private static void assertUnknown(
      EditorResult.SolvedBinding site, EditorResult.Kind kind, EditorResult.Element subject) {
    var place = PeerPlaces.place(site, kind, subject);
    assertTrue(place.raw().isEmpty());
    assertTrue(place.query(List.of()).meets(place));
  }
}
