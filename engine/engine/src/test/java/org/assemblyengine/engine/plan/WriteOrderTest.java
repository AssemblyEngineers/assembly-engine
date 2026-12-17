package org.assemblyengine.engine.plan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.assemblyengine.engine.plan.compose.WriteCell;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Registry;
import org.junit.jupiter.api.Test;

/// Pins the order of a plan's units where the conformance cases of the water order cannot state a
/// plan: a unit that holds only itself back. It also pins the falling block rule with the list of
/// falling blocks given directly, where the conformance cases read the vanilla pack's.
class WriteOrderTest {
  private static final Content AIR = plain("minecraft:air");
  private static final Content STONE = plain("minecraft:stone");
  private static final Content SAND = plain("minecraft:sand");
  private static final Content WATER = plain("minecraft:water");
  private static final Content SLAB =
      new Content.Plain("minecraft:oak_slab", Map.of("type", "bottom", "waterlogged", "true"));
  private static final Set<String> FALLING = Set.of("minecraft:sand");
  private static final WriteOrder.Capture AIR_ABOVE_WRITES =
      new WriteOrder.Capture(Long.MAX_VALUE, ignored -> Optional.of(AIR));
  // The block a lower half replaces, which has the cell above as its partner.
  private static final Content LOWER = plain("test:lower");
  // The block an upper half replaces, which has the cell below as its partner and as its support.
  private static final Content UPPER = plain("test:upper");

  private static Content plain(String block) {
    return new Content.Plain(block, Map.of());
  }

  private static Registry registry() {
    var states = new Registry.States(Map.of(), Map.of());
    var down = List.of(new Registry.Rule(Registry.Direction.DOWN, Map.of()));
    var up = List.of(new Registry.Rule(Registry.Direction.UP, Map.of()));

    return new Registry(
        "1.20.1",
        Map.of("test", "1"),
        Map.of(
            "test:lower",
            new Registry.Family(
                "test", states, new Registry.Traits(false, List.of(), up, List.of(), false, false)),
            "test:upper",
            new Registry.Family(
                "test", states, new Registry.Traits(false, down, down, List.of(), false, false))));
  }

  private static WriteCell cell(long x, long y, Content from, Content to) {
    return new WriteCell(new Position(x, y, 0), from, to, Optional.empty(), List.of());
  }

  @Test
  void aLiquidUnitThatHoldsOnlyItselfBackIsLateAndGoesBehindTheStone() {
    // The upper half stands on the lower half, so the unit of the two holds itself back, and the
    // lower half plans water. The stone is a unit of its own and is not late.
    List<List<WriteCell>> order =
        ordered(
            List.of(cell(0, 0, LOWER, WATER), cell(5, 0, AIR, STONE), cell(0, 1, UPPER, AIR)),
            registry(),
            FALLING);

    assertEquals(
        List.of(new Position(5, 0, 0), new Position(0, 0, 0)),
        order.stream()
            .map(unit -> unit.stream().map(WriteCell::at).min(Position::compareTo).get())
            .toList());
  }

  private static List<List<WriteCell>> ordered(
      List<WriteCell> cells, Registry registry, Set<String> falling) {
    var order =
        (WriteOrder.Result.Ordered) WriteOrder.of(cells, registry, falling, AIR_ABOVE_WRITES);
    return order.units();
  }

  // The block of each unit in the order the plan writes them. The blocks have no family in the
  // registry, so every cell is a unit of its own.
  private static List<String> written(List<WriteCell> cells, Set<String> falling) {
    return ordered(cells, registry(), falling).stream()
        .map(unit -> unit.getFirst().to().block())
        .toList();
  }

  @Test
  void aWaterloggedSlabUnderSandIsWrittenBeforeTheSandAndNotLast() {
    // The slab holds no unit back by the support trait, and the sand over it falls into the water
    // if it is written first.
    List<WriteCell> cells =
        List.of(cell(0, 0, WATER, SLAB), cell(1, 0, AIR, STONE), cell(0, 1, AIR, SAND));

    assertEquals(
        List.of("minecraft:oak_slab", "minecraft:stone", "minecraft:sand"),
        written(cells, FALLING));
  }

  @Test
  void aBlockThatDoesNotFallHoldsNothingBackFromTheSlabUnderIt() {
    List<WriteCell> cells =
        List.of(cell(0, 0, WATER, SLAB), cell(1, 0, AIR, STONE), cell(0, 1, AIR, STONE));

    assertEquals(
        List.of("minecraft:stone", "minecraft:stone", "minecraft:oak_slab"),
        written(cells, FALLING));
  }

