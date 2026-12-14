package org.assemblyengine.engine.plan.cells;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.world.physics.FloatingComponents;
import org.junit.jupiter.api.Test;

/// Pins what a rule's view of the world answers: the cells within the margin of the footprint's
/// cells, and a refusal everywhere else, including when the footprint holds no cell.
class RuleViewTest {
  private static final FloatingComponents.World STONE =
      cell -> Optional.of(new Content.Plain("minecraft:stone", Map.of()));
  private static final FloatingComponents.World NOTHING = cell -> Optional.empty();

  @Test
  void aCellOfTheFootprintReadsItsBlock() {
    var view = new RuleView(STONE, Set.of(new Position(4, 5, 6)), 0);

    assertEquals("minecraft:stone", view.block(4, 5, 6));
  }

  @Test
  void aCellWithNoContentReadsAsAir() {
    var view = new RuleView(NOTHING, Set.of(new Position(4, 5, 6)), 1);

    assertEquals(RuleView.AIR, view.block(5, 5, 6));
  }

  @Test
  void theMarginCountsFaceStepsFromAnyCellOfTheFootprint() {
    var view = new RuleView(STONE, Set.of(new Position(0, 0, 0), new Position(10, 0, 0)), 2);

    assertEquals("minecraft:stone", view.block(12, 0, 0));
    assertEquals("minecraft:stone", view.block(9, 1, 0));
    assertEquals("minecraft:stone", view.block(1, 0, 1));
    assertThrows(IllegalArgumentException.class, () -> view.block(1, 1, 1));
    assertThrows(IllegalArgumentException.class, () -> view.block(13, 0, 0));
    assertThrows(IllegalArgumentException.class, () -> view.block(-3, 0, 0));
    assertThrows(IllegalArgumentException.class, () -> view.block(5, 0, 3));
    assertThrows(IllegalArgumentException.class, () -> view.block(5, -3, 0));
    assertThrows(IllegalArgumentException.class, () -> view.block(5, 0, -3));
    assertThrows(IllegalArgumentException.class, () -> view.block(5, 3, 0));
  }

  @Test
  void theMarginReachesPastEachFaceOfAFootprintThatSpansEveryAxis() {
    var view = new RuleView(STONE, Set.of(new Position(0, 0, 0), new Position(10, 6, 8)), 2);

    assertEquals("minecraft:stone", view.block(-2, 0, 0));
    assertEquals("minecraft:stone", view.block(0, -2, 0));
    assertEquals("minecraft:stone", view.block(0, 0, -2));
    assertEquals("minecraft:stone", view.block(12, 6, 8));
    assertEquals("minecraft:stone", view.block(10, 8, 8));
    assertEquals("minecraft:stone", view.block(10, 6, 10));
    assertThrows(IllegalArgumentException.class, () -> view.block(-3, 0, 0));
    assertThrows(IllegalArgumentException.class, () -> view.block(0, -3, 0));
    assertThrows(IllegalArgumentException.class, () -> view.block(0, 0, -3));
    assertThrows(IllegalArgumentException.class, () -> view.block(13, 6, 8));
    assertThrows(IllegalArgumentException.class, () -> view.block(10, 9, 8));
    assertThrows(IllegalArgumentException.class, () -> view.block(10, 6, 11));
  }

  @Test
  void aFootprintOfNoCellsReadsNothing() {
    var view = new RuleView(STONE, Set.of(), 3);

    var thrown = assertThrows(IllegalArgumentException.class, () -> view.block(0, 0, 0));

    assertEquals(
        "the cell [0, 0, 0] is past the margin of 3 from the cells of the element",
        thrown.getMessage());
  }
}
