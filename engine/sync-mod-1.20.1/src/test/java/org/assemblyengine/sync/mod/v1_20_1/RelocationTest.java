package org.assemblyengine.sync.mod.v1_20_1;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.LongPredicate;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.entity.item.FallingBlockEntity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.border.WorldBorder;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

/// Pins the part of the safe-spot search that the game's own `noCollision` leaves open: a spot is
/// clear only in chunks the game holds, and only where the box meets no replaceable block that
/// fills its cell and stays inside the world border and above the level's minimum build height.
/// `noCollision` skips a chunk the game does not hold at full status, so a spot across a chunk edge
/// from the transaction's chunks read as free space even when the terrain there is stone, and it
/// takes a block with no collision shape, such as fire or grass, for free space. It adds the border
/// only for an entity close to it, so a spot across the border from further in read as free too. A
/// fluid is free space too, as the contract has it.
///
/// It also pins which entities a written cell moves: one whose box overlaps the cell's collision
/// shape for that entity where it stands. A falling block in powder snow that has not fallen and an
/// item on the floor of scaffolding that rests on nothing are moved; a falling block that has
/// fallen over 2.5 with its feet above the 0.9 high shape powder snow then has for it, an entity
/// inside stable scaffolding, one standing on top of it and one in grass are not. A cell with an
/// entity that has nowhere to go fails.
@ExtendWith(GameBootstrap.class)
class RelocationTest {
  // A player's box, 0.6 wide and 1.8 high.
  private static final double WIDTH = 0.6;
  private static final double HEIGHT = 1.8;

  /// Blocks by position, air elsewhere.
  static final class Terrain implements BlockGetter {
    private final Map<BlockPos, BlockState> states = new LinkedHashMap<>();
    private int minBuildHeight = -64;
    private int height = 384;

    Terrain with(BlockPos at, BlockState state) {
      states.put(at, state);
      return this;
    }

    @Override
    public BlockEntity getBlockEntity(BlockPos at) {
      return null;
    }

    @Override
    public BlockState getBlockState(BlockPos at) {
      BlockState state = states.get(at);
      return state == null ? Blocks.AIR.defaultBlockState() : state;
    }

    @Override
    public FluidState getFluidState(BlockPos at) {
      return getBlockState(at).getFluidState();
    }

    Terrain withBuildHeight(int minBuildHeight, int height) {
      this.minBuildHeight = minBuildHeight;
      this.height = height;
      return this;
    }

    @Override
    public int getHeight() {
      return height;
    }

    @Override
    public int getMinBuildHeight() {
      return minBuildHeight;
    }
  }

  private static AABB boxAt(double x, double y, double z) {
    return new AABB(x - WIDTH / 2, y, z - WIDTH / 2, x + WIDTH / 2, y + HEIGHT, z + WIDTH / 2);
  }

  /// The game's default border, which no test box comes near.
  private static WorldBorder farBorder() {
    return new WorldBorder();
  }

  /// Holds exactly the chunks given.
  private static LongPredicate holding(ChunkPos... chunks) {
    return packed -> {
      for (ChunkPos chunk : chunks) {
        if (chunk.toLong() == packed) {
          return true;
        }
      }
      return false;
    };
  }

  private static final ChunkPos ORIGIN = new ChunkPos(0, 0);
  private static final ChunkPos EAST = new ChunkPos(1, 0);
  private static final ChunkPos WEST = new ChunkPos(-1, 0);

  @Test
  void aBoxInOpenAirOfAHeldChunkIsClear() {
    assertTrue(Relocation.isClear(new Terrain(), holding(ORIGIN), boxAt(8.5, 64, 8.5)));
  }

  @Test
  void aBoxAcrossAChunkEdgeIsNotClearWhenTheNeighborIsNotHeld() {
    // The neighbor is stone, which is what the game's check skips when it does not hold the chunk.
    var blocks = new Terrain();
    for (int y = 63; y <= 66; y++) {
      blocks.with(new BlockPos(16, y, 0), Blocks.STONE.defaultBlockState());
    }

    assertFalse(Relocation.isClear(blocks, holding(ORIGIN), boxAt(15.9, 64, 0.5)));
  }

  @Test
  void aBoxAcrossAChunkEdgeIsClearWhenBothChunksAreHeldAndOpen() {
    assertTrue(Relocation.isClear(new Terrain(), holding(ORIGIN, EAST), boxAt(15.9, 64, 0.5)));
  }

  @Test
  void aBoxThatOnlyTouchesTheChunkEdgeStaysInItsOwnChunk() {
    // Its east face is at x = 16 exactly, so it overlaps no cell of the neighbor.
    var box = new AABB(15.4, 64, 0.2, 16.0, 65.8, 0.8);

    assertTrue(Relocation.isClear(new Terrain(), holding(ORIGIN), box));
  }

