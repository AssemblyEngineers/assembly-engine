package org.assemblyengine.sync.mod.v1_20_1;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.function.LongPredicate;
import java.util.function.Predicate;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.border.WorldBorder;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.BooleanOp;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.assemblyengine.sync.protocol.Position;

/// Moves entities out of cells that became solid.
///
/// An entity whose box overlaps the collision shape a written cell has for it moves to the first
/// place, in the order nearest, then up before down, then lower x, then lower z, within the reach
/// of 3 sideways, 2 down and 8 up where its box fits; when there is none, the cell has nowhere for
/// it to go and the transaction fails with `no_safe_position`. A place counts only where the game
/// holds every chunk the box touches and the box stays inside the world border and above the
/// level's minimum build height and meets no block, no entity that blocks it and no cell that fills
/// itself: a replaceable block other than air, snow, a light block, a structure void or a holder of
/// a fluid. Every method MUST run on the server thread, with the chunks of the cells' reach loaded
/// together with their entities, since an entity at most 16 wide whose box overlaps a cell has its
/// position within 8 of the cell along x and z, which may be in a neighbor chunk.
final class Relocation {
  // Half the widest box the relocation covers: how far along x or z an entity's position can be
  // from a cell its box overlaps.
  private static final int ENTITY_REACH = 8;
  private static final int REACH_SIDEWAYS = 3;
  private static final int REACH_DOWN = 2;
  private static final int REACH_UP = 8;
  private static final double EDGE = 1.0E-7;

  /// One step of the search, in cells.
  private record Offset(int dx, int dy, int dz) {
    long distanceSquared() {
      return (long) dx * dx + (long) dy * dy + (long) dz * dz;
    }
  }

  /// The level checks and entity geometry used to search for a safe spot.
  record SearchInput(
      BlockGetter blocks,
      WorldBorder border,
      LongPredicate held,
      Predicate<AABB> free,
      Vec3 position,
      AABB box) {}

  // Nearest first; at the same distance up before down, then by x and z, so the choice is the same
  // wherever the search starts.
  private static final List<Offset> OFFSETS = offsets();

  /// Every offset within the reach, nearest first.
  private static List<Offset> offsets() {
    var all = new ArrayList<Offset>();
    for (int dy = -REACH_DOWN; dy <= REACH_UP; dy++) {
      for (int dx = -REACH_SIDEWAYS; dx <= REACH_SIDEWAYS; dx++) {
        for (int dz = -REACH_SIDEWAYS; dz <= REACH_SIDEWAYS; dz++) {
          all.add(new Offset(dx, dy, dz));
        }
      }
    }

    all.sort(
        Comparator.comparingLong(Offset::distanceSquared)
            .thenComparing(Comparator.comparingInt(Offset::dy).reversed())
            .thenComparingInt(Offset::dx)
            .thenComparingInt(Offset::dz));
    return List.copyOf(all);
  }

  /// Moves the entities out of the solid cells among the given ones, and returns the first of them,
  /// in the order given, with an entity that has nowhere to go.
  Optional<Position> relocate(ServerLevel level, List<Position> cells) {
    for (Position cell : cells) {
      if (!relocateFrom(level, CellAccess.blockPos(cell))) {
        return Optional.of(cell);
      }
    }

    return Optional.empty();
  }

  /// Moves every entity out of one cell, or returns false when one has nowhere to go.
  private static boolean relocateFrom(ServerLevel level, BlockPos at) {
    List<Entity> found = level.getEntities((Entity) null, searchBox(level, at), any -> true);
    return relocateFrom(level, at, found, entity -> moveOut(level, entity));
  }

  /// Moves out, through `moveOut`, each of the found entities that meets the cell, and returns
  /// false at the first that has nowhere to go. No cell is skipped for a shape the empty context
  /// calls empty: powder snow is empty to it and a whole block to a falling block whose fall
  /// distance is at most 2.5.
  static boolean relocateFrom(
      BlockGetter blocks, BlockPos at, List<Entity> found, Predicate<Entity> moveOut) {
    for (Entity entity : found) {
      if (meetsCell(blocks, at, entity) && !moveOut.test(entity)) {
        return false;
      }
    }
    return true;
  }

