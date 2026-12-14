package org.assemblyengine.engine.plan;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.Map;
import java.util.Set;
import org.assemblyengine.sync.protocol.Cell;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Position;
import org.assemblyengine.sync.protocol.Registry;
import org.junit.jupiter.api.Test;

/// Pins the order in which a rollback sends the undos of a request, with the support traits and the
/// blocks that fall given directly: a restored liquid goes after the cells beside it, a hold keeps
/// its undo in place, and a request with no liquid is in plain reverse order.
class RollbackOrderTest {
  private static final Content AIR = plain("minecraft:air");
  private static final Content STONE = plain("minecraft:stone");
  private static final Content SAND = plain("minecraft:sand");
  private static final Content WATER = plain("minecraft:water");
  private static final Content LAVA = plain("minecraft:lava");
  private static final Content LANTERN = plain("test:lantern");
  private static final Content TORCH = plain("test:torch");
  private static final Content SLAB =
      new Content.Plain("minecraft:oak_slab", Map.of("type", "top", "waterlogged", "true"));
  private static final Set<String> FALLING = Set.of("minecraft:sand");

  private static Content plain(String block) {
    return new Content.Plain(block, Map.of());
  }

  // A lantern and a torch each stand on the cell below them.
  private static Registry registry() {
    var states = new Registry.States(Map.of(), Map.of());
    var down = List.of(new Registry.Rule(Registry.Direction.DOWN, Map.of()));
    var traits = new Registry.Traits(false, down, List.of(), List.of(), false, false);

    return new Registry(
        "1.20.1",
        Map.of("test", "1"),
        Map.of(
            "test:lantern", new Registry.Family("test", states, traits),
            "test:torch", new Registry.Family("test", states, traits)));
  }

  // A unit of one cell that the apply changed from `found` to `wrote`.
  private static List<Cell> unit(long x, long y, Content found, Content wrote) {
    return List.of(new Cell(new Position(x, y, 0), found, wrote));
  }

  private static List<Integer> order(List<List<Cell>> units) {
    return RollbackOrder.of(units, registry(), FALLING);
  }

  @Test
  void aBankComesBackBeforeTheWaterBesideItThatTheApplyReplaced() {
    // Plain reverse order would restore the water first, and it would flow into the bank's cell.
    List<List<Cell>> units = List.of(unit(1, 0, STONE, AIR), unit(2, 0, WATER, STONE));

    assertEquals(List.of(0, 1), order(units));
  }

  @Test
  void aClearedLiquidAndAReplacedOneAreBothLate() {
    // The undos of the two water cells restore water alike, whatever the apply wrote there.
    List<List<Cell>> units =
        List.of(unit(1, 0, STONE, AIR), unit(2, 0, WATER, AIR), unit(3, 0, LAVA, STONE));

    assertEquals(List.of(0, 2, 1), order(units));
  }

  @Test
  void aRequestWithNoLiquidIsInPlainReverseOrder() {
    List<List<Cell>> units =
        List.of(unit(0, 0, STONE, AIR), unit(1, 0, STONE, AIR), unit(2, 0, STONE, AIR));

    assertEquals(List.of(2, 1, 0), order(units));
  }

  @Test
  void aSlabThatTheApplyRemovedUnderALanternGoesBackBeforeTheLantern() {
    // The lantern stood on the slab and went first, so its undo waits for the slab's. The slab
    // holds the lantern back and is no late undo, so it goes ahead of the water.
    List<List<Cell>> units =
        List.of(unit(0, 1, LANTERN, AIR), unit(0, 0, SLAB, AIR), unit(5, 2, WATER, AIR));

    assertEquals(List.of(1, 0, 2), order(units));
  }

  @Test
  void sandRestoredOverARestoredSlabWaitsForTheSlab() {
    // Sand has no support trait, so the hold comes from the falling block over a restored liquid.
    List<List<Cell>> units =
        List.of(unit(-1, 0, STONE, AIR), unit(0, 0, SLAB, AIR), unit(0, 1, SAND, AIR));

    assertEquals(List.of(0, 1, 2), order(units));
  }

  @Test
  void sandRestoredOverACellThatRestoresNoLiquidWaitsForNothing() {
    // The cell under the sand goes back to stone, not to a liquid, so nothing holds the sand's undo
    // back and plain reverse order stands.
    List<List<Cell>> units = List.of(unit(0, 0, STONE, AIR), unit(0, 1, SAND, AIR));

    assertEquals(List.of(1, 0), order(units));
  }

  @Test
  void twoUndosThatHoldEachOtherBackAreOrderedByRank() {
    // The torch was placed on the water's cell, and the water's undo restores water under the
    // sand that the torch's undo restores. Neither waits for the other.
    List<List<Cell>> units = List.of(unit(0, 0, WATER, STONE), unit(0, 1, SAND, TORCH));

    assertEquals(List.of(1, 0), order(units));
  }

  @Test
  void aLiquidThatTheApplyPlacedIsRemovedBeforeTheStoneThatHasAHigherPosition() {
    // The pool replaced air with water, so its undo removes a liquid and goes first of all.
    List<List<Cell>> units = List.of(unit(0, 0, AIR, WATER), unit(1, 0, AIR, STONE));

    assertEquals(List.of(0, 1), order(units));
  }
}