  @Test
  void aBoxAcrossTheWestEdgeOfTheOriginIsNotClearWhenTheWesternChunkIsNotHeld() {
    // It spans x -0.3 to 0.3, so part of it is in chunk -1, which a truncating division would miss.
    assertFalse(Relocation.isClear(new Terrain(), holding(ORIGIN), boxAt(0.0, 64, 0.5)));
  }

  @Test
  void aBoxAcrossTheEastEdgeOfAWesternChunkIsNotClearWhenTheNeighborIsNotHeld() {
    // It spans x -16.3 to -15.7, so its western part is in chunk -2, which is not held.
    assertFalse(Relocation.isClear(new Terrain(), holding(WEST), boxAt(-16.0, 64, 0.5)));
  }

  @Test
  void aBoxAcrossTheNorthEdgeOfTheOriginIsNotClearWhenTheNorthernChunkIsNotHeld() {
    // It spans z -0.3 to 0.3, so part of it is in chunk [0, -1], which a truncating division or
    // cast would miss.
    assertFalse(Relocation.isClear(new Terrain(), holding(ORIGIN), boxAt(0.5, 64, 0.0)));
  }

  @Test
  void aBoxWhollyWestOfAChunkEdgeIsClearWhenOnlyItsOwnChunkIsHeld() {
    // It spans x -16.9 to -16.3, all in cell -17 of chunk -2. Rounding the east end toward zero
    // would take in cell -16, which is chunk -1 and not held.
    assertTrue(
        Relocation.isClear(new Terrain(), holding(new ChunkPos(-2, 0)), boxAt(-16.6, 64, 0.5)));
  }

  @Test
  void aBoxThatReachesBelowZeroMeetsAFillingCellInTheLayerBelow() {
    // It spans y -0.5 to 1.3, so its floor is in layer -1, which a cast toward zero would skip.
    var blocks = new Terrain().with(new BlockPos(8, -1, 8), Blocks.GLOW_LICHEN.defaultBlockState());

    assertFalse(Relocation.isClear(blocks, holding(ORIGIN), boxAt(8.5, -0.5, 8.5)));
  }

  // A fluid does not fill its cell (decision 2a): it is judged by its collision shape, which is
  // none, so a box in water is clear and a cod has water to move into. The game's flag for being
  // replaced is set on water, lava and a bubble column in 1.20.1, so these cases would fail if a
  // fluid fell under it.

  @Test
  void aBoxInWaterIsClear() {
    var blocks = new Terrain().with(new BlockPos(8, 65, 8), Blocks.WATER.defaultBlockState());

    assertTrue(Relocation.isClear(blocks, holding(ORIGIN), boxAt(8.5, 64, 8.5)));
  }

  @Test
  void aBoxInLavaIsClear() {
    var blocks = new Terrain().with(new BlockPos(8, 64, 8), Blocks.LAVA.defaultBlockState());

    assertTrue(Relocation.isClear(blocks, holding(ORIGIN), boxAt(8.5, 64, 8.5)));
  }

  @Test
  void aBoxInABubbleColumnIsClear() {
    var blocks =
        new Terrain().with(new BlockPos(8, 65, 8), Blocks.BUBBLE_COLUMN.defaultBlockState());

    assertTrue(Relocation.isClear(blocks, holding(ORIGIN), boxAt(8.5, 64, 8.5)));
  }

  @Test
  void aBoxInSeagrassIsClear() {
    var blocks = new Terrain().with(new BlockPos(8, 64, 8), Blocks.SEAGRASS.defaultBlockState());

    assertTrue(Relocation.isClear(blocks, holding(ORIGIN), boxAt(8.5, 64, 8.5)));
  }

  @Test
  void aBoxInTallSeagrassIsClear() {
    var blocks =
        new Terrain().with(new BlockPos(8, 65, 8), Blocks.TALL_SEAGRASS.defaultBlockState());

    assertTrue(Relocation.isClear(blocks, holding(ORIGIN), boxAt(8.5, 64, 8.5)));
  }

  @Test
  void aBoxInAWaterloggedBlockIsLeftToTheCollisionShape() {
    BlockState slab =
        Blocks.OAK_SLAB.defaultBlockState().setValue(BlockStateProperties.WATERLOGGED, true);
    var blocks = new Terrain().with(new BlockPos(8, 66, 8), slab);

    assertTrue(Relocation.isClear(blocks, holding(ORIGIN), boxAt(8.5, 64.5, 8.5)));
  }

  @Test
  void aBoxInFireIsNotClear() {
    var blocks = new Terrain().with(new BlockPos(8, 64, 8), Blocks.FIRE.defaultBlockState());

    assertFalse(Relocation.isClear(blocks, holding(ORIGIN), boxAt(8.5, 64, 8.5)));
  }

  @Test
  void aBoxInSoulFireIsNotClear() {
    var blocks = new Terrain().with(new BlockPos(8, 64, 8), Blocks.SOUL_FIRE.defaultBlockState());

    assertFalse(Relocation.isClear(blocks, holding(ORIGIN), boxAt(8.5, 64, 8.5)));
  }

