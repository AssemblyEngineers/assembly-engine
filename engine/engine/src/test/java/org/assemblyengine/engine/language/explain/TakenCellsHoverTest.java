package org.assemblyengine.engine.language.explain;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.editor.EditorResult;
import org.junit.jupiter.api.Test;

/// The sentence on an element's hover that names the later elements taking some of its cells.
class TakenCellsHoverTest {
  private static final String DESIGN =
      """
      cells wall { box = { min = [2, 0, 4] max = [9, 0, 4] } block = "minecraft:stone" }
      cells doorway { box = { min = [5, 0, 4] max = [6, 0, 4] } block = "minecraft:air" }
      """;

  private static EditorResult.Element element(String name, String block, int from, int to) {
    var place = new Place.Position("wall.ae", 1, 1);
    var cells = new ArrayList<EditorResult.Cell>();
    for (int x = from; x <= to; x++) {
      boolean taken = name.equals("wall") && (x == 5 || x == 6);
      cells.add(
          new EditorResult.Cell(
              x,
              0,
              4,
              EditorResult.Role.WRITE,
              Optional.of(block),
              taken ? Optional.of("doorway") : Optional.empty()));
    }
    return new EditorResult.Element(
        name,
        "cells",
        "kernel",
        place,
        place,
        place,
        place,
        Optional.of(new EditorResult.Box(from, 0, 4, to, 0, 4)),
        Optional.of(cells));
  }

  private static EditorQueries queries() {
    var bound =
        new EditorResult.Bound(
            List.of(),
            List.of(
                element("wall", "minecraft:stone", 2, 9),
                element("doorway", "minecraft:air", 5, 6)));
    return new EditorQueries(
        new EditorResult(
            List.of(),
            Map.of("wall.ae", new EditorResult.Source(DESIGN.getBytes(StandardCharsets.UTF_8))),
            List.of(),
            Optional.empty(),
            Optional.empty(),
            Optional.of(bound),
            new EditorResult.Status(
                new EditorResult.Stored.Unselected(),
                new EditorResult.Stored.Unselected(),
                List.of())));
  }

  @Test
  void theEarlierElementNamesTheElementThatTakesItsCells() {
    var summary =
        queries().hover("wall.ae", DESIGN.indexOf("wall") + 1).orElseThrow().doc().summary();

    assertTrue(
        summary.endsWith("`doorway`, written later in `wall.ae`, takes 2 of its cells."), summary);
  }

  @Test
  void theWinnerSaysNothing() {
    var summary =
        queries().hover("wall.ae", DESIGN.indexOf("doorway") + 1).orElseThrow().doc().summary();

    assertFalse(summary.contains("takes"), summary);
  }
}
