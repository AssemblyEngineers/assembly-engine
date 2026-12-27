package org.assemblyengine.engine.plan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.plan.element.SolvedData;
import org.junit.jupiter.api.Test;

/// Pins the canonical context of a captured binding.
class SolvedContextTest {
  private static final int ORIGIN = 0;
  private static final int UNIT = 1;
  private static final int BOUNDS_MAX_X = 4;
  private static final int BOUNDS_MAX_Y = 5;
  private static final int BOUNDS_MAX_Z = 6;
  private static final Place.Position AT = new Place.Position("site.ae", 1, 1);

  @Test
  void addingAMarkInvalidatesAnOlderAnswerEvenWhenTheOptionalSourceIsAbsent() {
    var plain = copyBinding("");
    var marked = copyBinding("line");
    var old = SolvedContext.of(plain, "copy", "line");
    var envelope = SolvedData.read(SolvedData.write(old, new byte[0])).orElseThrow();
    assertTrue(SolvedContext.matches(plain, "copy", "line", envelope));
    assertFalse(SolvedContext.matches(marked, "copy", "line", envelope));
    var bytes = SolvedContext.of(marked, "copy", "line");
    var saved = SolvedData.read(SolvedData.write(bytes, new byte[0])).orElseThrow();
    assertTrue(SolvedContext.matches(marked, "copy", "line", saved));
    assertFalse(SolvedContext.matches(plain, "copy", "line", saved));
    var context = new String(bytes, StandardCharsets.UTF_8);
    assertTrue(context.contains("\"currentInputs\":[[\"source\",\"line\",[]]]"));
    for (var bad :
        List.of(
            "[]",
            "[[\"source\",\"line\",[]],[\"source\",\"line\",[]]]",
            "[[\"source\",\"line\",[[\"guide\",\"invalid\"]]]]")) {
      var malformed = context.replace("[[\"source\",\"line\",[]]]", bad);
      assertTrue(
          SolvedData.read(SolvedData.write(malformed.getBytes(StandardCharsets.UTF_8), new byte[0]))
              .isEmpty());
    }
  }

  private static EditorResult.SolvedBinding copyBinding(String required) {
    var read = new EditorResult.KindRead("source", EditorResult.ReadKind.DIGEST, required);
    var kind =
        new EditorResult.Kind(
            "a",
            "copy",
            Map.of("source", "ELEMENT", "line", "DATA_FILE"),
            List.of(),
            List.of(read),
            Optional.empty(),
            Set.of("source", "line"),
            Map.of(),
            Map.of(),
            Optional.of(Set.of("line")),
            Map.of());
    var copy =
        new EditorResult.Element(
            "copy", "copy", "a", AT, AT, AT, AT, Optional.empty(), Optional.empty());
    var constraints =
        new EditorResult.SiteConstraints(
            new EditorResult.Box(ORIGIN, ORIGIN, ORIGIN, UNIT, UNIT, UNIT), Map.of());
    return new EditorResult.SolvedBinding(
        new EditorResult.Metadata(List.of(kind), Map.of(), List.of()),
        List.of("a"),
        constraints,
        List.of(copy),
        List.of());
  }

  @Test
  void writesReducedValuesAndIncludesAccessibleAndOwnGroupsInOrder() {
    var kind =
        new EditorResult.Kind(
            "a",
            "route",
            Map.of(),
            List.of(),
            List.of(),
            Optional.empty(),
            Set.of(),
            Map.of(),
            Map.of());
    var first =
        new EditorResult.Group(
            "a", "transport", Map.of("ratio", "NUMBER"), Set.of(), Map.of(), Map.of());
    var second =
        new EditorResult.Group(
            "b", "unused", Map.of("level", "INTEGER"), Set.of(), Map.of(), Map.of());
    var metadata =
        new EditorResult.Metadata(List.of(kind), Map.of(), List.of(), List.of(second, first));
    var element =
        new EditorResult.Element(
            "route", "route", "a", AT, AT, AT, AT, Optional.empty(), Optional.empty());
    var value = new EditorResult.Value(new JsonString("2/4"), AT, AT);
    var settings =
        List.of(new EditorResult.Setting("transport", "a", AT, AT, Map.of("ratio", value)));
    var constraints =
        new EditorResult.SiteConstraints(
            new EditorResult.Box(ORIGIN, ORIGIN, ORIGIN, BOUNDS_MAX_X, BOUNDS_MAX_Y, BOUNDS_MAX_Z),
            Map.of());
    String actual =
        new String(
            SolvedContext.of(
                new EditorResult.SolvedBinding(
                    metadata, List.of("a"), constraints, List.of(element), settings),
                "route",
                "solved"),
            StandardCharsets.UTF_8);
    assertEquals(
        "{\"bounds\":[[0,0,0],[4,5,6]],\"groups\":[[\"a\",\"transport\",true,[[\"ratio\",\"NUMBER\",\"REQUIRED\",[],[],[\"present\",[1,2]]]]],[\"b\",\"unused\",false,[[\"level\",\"INTEGER\",\"REQUIRED\",[],[],[\"absent\"]]]]],\"member\":\"solved\",\"protections\":[]}",
        actual);
  }