  @Test
  void aBoxInGrassIsNotClear() {
    var blocks = new Terrain().with(new BlockPos(8, 64, 8), Blocks.GRASS.defaultBlockState());

    assertFalse(Relocation.isClear(blocks, holding(ORIGIN), boxAt(8.5, 64, 8.5)));
  }

  @Test
  void aBoxInAnotherReplaceablePlantIsNotClear() {
    var blocks = new Terrain().with(new BlockPos(8, 65, 8), Blocks.DEAD_BUSH.defaultBlockState());

    assertFalse(Relocation.isClear(blocks, holding(ORIGIN), boxAt(8.5, 64, 8.5)));
  }

  @Test
  void aBoxInAPlantNoPlacedBlockReplacesIsLeftToTheCollisionShape() {
    var blocks = new Terrain().with(new BlockPos(8, 64, 8), Blocks.POPPY.defaultBlockState());

    assertTrue(Relocation.isClear(blocks, holding(ORIGIN), boxAt(8.5, 64, 8.5)));
  }

  @Test
  void aBoxInASnowLayerIsLeftToTheCollisionShape() {
    var blocks = new Terrain().with(new BlockPos(8, 64, 8), Blocks.SNOW.defaultBlockState());

    assertTrue(Relocation.isClear(blocks, holding(ORIGIN), boxAt(8.5, 64, 8.5)));
  }

  @Test
  void aBoxInALightBlockIsLeftToTheCollisionShape() {
    var blocks = new Terrain().with(new BlockPos(8, 64, 8), Blocks.LIGHT.defaultBlockState());

    assertTrue(Relocation.isClear(blocks, holding(ORIGIN), boxAt(8.5, 64, 8.5)));
  }

  @Test
  void aBoxInAStructureVoidIsLeftToTheCollisionShape() {
    var blocks =
        new Terrain().with(new BlockPos(8, 64, 8), Blocks.STRUCTURE_VOID.defaultBlockState());

    assertTrue(Relocation.isClear(blocks, holding(ORIGIN), boxAt(8.5, 64, 8.5)));
  }

  @Test
  void grassBesideTheBoxDoesNotMakeItUnclear() {
    var blocks = new Terrain().with(new BlockPos(9, 64, 8), Blocks.GRASS.defaultBlockState());

    assertTrue(Relocation.isClear(blocks, holding(ORIGIN), boxAt(8.5, 64, 8.5)));
  }

  /// A chunk is held only when the game has it at full status and its entities are loaded.
  @Test
  void aChunkIsHeldOnlyWhenBothTheBlocksAndTheEntitiesAreThere() {
    long chunk = ORIGIN.toLong();
    LongPredicate yes = packed -> true;
    LongPredicate no = packed -> false;

    assertTrue(Relocation.held(yes, yes).test(chunk));
    assertFalse(Relocation.held(yes, no).test(chunk));
    assertFalse(Relocation.held(no, yes).test(chunk));
    assertFalse(Relocation.held(no, no).test(chunk));
  }

  /// Every shift, in whole cells as (x, y, z), that the search offers the game's own check for a
  /// box in open air of a held chunk, when that check refuses them all.
  private static List<List<Integer>> shiftsTriedInOpenAir() {
    var box = boxAt(8.5, 64, 8.5);
    var tried = new ArrayList<List<Integer>>();
    Relocation.firstFit(
        new Relocation.SearchInput(
            new Terrain(),
            farBorder(),
            holding(ORIGIN),
            moved -> {
              tried.add(
                  List.of(
                      (int) Math.round(moved.minX - box.minX),
                      (int) Math.round(moved.minY - box.minY),
                      (int) Math.round(moved.minZ - box.minZ)));
              return false;
            },
            new Vec3(8.5, 64, 8.5),
            box));

    return tried;
  }

  /// The place a box finds is the first one in the search order, so the search lists the shifts
  /// nearest first and, at the same length, higher, then lower x, then lower z.
  @Test
  void theSearchTriesShiftsNearestFirstThenHigherThenLowerXThenLowerZ() {
    var tried = shiftsTriedInOpenAir();

    assertEquals(
        List.of(
            List.of(0, 0, 0),
            List.of(0, 1, 0),
            List.of(-1, 0, 0),
            List.of(0, 0, -1),
            List.of(0, 0, 1),
            List.of(1, 0, 0),
            List.of(0, -1, 0),
            // Length sqrt 2: up and sideways, then level, then down, each by x then z.
            List.of(-1, 1, 0),
            List.of(0, 1, -1),
            List.of(0, 1, 1),
            List.of(1, 1, 0),
            List.of(-1, 0, -1),
            List.of(-1, 0, 1),
            List.of(1, 0, -1),
            List.of(1, 0, 1),
            List.of(-1, -1, 0),
            List.of(0, -1, -1),
            List.of(0, -1, 1),
            List.of(1, -1, 0)),
        tried.subList(0, 19));
  }

