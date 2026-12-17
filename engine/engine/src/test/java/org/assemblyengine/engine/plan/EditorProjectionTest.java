package org.assemblyengine.engine.plan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.language.SiteCheck;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.Test;

/// Checks bounds and lowering state projected for editor elements.
class EditorProjectionTest {
  @Test
  void computesTheSmallestBoxAndDistinguishesEmptyFromUnlowered() {
    var position = new Place.Position("x.ae", 1, 1);
    var bound =
        new SiteCheck.BoundElement("x", "part", "test", position, position, position, position);
    var cells =
        List.of(
            new EditorCells.Cell(new Position(-3, 5, 8), EditorCells.Role.WRITE, "minecraft:stone"),
            new EditorCells.Cell(new Position(4, -2, 9), EditorCells.Role.CLEAR, "minecraft:air"),
            new EditorCells.Cell(new Position(0, 0, -7), EditorCells.Role.ADOPT, ""));

    var populated = EditorProjection.element(bound, Map.of("x", cells), Map.of());
    var empty = EditorProjection.element(bound, Map.of("x", List.of()), Map.of());
    var refused = EditorProjection.element(bound, Map.of(), Map.of());

    assertEquals(new EditorResult.Box(-3, -2, -7, 4, 5, 9), populated.box().orElseThrow());
    assertTrue(populated.cells().orElseThrow().getLast().block().isEmpty());
    assertTrue(empty.box().isEmpty());
    assertEquals(List.of(), empty.cells().orElseThrow());
    assertTrue(refused.box().isEmpty());
    assertTrue(refused.cells().isEmpty());
  }

  @Test
  void declarationsCopyNestedChoicesAndFields() {
    var words = new java.util.ArrayList<>(List.of("first", "last"));
    var fields = new java.util.ArrayList<>(List.of(new EditorResult.Field("use", "CHOICE", words)));
    var kind =
        new EditorResult.Kind(
            "example",
            "sample",
            Map.of("mode", "CHOICE", "rows", "RECORDS"),
            List.of(),
            List.of(),
            java.util.Optional.empty(),
            java.util.Set.of(),
            Map.of("mode", words),
            Map.of("rows", fields));
    var group =
        new EditorResult.Group(
            "example",
            "options",
            kind.members(),
            java.util.Set.of(),
            Map.of("mode", words),
            Map.of("rows", fields));

    words.clear();
    fields.clear();

    assertEquals(List.of("first", "last"), kind.choices().get("mode"));
    assertEquals(List.of("first", "last"), group.choices().get("mode"));
    assertEquals(List.of("first", "last"), kind.fields().get("rows").getFirst().choices());
    assertEquals(1, group.fields().get("rows").size());
    assertThrows(UnsupportedOperationException.class, () -> kind.choices().get("mode").clear());
  }
}
