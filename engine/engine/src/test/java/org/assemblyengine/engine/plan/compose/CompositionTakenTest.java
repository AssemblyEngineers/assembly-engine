package org.assemblyengine.engine.plan.compose;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.SortedMap;
import java.util.TreeMap;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.language.Site;
import org.assemblyengine.engine.plan.PlanData;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.world.Coordinates;
import org.junit.jupiter.api.Test;

/// The cells an element loses to an element written later in the same design file.
class CompositionTakenTest {
  private static Site.Element element(String name, String file, int line, String block, int... x) {
    var box = new Box(new Position(x[0], 0, 4), new Position(x[1], 0, 4));
    return new Site.Element(name, new Place.Position(file, line, 1), box, block, false);
  }

  private static SortedMap<String, SortedMap<Position, String>> taken(Site.Element... elements) {
    var registry = PlanData.registry();
    return Composition.of(
            registry,
            Map.of(),
            Map.of(),
            List.of(elements),
            List.of(),
            new PartPayloads(registry, Map.of(), Map.of()))
        .taken();
  }

  private static SortedMap<Position, String> cells(String winner, int... x) {
    var cells = new TreeMap<Position, String>(Coordinates.BOTTOM_UP);
    for (int at : x) cells.put(new Position(at, 0, 4), winner);
    return cells;
  }

  @Test
  void anElementWrittenLaterTakesTheCellsItSharesWithAnEarlierOne() {
    var wall = element("wall", "wall.ae", 1, "minecraft:stone", 2, 9);
    var doorway = element("doorway", "wall.ae", 8, "minecraft:air", 5, 6);

    assertEquals(Map.of("wall", cells("doorway", 5, 6)), taken(wall, doorway));
  }

  @Test
  void theOrderOfTheFileDecidesNotTheOrderOfTheList() {
    var wall = element("wall", "wall.ae", 8, "minecraft:stone", 2, 9);
    var doorway = element("doorway", "wall.ae", 1, "minecraft:air", 5, 6);

    assertEquals(Map.of("doorway", cells("wall", 5, 6)), taken(wall, doorway));
    assertEquals(Map.of("doorway", cells("wall", 5, 6)), taken(doorway, wall));
  }

  @Test
  void elementsInTwoFilesConflictAndNothingIsTaken() {
    var wall = element("wall", "wall.ae", 1, "minecraft:stone", 2, 9);
    var doorway = element("doorway", "door.ae", 1, "minecraft:air", 5, 6);

    assertTrue(taken(wall, doorway).isEmpty());
  }

  @Test
  void aCellsElementStillLosesACellToALaterOneThatSetsTheSameContent() {
    // The kernel's cells elements all stand as structure, which has no shortcut for equal content:
    // the later element owns the cell.
    var wall = element("wall", "wall.ae", 1, "minecraft:stone", 2, 9);
    var patch = element("patch", "wall.ae", 8, "minecraft:stone", 5, 6);

    assertEquals(Map.of("wall", cells("patch", 5, 6)), taken(wall, patch));
  }

  @Test
  void everyEarlierElementOfThreeListsTheLastOne() {
    var first = element("first", "wall.ae", 1, "minecraft:stone", 2, 9);
    var second = element("second", "wall.ae", 5, "minecraft:dirt", 4, 7);
    var third = element("third", "wall.ae", 9, "minecraft:air", 5, 6);

    var taken = taken(first, second, third);

    var firstLoses = cells("second", 4, 7);
    firstLoses.putAll(cells("third", 5, 6));
    assertEquals(firstLoses, taken.get("first"));
    assertEquals(cells("third", 5, 6), taken.get("second"));
    assertEquals(List.of("first", "second"), List.copyOf(taken.keySet()));
  }
}