  @Test
  void theSearchReachesThreeSidewaysTwoDownAndEightUpAndNoFurther() {
    var tried = shiftsTriedInOpenAir();

    assertEquals(7 * 7 * 11, tried.size());
    assertEquals(-3, tried.stream().mapToInt(s -> s.get(0)).min().orElseThrow());
    assertEquals(3, tried.stream().mapToInt(s -> s.get(0)).max().orElseThrow());
    assertEquals(-3, tried.stream().mapToInt(s -> s.get(2)).min().orElseThrow());
    assertEquals(3, tried.stream().mapToInt(s -> s.get(2)).max().orElseThrow());
    assertEquals(-2, tried.stream().mapToInt(s -> s.get(1)).min().orElseThrow());
    assertEquals(8, tried.stream().mapToInt(s -> s.get(1)).max().orElseThrow());
  }

  @Test
  void theSearchPassesOverAFreeShiftInAChunkTheGameDoesNotHold() {
    // The box sits across the east edge of the origin chunk. Shifting it up keeps it across the
    // edge, and the game's own check calls every shift free, so only the held chunks rule out the
    // first two. The first shift that stays in the origin chunk is one cell west.
    var box = boxAt(15.9, 64, 0.5);
    var position = new Vec3(15.9, 64, 0.5);

    var spot =
        Relocation.firstFit(
            new Relocation.SearchInput(
                new Terrain(), farBorder(), holding(ORIGIN), moved -> true, position, box));

    assertEquals(Optional.of(position.add(-1, 0, 0)), spot);
  }

  @Test
  void theSearchStaysPutWhenTheBoxIsFreeInHeldChunks() {
    var box = boxAt(15.9, 64, 0.5);
    var position = new Vec3(15.9, 64, 0.5);

    var spot =
        Relocation.firstFit(
            new Relocation.SearchInput(
                new Terrain(), farBorder(), holding(ORIGIN, EAST), moved -> true, position, box));

    assertEquals(Optional.of(position), spot);
  }

  @Test
  void theSearchPassesOverAShiftTheGamesOwnCheckRefuses() {
    var box = boxAt(8.5, 64, 8.5);
    var position = new Vec3(8.5, 64, 8.5);

    var spot =
        Relocation.firstFit(
            new Relocation.SearchInput(
                new Terrain(),
                farBorder(),
                holding(ORIGIN),
                moved -> moved.minY >= box.minY + 2,
                position,
                box));

    assertEquals(Optional.of(position.add(0, 2, 0)), spot);
  }

  @Test
  void theSearchPassesOverAShiftThatMeetsAFillingCell() {
    var blocks = new Terrain().with(new BlockPos(8, 65, 8), Blocks.GRASS.defaultBlockState());
    var box = boxAt(8.5, 64, 8.5);
    var position = new Vec3(8.5, 64, 8.5);

    var spot =
        Relocation.firstFit(
            new Relocation.SearchInput(
                blocks, farBorder(), holding(ORIGIN), moved -> true, position, box));

    // The box stays in the grass's column for the unshifted place and the shift up, so the first
    // clear one is a cell west.
    assertEquals(Optional.of(position.add(-1, 0, 0)), spot);
  }

  @Test
  void theSearchFindsNothingWhenNoShiftIsFree() {
    var box = boxAt(8.5, 64, 8.5);

    var spot =
        Relocation.firstFit(
            new Relocation.SearchInput(
                new Terrain(),
                farBorder(),
                holding(ORIGIN),
                moved -> false,
                new Vec3(8.5, 64, 8.5),
                box));

    assertTrue(spot.isEmpty());
  }

  // The game's own check adds the border to its test only for an entity within 2 times the larger
  // of its width and 1 of the border (WorldBorder.isInsideCloseToBorder), so a spot across the
  // border from an entity further in is free to it. The search must refuse that spot whatever the
  // entity's distance.

  /// A border 100 cells wide centered on the origin, so its east edge is at x = 50 and its west
  /// edge at x = -50.
  private static WorldBorder borderOf100() {
    var border = new WorldBorder();
    border.setSize(100);
    return border;
  }

  @Test
  void aBoxAcrossTheBorderCrossesIt() {
    assertTrue(Relocation.crossesBorder(borderOf100(), boxAt(49.9, 64, 0.5)));
    assertTrue(Relocation.crossesBorder(borderOf100(), boxAt(-49.9, 64, 0.5)));
    assertTrue(Relocation.crossesBorder(borderOf100(), boxAt(0.5, 64, 50.1)));
    assertTrue(Relocation.crossesBorder(borderOf100(), boxAt(0.5, 64, -50.1)));
  }

  @Test
  void aBoxWhollyOutsideTheBorderCrossesIt() {
    assertTrue(Relocation.crossesBorder(borderOf100(), boxAt(60.5, 64, 0.5)));
  }