  /// Moves the entity to its safe spot, or returns false when it has none.
  private static boolean moveOut(ServerLevel level, Entity entity) {
    Optional<Vec3> spot = safeSpot(level, entity);
    spot.ifPresent(free -> move(level, entity, free));
    return spot.isPresent();
  }

  /// The box the game is asked for the entities that may overlap a cell: within 8 of the cell along
  /// x and z, and the level's whole build height. The game looks an entity up by the section its
  /// position lies in, widening the box by only 2 along x and z, by 4 down and not at all up, and
  /// returns it when its box meets this one. Asking for the cell's own box would then miss an
  /// entity whose position is further than 2 from the cell along x or z, and one whose box hangs
  /// down from a position in a section above. An entity at most 16 wide whose box overlaps the cell
  /// and whose position lies in the build height has its position in this box, and its box meets
  /// this one, which holds the cell; [#meetsCell] then keeps the ones that overlap the cell's shape
  /// for them.
  static AABB searchBox(LevelHeightAccessor level, BlockPos at) {
    return new AABB(
        at.getX() - ENTITY_REACH,
        level.getMinBuildHeight(),
        at.getZ() - ENTITY_REACH,
        at.getX() + 1 + ENTITY_REACH,
        level.getMaxBuildHeight(),
        at.getZ() + 1 + ENTITY_REACH);
  }

  /// Whether the entity's box overlaps the collision shape the cell's block has for that entity,
  /// the shape the game gives it where it stands, as `noCollision` takes it in [#safeSpot]. A block
  /// whose shape depends on the entity answers otherwise for the empty context, which has no entity
  /// and takes every shape to be below it: powder snow is a whole block to a falling block whose
  /// fall distance is at most 2.5, a block 0.9 high to any entity whose fall distance is over 2.5
  /// and empty to the empty context, and unstable scaffolding is a plate at its floor to an entity
  /// standing in it and a plate at its top on four legs to the empty context. Judging the cell
  /// without the entity would leave one the block traps and move one it lets through.
  static boolean meetsCell(BlockGetter blocks, BlockPos at, Entity entity) {
    VoxelShape shape =
        blocks
            .getBlockState(at)
            .getCollisionShape(blocks, at, CollisionContext.of(entity))
            .move(at.getX(), at.getY(), at.getZ());
    return Shapes.joinIsNotEmpty(shape, Shapes.create(entity.getBoundingBox()), BooleanOp.AND);
  }

  /// The nearest place, by the order of [#OFFSETS], where the entity's box meets no block, no other
  /// entity that blocks it and no edge of the world.
  private static Optional<Vec3> safeSpot(ServerLevel level, Entity entity) {
    LongPredicate held =
        held(
            chunk ->
                level.getChunkSource().getChunkNow(ChunkPos.getX(chunk), ChunkPos.getZ(chunk))
                    != null,
            level::areEntitiesLoaded);
    return firstFit(
        new SearchInput(
            level,
            level.getWorldBorder(),
            held,
            moved -> level.noCollision(entity, moved),
            entity.position(),
            entity.getBoundingBox()));
  }

  /// The first place, in the order of [#OFFSETS], where the box stays inside the world border and
  /// above the level's minimum build height, is clear (see [#isClear]) and passes the game's own
  /// `noCollision` check, given here as `free`. `noCollision` passes over a chunk the game does not
  /// hold at full status, and it takes a block with no collision shape, such as grass or fire, for
  /// free space, so `isClear` closes both gaps. It also adds the border to its test only for an
  /// entity within 2 times the larger of its width and 1 of the border, so a shift that crosses the
  /// border from further in would pass; [#crossesBorder] closes that. It reads the void below the
  /// level as air, so a shift out of the bottom would pass too; [#crossesMinimumBuildHeight] closes
  /// that.
  static Optional<Vec3> firstFit(SearchInput input) {
    for (Offset step : OFFSETS) {
      AABB moved = input.box().move(step.dx(), step.dy(), step.dz());
      if (!crossesBorder(input.border(), moved)
          && !crossesMinimumBuildHeight(input.blocks(), moved)
          && isClear(input.blocks(), input.held(), moved)
          && input.free().test(moved)) {
        return Optional.of(input.position().add(step.dx(), step.dy(), step.dz()));
      }
    }

    return Optional.empty();
  }