  @Test
  void aLocalNameSpelledAsAnElementPutsThatElementOutOfScope() {
    // Of two unused groups of one name the context lists the first, and also the group of each
    // component with an element in scope.
    String other = "[\"d.comp\",\"spare\",";

    assertFalse(contextNaming("NAME").contains(other), contextNaming("NAME"));
    assertTrue(contextNaming("ELEMENT").contains(other), contextNaming("ELEMENT"));
  }

  /// The context of an element of one component whose member of the given type holds the name of an
  /// element of another component.
  private static String contextNaming(String type) {
    var kind =
        new EditorResult.Kind(
            "e.comp",
            "route",
            Map.of("main", type),
            List.of(),
            List.of(),
            Optional.empty(),
            Set.of(),
            Map.of(),
            Map.of());
    var groups =
        List.of(
            new EditorResult.Group("a.comp", "spare", Map.of(), Set.of(), Map.of(), Map.of()),
            new EditorResult.Group("d.comp", "spare", Map.of(), Set.of(), Map.of(), Map.of()));
    var target =
        new EditorResult.Element(
            "route",
            "route",
            "e.comp",
            AT,
            AT,
            AT,
            AT,
            Optional.empty(),
            Optional.empty(),
            Map.of("main", new EditorResult.Value(new JsonString("bridge"), AT, AT)));
    var named =
        new EditorResult.Element(
            "bridge", "bridge", "d.comp", AT, AT, AT, AT, Optional.empty(), Optional.empty());
    var constraints =
        new EditorResult.SiteConstraints(
            new EditorResult.Box(ORIGIN, ORIGIN, ORIGIN, UNIT, UNIT, UNIT), Map.of());
    var binding =
        new EditorResult.SolvedBinding(
            new EditorResult.Metadata(List.of(kind), Map.of(), List.of(), groups),
            List.of(),
            constraints,
            List.of(named, target),
            List.of());

    return new String(SolvedContext.of(binding, "route", "solved"), StandardCharsets.UTF_8);
  }

  @Test
  void selectsAmbiguousUsedGroupsAndDirectNamedComponentGroups() throws Exception {
    var sharedA =
        new EditorResult.Group(
            "a.comp", "shared", Map.of("speed", "INTEGER"), Set.of("speed"), Map.of(), Map.of());
    var sharedB =
        new EditorResult.Group(
            "b.comp", "shared", Map.of("speed", "INTEGER"), Set.of("speed"), Map.of(), Map.of());
    var spareC = new EditorResult.Group("c.comp", "spare", Map.of(), Set.of(), Map.of(), Map.of());
    var spareD =
        new EditorResult.Group(
            "d.comp", "spare", Map.of("width", "INTEGER"), Set.of(), Map.of(), Map.of());
    var spareE = new EditorResult.Group("e.comp", "spare", Map.of(), Set.of(), Map.of(), Map.of());
    var ownF = new EditorResult.Group("f.comp", "own", Map.of(), Set.of(), Map.of(), Map.of());
    var unusedG =
        new EditorResult.Group("g.comp", "unused", Map.of(), Set.of(), Map.of(), Map.of());
    var unusedH =
        new EditorResult.Group("h.comp", "unused", Map.of(), Set.of(), Map.of(), Map.of());
    var kind =
        new EditorResult.Kind(
            "e.comp",
            "route",
            Map.of("on", "ELEMENT"),
            List.of(),
            List.of(),
            Optional.empty(),
            Set.of(),
            Map.of(),
            Map.of());
    var metadata =
        new EditorResult.Metadata(
            List.of(kind),
            Map.of(),
            List.of(),
            List.of(unusedH, sharedB, spareE, spareD, unusedG, sharedA, ownF, spareC));
    var target =
        new EditorResult.Element(
            "route",
            "route",
            "e.comp",
            AT,
            AT,
            AT,
            AT,
            Optional.empty(),
            Optional.empty(),
            Map.of("on", new EditorResult.Value(new JsonString("bridge"), AT, AT)));
    var named =
        new EditorResult.Element(
            "bridge", "bridge", "d.comp", AT, AT, AT, AT, Optional.empty(), Optional.empty());
    var constraints =
        new EditorResult.SiteConstraints(
            new EditorResult.Box(ORIGIN, ORIGIN, ORIGIN, UNIT, UNIT, UNIT), Map.of());
    var binding =
        new EditorResult.SolvedBinding(
            metadata, List.of("b.comp", "a.comp"), constraints, List.of(named, target), List.of());
    byte[] actual = SolvedContext.of(binding, "route", "route");
    String expected =
        Files.readString(
                Path.of(
                    System.getProperty("assembly.fixtureRoot"),
                    "jobs",
                    "group-selection",
                    "context.txt"))
            .stripTrailing();
    assertEquals(expected, new String(actual, StandardCharsets.UTF_8));

    // These rows cannot prove which components the original element or its named peers used.
    var legacy = SolvedData.read(SolvedData.write(actual, new byte[0])).orElseThrow();
    assertFalse(SolvedContext.matches(binding, "route", "route", legacy));
  }
}