  @Test
  void aBoxInsideTheBorderDoesNotCrossIt() {
    assertFalse(Relocation.crossesBorder(borderOf100(), boxAt(49.5, 64, 0.5)));
    assertFalse(Relocation.crossesBorder(borderOf100(), boxAt(0.5, 64, 0.5)));
  }

  @Test
  void aBoxThatOnlyTouchesTheBorderDoesNotCrossIt() {
    // Its east face is at x = 50 exactly.
    assertFalse(Relocation.crossesBorder(borderOf100(), new AABB(49.4, 64, 0.2, 50.0, 65.8, 0.8)));
  }

  @Test
  void theSearchRefusesAShiftAcrossTheBorderFromAnEntityFurtherInThanTheGameLooks() {
    // The entity is 2.5 cells inside the east edge, further than the game's own check looks at the
    // border from, and the only shift the game's check accepts is 3 cells east, across the edge.
    var box = boxAt(47.5, 64, 0.5);
    var position = new Vec3(47.5, 64, 0.5);

    var spot =
        Relocation.firstFit(
            new Relocation.SearchInput(
                new Terrain(),
                borderOf100(),
                holding(new ChunkPos(2, 0), new ChunkPos(3, 0)),
                moved -> moved.minX >= box.minX + 3,
                position,
                box));

    assertTrue(spot.isEmpty());
  }

  @Test
  void theSearchStillTakesAShiftThatStaysInsideTheBorder() {
    var box = boxAt(47.5, 64, 0.5);
    var position = new Vec3(47.5, 64, 0.5);

    var spot =
        Relocation.firstFit(
            new Relocation.SearchInput(
                new Terrain(),
                borderOf100(),
                holding(new ChunkPos(2, 0), new ChunkPos(3, 0)),
                moved -> moved.minX >= box.minX + 2,
                position,
                box));

    // Two cells east puts the box at 49.5, inside; three would cross.
    assertEquals(Optional.of(position.add(2, 0, 0)), spot);
  }

  // A border centered on x.5 with an even size has its edges at x.5. The game's own collision
  // shape rounds those edges out to whole cells, so a box wholly past a half-cell edge can still
  // lie inside the shape, and only the border's own edges tell that it crosses.

  /// A border 100 cells wide centered on (0.5, 0.5), so its east edge is at x = 50.5 and its west
  /// edge at x = -49.5, and the same in z.
  private static WorldBorder halfCellBorder() {
    var border = new WorldBorder();
    border.setCenter(0.5, 0.5);
    border.setSize(100);
    return border;
  }

  @Test
  void aBoxWhollyPastAHalfCellEdgeCrossesIt() {
    var border = halfCellBorder();

    // Each box lies between the half-cell edge and the whole cell beyond it.
    assertTrue(Relocation.crossesBorder(border, new AABB(50.55, 64, 0.2, 51.0, 65.8, 0.8)));
    assertTrue(Relocation.crossesBorder(border, new AABB(-50.0, 64, 0.2, -49.55, 65.8, 0.8)));
    assertTrue(Relocation.crossesBorder(border, new AABB(0.2, 64, 50.55, 0.8, 65.8, 51.0)));
    assertTrue(Relocation.crossesBorder(border, new AABB(0.2, 64, -50.0, 0.8, 65.8, -49.55)));
  }

  @Test
  void aBoxThatOnlyTouchesAHalfCellEdgeDoesNotCrossIt() {
    var border = halfCellBorder();

    assertFalse(Relocation.crossesBorder(border, new AABB(50.0, 64, 0.2, 50.5, 65.8, 0.8)));
    assertFalse(Relocation.crossesBorder(border, new AABB(-49.5, 64, 0.2, -49.0, 65.8, 0.8)));
    assertFalse(Relocation.crossesBorder(border, new AABB(0.2, 64, 50.0, 0.8, 65.8, 50.5)));
    assertFalse(Relocation.crossesBorder(border, new AABB(0.2, 64, -49.5, 0.8, 65.8, -49.0)));
  }

  @Test
  void aBoxOverlappingTheBorderByLessThanTheGamesMarginDoesNotCrossIt() {
    var border = halfCellBorder();

    assertFalse(
        Relocation.crossesBorder(border, new AABB(50.0, 64, 0.2, 50.5 + 5.0E-8, 65.8, 0.8)));
    assertFalse(
        Relocation.crossesBorder(border, new AABB(-49.5 - 5.0E-8, 64, 0.2, -49.0, 65.8, 0.8)));
  }

  @Test
  void aBoxOverlappingTheBorderByMoreThanTheGamesMarginCrossesIt() {
    var border = halfCellBorder();

    assertTrue(Relocation.crossesBorder(border, new AABB(50.0, 64, 0.2, 50.5 + 1.0E-6, 65.8, 0.8)));
    assertTrue(
        Relocation.crossesBorder(border, new AABB(-49.5 - 1.0E-6, 64, 0.2, -49.0, 65.8, 0.8)));
  }