  /// Whether the box lies, even in part, outside the world border. It compares the border's own
  /// edges, not the game's `getCollisionShape()`, which rounds the border out to whole cells and so
  /// leaves a box beyond a half-cell edge free. An edge is the center plus or minus half the size,
  /// so it lies on a half cell when the center is on a half cell and the size is even, and when the
  /// center is on a whole cell and the size is odd. A box that only touches the border, or overlaps
  /// it by less than the game's margin, does not cross it.
  static boolean crossesBorder(WorldBorder border, AABB box) {
    AABB inside = box.deflate(EDGE);
    return inside.minX < border.getMinX()
        || inside.maxX > border.getMaxX()
        || inside.minZ < border.getMinZ()
        || inside.maxZ > border.getMaxZ();
  }

  /// Whether the box lies, even in part, in a cell below the level's minimum build height, where
  /// the void reads as air. The top of the build height is left as the game has it, because the
  /// game bounds an entity only from below. A box whose floor rests on the minimum, or that
  /// overlaps it by less than the game's margin, fills only cells inside and does not cross.
  static boolean crossesMinimumBuildHeight(BlockGetter blocks, AABB box) {
    AABB inside = box.deflate(EDGE);
    return Mth.floor(inside.minY) < blocks.getMinBuildHeight();
  }

  /// Whether a chunk is held: the game has it at full status, so its blocks are there to be read,
  /// and its entities are loaded, so the entities that block a spot are there to be found. Neither
  /// predicate loads the chunk: the transaction's tickets keep only the chunks of its cells' reach
  /// that are generated, and a chunk beyond them is held only when something else holds it, so a
  /// spot there is left to the next offset instead of asking the game to generate or load terrain
  /// here. Both clauses apply: the spot lies only in chunks the game holds at full status with
  /// their entities loaded.
  static LongPredicate held(LongPredicate atFullStatus, LongPredicate entitiesLoaded) {
    return chunk -> atFullStatus.test(chunk) && entitiesLoaded.test(chunk);
  }

  /// Whether the box is in chunks the game holds and meets no cell that fills itself: a replaceable
  /// block other than air, snow, a light block, a structure void or a holder of a fluid. The test
  /// for any other cell, a fluid among them, which blocks only by its collision shape, and for
  /// entities is the game's own `noCollision`, which this does not repeat.
  static boolean isClear(BlockGetter blocks, LongPredicate held, AABB box) {
    // The game's own margin, so a box that only touches a cell does not overlap it.
    AABB inside = box.deflate(EDGE);
    var at = new BlockPos.MutableBlockPos();
    for (int x = Mth.floor(inside.minX); x <= Mth.floor(inside.maxX); x++) {
      for (int z = Mth.floor(inside.minZ); z <= Mth.floor(inside.maxZ); z++) {
        if (!held.test(ChunkPos.asLong(x >> 4, z >> 4))) {
          return false;
        }
        for (int y = Mth.floor(inside.minY); y <= Mth.floor(inside.maxY); y++) {
          at.set(x, y, z);
          if (fillsItsCell(blocks.getBlockState(at))) {
            return false;
          }
        }
      }
    }

    return true;
  }

  /// Whether a cell with this block is taken whole wherever the box overlaps it, though the block
  /// may have no collision shape that `noCollision` would see. In 1.20.1 the game's flag for being
  /// replaced is set on grass, fire and glow lichen, which a placed block replaces, and also on
  /// water, lava and a bubble column, on air, and on snow layers, light blocks and structure voids.
  /// A fluid is free space judged by its collision shape, as is air, so a cod beside a stone write
  /// under water has water to move into; the flag does not make those fill their cell.
  private static boolean fillsItsCell(BlockState state) {
    return state.canBeReplaced()
        && state.getFluidState().isEmpty()
        && !state.isAir()
        && !state.is(Blocks.SNOW)
        && !state.is(Blocks.LIGHT)
        && !state.is(Blocks.STRUCTURE_VOID);
  }

  /// Puts the entity at the spot, through the player's own teleport when it is a player, which
  /// tells the client.
  private static void move(ServerLevel level, Entity entity, Vec3 spot) {
    if (entity instanceof ServerPlayer player) {
      player.teleportTo(level, spot.x, spot.y, spot.z, player.getYRot(), player.getXRot());
    } else {
      entity.teleportTo(spot.x, spot.y, spot.z);
    }
  }
}
