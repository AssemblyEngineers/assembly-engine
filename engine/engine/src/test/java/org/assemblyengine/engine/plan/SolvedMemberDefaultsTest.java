package org.assemblyengine.engine.plan;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.plan.element.SolvedData;
import org.junit.jupiter.api.Test;

/// Checks member fallback evidence independently of the worker and its solver.
class SolvedMemberDefaultsTest {
  private static final String COMPONENT = "fixture.routes";
  private static final String TARGET = "rail";
  private static final String ANSWER = "answer";
  private static final Place.Position AT = new Place.Position("design.ae", 1, 1);
  private static final EditorResult.SiteConstraints CONSTRAINTS =
      new EditorResult.SiteConstraints(new EditorResult.Box(0, 0, 0, 1, 1, 1), Map.of());

  @Test
  void replayComparesTheEffectiveChoiceIndexOnlyWithinTheSolveScope() {
    var original = binding(List.of("slow", "fast"), "fast", true);
    var reordered = binding(List.of("fast", "slow"), "fast", true);
    var sameIndex = binding(List.of("fast", "slow"), "slow", true);
    var unrelated = binding(List.of("slow", "fast"), "fast", false);
    var stored = read("[[[\"bridge\",\"mode\"],\"CHOICE\",1]]").orElseThrow();

    assertTrue(SolvedContext.matches(original, TARGET, ANSWER, stored));
    assertTrue(SolvedContext.matches(sameIndex, TARGET, ANSWER, stored));
    assertFalse(SolvedContext.matches(reordered, TARGET, ANSWER, stored));
    assertFalse(SolvedContext.matches(unrelated, TARGET, ANSWER, stored));

    var legacy =
        SolvedData.read(SolvedData.write(SolvedContext.of(original, TARGET, ANSWER), new byte[0]))
            .orElseThrow();
    assertTrue(SolvedContext.matches(reordered, TARGET, ANSWER, legacy));
  }

  @Test
  void anElementOrFileDefaultHoldsWhileTheKindDeclaresTheSameOne() {
    var rows =
        read("[[[\"rail\",\"peer\"],\"ELEMENT\",\"bridge\"],"
                + "[[\"rail\",\"raw\"],\"DATA_FILE\",\"fixture.routes:raw\"]]")
            .orElseThrow();
    var unset = read("[[[\"rail\",\"peer\"],\"ELEMENT\",null]]").orElseThrow();

    assertTrue(SolvedContext.matches(naming("bridge", "fixture.routes:raw"), TARGET, ANSWER, rows));
    assertFalse(SolvedContext.matches(naming("other", "fixture.routes:raw"), TARGET, ANSWER, rows));
    assertFalse(
        SolvedContext.matches(naming("bridge", "fixture.routes:new"), TARGET, ANSWER, rows));
    assertTrue(SolvedContext.matches(naming("", ""), TARGET, ANSWER, unset));
    assertFalse(SolvedContext.matches(naming("bridge", ""), TARGET, ANSWER, unset));
  }

  @Test
  void readsOnlyWellTypedAndStrictlyOrderedEvidence() {
    String number = "[[\"bridge\",\"profile\",\"grade\"],\"NUMBER\",[-3,2]]";
    String integer = "[[\"rail\",\"width\"],\"INTEGER\",3]";
    assertTrue(read("[" + number + "," + integer + "]").isPresent());
    for (String invalid :
        List.of(
            "null",
            "[]",
            "[" + integer + "," + number + "]",
            "[" + integer + "," + integer + "]",
            "[[[\"rail\"],\"INTEGER\",3]]",
            "[[[\"rail\",\"bad-name\"],\"INTEGER\",3]]",
            "[[[\"rail\",\"width\"],\"INTEGER\",\"3\"]]",
            "[[[\"rail\",\"width\"],\"BOX\",null]]",
            "[[[\"rail\",\"mode\"],\"CHOICE\",-1]]",
            "[[[\"rail\",\"mode\"],\"CHOICE\",2147483648]]",
            "[[[\"rail\",\"grade\"],\"NUMBER\",[2,4]]]",
            "[[[\"rail\",\"grade\"],\"NUMBER\",[1,0]]]")) {
      assertTrue(read(invalid).isEmpty(), invalid);
    }
  }

  private static Optional<SolvedData.Envelope> read(String rows) {
    String context =
        "{\"bounds\":[[0,0,0],[1,1,1]],\"groups\":[],\"member\":\"answer\",\"memberDefaults\":"
            + rows
            + ",\"protections\":[]}";
    return SolvedData.read(SolvedData.write(context.getBytes(StandardCharsets.UTF_8), new byte[0]));
  }

  private static EditorResult.SolvedBinding binding(
      List<String> choices, String defaultWord, boolean linked) {
    var mode =
        new EditorResult.MemberPresentation(
            new JsonObject(Map.of("default", new JsonString(defaultWord))), Map.of());
    var kind =
        new EditorResult.Kind(
            COMPONENT,
            "route",
            Map.of(ANSWER, "DATA_FILE", "peer", "ELEMENT", "mode", "CHOICE"),
            List.of(),
            List.of(),
            Optional.empty(),
            Set.of(ANSWER, "peer", "mode"),
            Map.of("mode", choices),
            Map.of(),
            Optional.of(Set.of(ANSWER)),
            Map.of(),
            new EditorResult.Presentation(Map.of("mode", mode), List.of()));
    var members =
        linked
            ? Map.of("peer", new EditorResult.Value(new JsonString("bridge"), AT, AT))
            : Map.<String, EditorResult.Value>of();
    return new EditorResult.SolvedBinding(
        new EditorResult.Metadata(List.of(kind), Map.of(), List.of()),
        List.of(COMPONENT),
        CONSTRAINTS,
        List.of(element(TARGET, members), element("bridge", Map.of())),
        List.of());
  }

  /// A site whose kind gives an element member and a data file member the defaults named, each of
  /// them none when empty.
  private static EditorResult.SolvedBinding naming(String peer, String raw) {
    var members = new LinkedHashMap<String, EditorResult.MemberPresentation>();
    for (var named : Map.of("peer", peer, "raw", raw).entrySet()) {
      Map<String, JsonValue> facts =
          named.getValue().isEmpty()
              ? Map.of()
              : Map.of("default", new JsonString(named.getValue()));
      members.put(
          named.getKey(), new EditorResult.MemberPresentation(new JsonObject(facts), Map.of()));
    }
    var kind =
        new EditorResult.Kind(
            COMPONENT,
            "route",
            Map.of(ANSWER, "DATA_FILE", "peer", "ELEMENT", "raw", "DATA_FILE"),
            List.of(),
            List.of(),
            Optional.empty(),
            Set.of(ANSWER, "peer", "raw"),
            Map.of(),
            Map.of(),
            Optional.of(Set.of(ANSWER)),
            Map.of(),
            new EditorResult.Presentation(members, List.of()));
    return new EditorResult.SolvedBinding(
        new EditorResult.Metadata(List.of(kind), Map.of(), List.of()),
        List.of(COMPONENT),
        CONSTRAINTS,
        List.of(element(TARGET, Map.of()), element("bridge", Map.of())),
        List.of());
  }

  private static EditorResult.Element element(
      String name, Map<String, EditorResult.Value> members) {
    return new EditorResult.Element(
        name, "route", COMPONENT, AT, AT, AT, AT, Optional.empty(), Optional.empty(), members);
  }
}