  // A border whose center differs in x and z has different edges along each, so a test of the z
  // edges that used the x edges would tell.

  /// A border 100 cells wide centered on (0.5, 20.5), so its x edges are 50.5 and -49.5 and its z
  /// edges are 70.5 and -29.5.
  private static WorldBorder offsetBorder() {
    var border = new WorldBorder();
    border.setCenter(0.5, 20.5);
    border.setSize(100);
    return border;
  }

  @Test
  void aBoxWhollyPastAZEdgeCrossesItWhateverTheXEdgesAre() {
    var border = offsetBorder();

    assertTrue(Relocation.crossesBorder(border, new AABB(0.2, 64, 70.55, 0.8, 65.8, 71.0)));
    assertTrue(Relocation.crossesBorder(border, new AABB(0.2, 64, -30.0, 0.8, 65.8, -29.55)));
  }

  @Test
  void aBoxThatOnlyTouchesAZEdgeDoesNotCrossItWhateverTheXEdgesAre() {
    var border = offsetBorder();

    assertFalse(Relocation.crossesBorder(border, new AABB(0.2, 64, 70.0, 0.8, 65.8, 70.5)));
    assertFalse(Relocation.crossesBorder(border, new AABB(0.2, 64, -29.5, 0.8, 65.8, -29.0)));
  }

  @Test
  void aBoxOverlappingAZEdgeByLessThanTheGamesMarginDoesNotCrossIt() {
    var border = offsetBorder();

    assertFalse(
        Relocation.crossesBorder(border, new AABB(0.2, 64, 70.0, 0.8, 65.8, 70.5 + 5.0E-8)));
    assertFalse(
        Relocation.crossesBorder(border, new AABB(0.2, 64, -29.5 - 5.0E-8, 0.8, 65.8, -29.0)));
  }

  @Test
  void aBoxOverlappingAZEdgeByMoreThanTheGamesMarginCrossesIt() {
    var border = offsetBorder();

    assertTrue(Relocation.crossesBorder(border, new AABB(0.2, 64, 70.0, 0.8, 65.8, 70.5 + 1.0E-6)));
    assertTrue(
        Relocation.crossesBorder(border, new AABB(0.2, 64, -29.5 - 1.0E-6, 0.8, 65.8, -29.0)));
  }

  @Test
  void theSearchRefusesAShiftThatPutsABoxWhollyPastAHalfCellEdge() {
    // A stand's box, 0.5 wide, at 2.5 cells inside the east edge at x = 50.5. The only shift the
    // game's check accepts is 3 cells east, which puts the box at 50.5 to 51.0: wholly outside the
    // border, though inside the whole cell its collision shape rounds the border out to.
    var box = new AABB(47.5, 64, 0.25, 48.0, 65.975, 0.75);
    var position = new Vec3(47.75, 64, 0.5);

    var spot =
        Relocation.firstFit(
            new Relocation.SearchInput(
                new Terrain(),
                halfCellBorder(),
                holding(new ChunkPos(2, 0), new ChunkPos(3, 0)),
                moved -> moved.minX >= box.minX + 3,
                position,
                box));

    assertTrue(spot.isEmpty());
  }

  // Void air passes isClear, and the game's own noCollision takes it for free space, so a spot
  // below the level's minimum build height has to be refused by the minimum itself, because a
  // shift must meet no edge of the world. The game bounds an entity only from below, so the top of
  // the build height
  // is left as the game has it. The default Terrain's minimum is -64.

  /// A box 0.6 wide and 2 high, whole numbers in y so a limit can be touched exactly.
  private static AABB tallBoxFrom(double y) {
    return new AABB(0.2, y, 0.2, 0.8, y + 2, 0.8);
  }

  @Test
  void aBoxBelowTheMinimumBuildHeightCrossesIt() {
    assertTrue(Relocation.crossesMinimumBuildHeight(new Terrain(), tallBoxFrom(-65)));
    assertTrue(Relocation.crossesMinimumBuildHeight(new Terrain(), tallBoxFrom(-64.5)));
  }

  @Test
  void aBoxWhollyBelowTheMinimumBuildHeightCrossesIt() {
    assertTrue(Relocation.crossesMinimumBuildHeight(new Terrain(), tallBoxFrom(-70)));
  }

  @Test
  void aBoxWhoseFloorRestsOnTheMinimumBuildHeightDoesNotCrossIt() {
    assertFalse(Relocation.crossesMinimumBuildHeight(new Terrain(), tallBoxFrom(-64)));
    assertFalse(Relocation.crossesMinimumBuildHeight(new Terrain(), tallBoxFrom(-63.5)));
  }

  @Test
  void aBoxInsideTheBuildHeightDoesNotCrossIt() {
    assertFalse(Relocation.crossesMinimumBuildHeight(new Terrain(), tallBoxFrom(64)));
  }