  @Test
  void aFallingBlockBesideTheSlabOrTwoAboveItHoldsNothingBack() {
    List<WriteCell> beside =
        List.of(cell(0, 0, WATER, SLAB), cell(1, 0, AIR, SAND), cell(5, 0, AIR, STONE));
    List<WriteCell> twoAbove =
        List.of(cell(0, 0, WATER, SLAB), cell(5, 0, AIR, STONE), cell(0, 2, AIR, SAND));

    assertEquals(
        List.of("minecraft:sand", "minecraft:stone", "minecraft:oak_slab"),
        written(beside, FALLING));
    assertEquals(
        List.of("minecraft:stone", "minecraft:sand", "minecraft:oak_slab"),
        written(twoAbove, FALLING));
  }

  @Test
  void aUnitThatClearsAFallingBlockHoldsNothingBackFromTheSlabUnderIt() {
    // The planned content decides, not the content found: the sand that stood over the slab is
    // cleared, so nothing falls into the water and the slab is late.
    List<WriteCell> cells =
        List.of(cell(0, 0, WATER, SLAB), cell(1, 0, AIR, STONE), cell(0, 1, SAND, AIR));

    assertEquals(
        List.of("minecraft:stone", "minecraft:air", "minecraft:oak_slab"), written(cells, FALLING));
  }

  @Test
  void aBlockCountsAsFallingOnlyWhenTheCallerSaysSo() {
    List<WriteCell> cells =
        List.of(cell(0, 0, WATER, SLAB), cell(1, 0, AIR, STONE), cell(0, 1, AIR, SAND));

    assertEquals(
        List.of("minecraft:stone", "minecraft:sand", "minecraft:oak_slab"),
        written(cells, Set.of()));
  }

  @Test
  void aFallingBlockIsHeldByTheLiquidUnitOfTheCellDirectlyUnderItAndNoOther() {
    // Two columns: the slab at 0 holds the sand over it, and the slab at 5 has stone over it.
    List<WriteCell> cells =
        List.of(
            cell(0, 0, WATER, SLAB),
            cell(5, 0, WATER, SLAB),
            cell(0, 1, AIR, SAND),
            cell(5, 1, AIR, STONE));

    assertEquals(
        List.of("minecraft:oak_slab", "minecraft:sand", "minecraft:stone", "minecraft:oak_slab"),
        written(cells, FALLING));
  }

  @Test
  void aSolidUnitUnderAFallingBlockHoldsNothingBack() {
    // The sand at 0,1 stands over a solid unit at 0,0 that is placed against the unit at 1,0, which
    // hangs from the stone at 1,1. The sand is ready at once and goes before the chain, since only
    // a
    // liquid unit holds a falling block back.
    var states = new Registry.States(Map.of(), Map.of());
    var up = List.of(new Registry.Rule(Registry.Direction.UP, Map.of()));
    var east = List.of(new Registry.Rule(Registry.Direction.EAST, Map.of()));
    var registry =
        new Registry(
            "1.20.1",
            Map.of("test", "1"),
            Map.of(
                "test:hangs",
                new Registry.Family(
                    "test",
                    states,
                    new Registry.Traits(false, up, List.of(), List.of(), false, false)),
                "test:beside",
                new Registry.Family(
                    "test",
                    states,
                    new Registry.Traits(false, east, List.of(), List.of(), false, false))));
    List<WriteCell> cells =
        List.of(
            cell(0, 0, AIR, plain("test:beside")),
            cell(1, 0, AIR, plain("test:hangs")),
            cell(0, 1, AIR, SAND),
            cell(1, 1, AIR, STONE));

    List<String> order =
        ordered(cells, registry, FALLING).stream()
            .map(unit -> unit.getFirst().to().block())
            .toList();

    assertEquals(List.of("minecraft:sand", "minecraft:stone", "test:hangs", "test:beside"), order);
  }

  @Test
  void aContentHoldsALiquidWhenItsBlockIsOneOrItIsWaterlogged() {
    assertTrue(WriteOrder.holdsLiquid(WATER));
    assertTrue(WriteOrder.holdsLiquid(plain("minecraft:lava")));
    assertTrue(WriteOrder.holdsLiquid(plain("minecraft:bubble_column")));
    assertTrue(
        WriteOrder.holdsLiquid(
            new Content.Plain("minecraft:oak_slab", Map.of("waterlogged", "true"))));

    assertFalse(WriteOrder.holdsLiquid(STONE));
    assertFalse(
        WriteOrder.holdsLiquid(
            new Content.Plain("minecraft:oak_slab", Map.of("waterlogged", "false"))));
    assertFalse(WriteOrder.holdsLiquid(plain("minecraft:kelp")));
    assertFalse(WriteOrder.holdsLiquid(plain("minecraft:seagrass")));
  }
}