  @Test
  void aBoxOverlappingTheMinimumByLessThanTheGamesMarginDoesNotCrossIt() {
    assertFalse(Relocation.crossesMinimumBuildHeight(new Terrain(), tallBoxFrom(-64 - 5.0E-8)));
  }

  @Test
  void aBoxOverlappingTheMinimumByMoreThanTheGamesMarginCrossesIt() {
    assertTrue(Relocation.crossesMinimumBuildHeight(new Terrain(), tallBoxFrom(-64 - 1.0E-6)));
  }

  @Test
  void theMinimumBuildHeightIsTheLevelsOwn() {
    // A level whose floor is at 0, such as the nether.
    var nether = new Terrain().withBuildHeight(0, 256);

    assertTrue(Relocation.crossesMinimumBuildHeight(nether, tallBoxFrom(-1)));
    assertFalse(Relocation.crossesMinimumBuildHeight(nether, tallBoxFrom(0)));
  }

  @Test
  void theTopOfTheBuildHeightIsLeftAsTheGameHasIt() {
    assertFalse(Relocation.crossesMinimumBuildHeight(new Terrain(), tallBoxFrom(318)));
    assertFalse(Relocation.crossesMinimumBuildHeight(new Terrain(), tallBoxFrom(319)));
    assertFalse(Relocation.crossesMinimumBuildHeight(new Terrain(), tallBoxFrom(330)));
  }

  @Test
  void theSearchRefusesAShiftBelowTheMinimumBuildHeight() {
    // A stand at the floor of the level, with the void below it free to the game's check. Both
    // shifts down, to -65 and -66, are below the minimum.
    var box = tallBoxFrom(-64);
    var position = new Vec3(0.5, -64, 0.5);

    var spot =
        Relocation.firstFit(
            new Relocation.SearchInput(
                new Terrain(),
                farBorder(),
                holding(ORIGIN),
                moved -> moved.minY < box.minY,
                position,
                box));

    assertTrue(spot.isEmpty());
  }

  @Test
  void theSearchStillTakesAShiftThatRestsOnTheMinimumBuildHeight() {
    var box = tallBoxFrom(-63);
    var position = new Vec3(0.5, -63, 0.5);

    var spot =
        Relocation.firstFit(
            new Relocation.SearchInput(
                new Terrain(),
                farBorder(),
                holding(ORIGIN),
                moved -> moved.minY == box.minY - 1,
                position,
                box));

    assertEquals(Optional.of(position.add(0, -1, 0)), spot);
  }

  @Test
  void theSearchRefusesAShiftSidewaysOfABoxAlreadyBelowTheMinimumBuildHeight() {
    // The box stands half a cell in the void and only shifts that keep its height are free, so the
    // minimum refuses every shift, not only the ones that go down.
    var box = tallBoxFrom(-64.5);
    var position = new Vec3(0.5, -64.5, 0.5);

    var spot =
        Relocation.firstFit(
            new Relocation.SearchInput(
                new Terrain(),
                farBorder(),
                holding(ORIGIN),
                moved -> moved.minY == box.minY,
                position,
                box));

    assertTrue(spot.isEmpty());
  }

  @Test
  void theSearchLeavesTheTopOfTheBuildHeightAsTheGameHasIt() {
    // The nether's build height ends at 256 and the box reaches above it. The game bounds an entity
    // only from below, so the search does not move it for that.
    var nether = new Terrain().withBuildHeight(0, 256);
    var box = tallBoxFrom(255);
    var position = new Vec3(0.5, 255, 0.5);

    var spot =
        Relocation.firstFit(
            new Relocation.SearchInput(
                nether, farBorder(), holding(ORIGIN), moved -> true, position, box));

    assertEquals(Optional.of(position), spot);
  }

  // Which entities a written cell moves: those whose box overlaps the cell's
  // collision shape for that entity, taken where it stands. The empty context has no entity and
  // takes any shape to be below it, so powder snow is empty to it and scaffolding is always the
  // stable shape, a plate across the top on four corner legs. The first three cases below each
  // answer the other way for the empty context.

  /// The entity, made in no level, standing with its feet at the position.
  private static <T extends Entity> T standing(T entity, double x, double y, double z) {
    entity.setPos(x, y, z);
    return entity;
  }

  /// A falling block that has fallen the given distance, which decides powder snow's shape for it.
  private static FallingBlockEntity fallingBlock(float fallDistance) {
    var block = new FallingBlockEntity(EntityType.FALLING_BLOCK, null);
    block.fallDistance = fallDistance;
    return block;
  }

  private static ItemEntity item() {
    return new ItemEntity(EntityType.ITEM, null);
  }

  private static ArmorStand armorStand() {
    return new ArmorStand(EntityType.ARMOR_STAND, null);
  }

  private static final BlockPos CELL = new BlockPos(8, 64, 8);

  @Test
  void aFallingBlockMeetsACellWrittenAsPowderSnow() {
    // Powder snow is a whole block to a falling block whose fall distance is at most 2.5.
    var blocks = new Terrain().with(CELL, Blocks.POWDER_SNOW.defaultBlockState());
    var sand = standing(fallingBlock(0), 8.5, 64, 8.5);

    assertTrue(Relocation.meetsCell(blocks, CELL, sand));
  }

  @Test
  void anItemOnTheFloorOfUnstableScaffoldingMeetsIt() {
    // Scaffolding that rests on nothing below is a plate 2/16 high at its floor to an entity whose
    // feet are in the cell. An item 0.25 high at the middle of the floor misses the stable shape.
    BlockState scaffolding =
        Blocks.SCAFFOLDING
            .defaultBlockState()
            .setValue(BlockStateProperties.STABILITY_DISTANCE, 1)
            .setValue(BlockStateProperties.BOTTOM, true);
    var blocks = new Terrain().with(CELL, scaffolding);
    var dropped = standing(item(), 8.5, 64, 8.5);

    assertTrue(Relocation.meetsCell(blocks, CELL, dropped));
  }

  @Test
  void anEntityInsideScaffoldingDoesNotMeetIt() {
    // Scaffolding is solid only to an entity above it, so one inside passes through, though its
    // box reaches the top plate of the stable shape.
    var blocks = new Terrain().with(CELL, Blocks.SCAFFOLDING.defaultBlockState());
    var stand = standing(armorStand(), 8.5, 64.5, 8.5);

    assertFalse(Relocation.meetsCell(blocks, CELL, stand));
  }

  @Test
  void anEntityStandingOnScaffoldingDoesNotMeetIt() {
    // Its feet are on the top face, where the scaffolding is solid to it, but its box only touches
    // the cell.
    var blocks = new Terrain().with(CELL, Blocks.SCAFFOLDING.defaultBlockState());
    var stand = standing(armorStand(), 8.5, 65, 8.5);

    assertFalse(Relocation.meetsCell(blocks, CELL, stand));
  }

  @Test
  void anEntityMeetsASolidCellItStandsIn() {
    var blocks = new Terrain().with(CELL, Blocks.STONE.defaultBlockState());
    var stand = standing(armorStand(), 8.5, 64, 8.5);

    assertTrue(Relocation.meetsCell(blocks, CELL, stand));
  }

  @Test
  void aFallingBlockThatHasFallenFarMissesPowderSnowBelowItsFeet() {
    // To an entity whose fall distance is over 2.5, powder snow is a block 0.9 high, checked before
    // the game asks whether the entity is a falling block. Sand with its feet at 0.95 in the cell
    // misses it, while the same sand that has not fallen meets the whole block.
    var blocks = new Terrain().with(CELL, Blocks.POWDER_SNOW.defaultBlockState());
    var fallen = standing(fallingBlock(3), 8.5, 64.95, 8.5);
    var resting = standing(fallingBlock(0), 8.5, 64.95, 8.5);

    assertFalse(Relocation.meetsCell(blocks, CELL, fallen));
    assertTrue(Relocation.meetsCell(blocks, CELL, resting));
  }

  @Test
  void aFallingBlockIsMovedOutOfACellWrittenAsPowderSnow() {
    // The cell's shape is empty to the empty context, so a search that skipped such a cell would
    // leave the sand inside. The sand has not fallen, so the shape is a whole block to it.
    var blocks = new Terrain().with(CELL, Blocks.POWDER_SNOW.defaultBlockState());
    var sand = standing(fallingBlock(0), 8.5, 64, 8.5);
    var moved = new ArrayList<Entity>();

    boolean done = Relocation.relocateFrom(blocks, CELL, List.of(sand), moved::add);

    assertTrue(done);
    assertEquals(List.of(sand), moved);
  }

  @Test
  void noEntityIsMovedOutOfACellWrittenAsGrass() {
    // Grass has no collision shape, though it blocks a shift into it.
    var blocks = new Terrain().with(CELL, Blocks.GRASS.defaultBlockState());
    var stand = standing(armorStand(), 8.5, 64, 8.5);
    var moved = new ArrayList<Entity>();

    boolean done = Relocation.relocateFrom(blocks, CELL, List.of(stand), moved::add);

    assertTrue(done);
    assertEquals(List.of(), moved);
  }

  @Test
  void aCellFailsWhenAnEntityInItHasNowhereToGo() {
    // `moveOut` answers false for an entity it could not move, which is left inside the cell, so
    // the cell fails the transaction.
    var blocks = new Terrain().with(CELL, Blocks.STONE.defaultBlockState());
    var stand = standing(armorStand(), 8.5, 64, 8.5);
    var tried = new ArrayList<Entity>();

    boolean done =
        Relocation.relocateFrom(
            blocks,
            CELL,
            List.of(stand),
            entity -> {
              tried.add(entity);
              return false;
            });

    assertFalse(done);
    assertEquals(List.of(stand), tried);
  }
}
