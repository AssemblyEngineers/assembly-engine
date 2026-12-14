package org.assemblyengine.sync.mod.v1_20_1;

import java.util.List;
import java.util.Optional;
import java.util.function.Function;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.AmethystClusterBlock;
import net.minecraft.world.level.block.BambooSaplingBlock;
import net.minecraft.world.level.block.BambooStalkBlock;
import net.minecraft.world.level.block.BannerBlock;
import net.minecraft.world.level.block.BaseCoralPlantTypeBlock;
import net.minecraft.world.level.block.BaseCoralWallFanBlock;
import net.minecraft.world.level.block.BasePressurePlateBlock;
import net.minecraft.world.level.block.BaseRailBlock;
import net.minecraft.world.level.block.BellBlock;
import net.minecraft.world.level.block.BigDripleafBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.BubbleColumnBlock;
import net.minecraft.world.level.block.BushBlock;
import net.minecraft.world.level.block.CactusBlock;
import net.minecraft.world.level.block.CakeBlock;
import net.minecraft.world.level.block.CandleBlock;
import net.minecraft.world.level.block.CandleCakeBlock;
import net.minecraft.world.level.block.CarpetBlock;
import net.minecraft.world.level.block.CaveVinesBlock;
import net.minecraft.world.level.block.CaveVinesPlantBlock;
import net.minecraft.world.level.block.CeilingHangingSignBlock;
import net.minecraft.world.level.block.CocoaBlock;
import net.minecraft.world.level.block.DiodeBlock;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.DoublePlantBlock;
import net.minecraft.world.level.block.FaceAttachedHorizontalDirectionalBlock;
import net.minecraft.world.level.block.FrogspawnBlock;
import net.minecraft.world.level.block.GrindstoneBlock;
import net.minecraft.world.level.block.HangingRootsBlock;
import net.minecraft.world.level.block.KelpBlock;
import net.minecraft.world.level.block.KelpPlantBlock;
import net.minecraft.world.level.block.LadderBlock;
import net.minecraft.world.level.block.LanternBlock;
import net.minecraft.world.level.block.MangrovePropaguleBlock;
import net.minecraft.world.level.block.MultifaceBlock;
import net.minecraft.world.level.block.PitcherCropBlock;
import net.minecraft.world.level.block.PointedDripstoneBlock;
import net.minecraft.world.level.block.RedStoneWireBlock;
import net.minecraft.world.level.block.RedstoneWallTorchBlock;
import net.minecraft.world.level.block.SnowLayerBlock;
import net.minecraft.world.level.block.SoulFireBlock;
import net.minecraft.world.level.block.SporeBlossomBlock;
import net.minecraft.world.level.block.StandingSignBlock;
import net.minecraft.world.level.block.SugarCaneBlock;
import net.minecraft.world.level.block.TorchBlock;
import net.minecraft.world.level.block.TripWireHookBlock;
import net.minecraft.world.level.block.TwistingVinesBlock;
import net.minecraft.world.level.block.TwistingVinesPlantBlock;
import net.minecraft.world.level.block.VineBlock;
import net.minecraft.world.level.block.WallBannerBlock;
import net.minecraft.world.level.block.WallSignBlock;
import net.minecraft.world.level.block.WallTorchBlock;
import net.minecraft.world.level.block.WeepingVinesBlock;
import net.minecraft.world.level.block.WeepingVinesPlantBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BooleanProperty;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import org.assemblyengine.sync.protocol.Registry;

/// Reads a block's support and partner traits from the game. A state's support is the one
/// neighboring cell other than its partner that its block's `canSurvive` checks, which the game
/// removes the state without. Its partner is the cell above or below that holds the other half of a
/// door or a tall plant, which the block's `updateShape` turns the state to air without.
final class SupportTrait {
  // The faces a vine can have: every direction but down.
  private static final List<Direction> VINE_FACES =
      List.of(Direction.UP, Direction.NORTH, Direction.SOUTH, Direction.WEST, Direction.EAST);
  // A pitcher crop grows its upper half at this age, the private DOUBLE_PLANT_AGE_INTERSECTION of
  // PitcherCropBlock. Below it, the lower half is the whole plant.
  private static final int PITCHER_TWO_CELLS_AGE = 3;

  private SupportTrait() {}

  /// The rules of a block's support trait, empty when no state of it has support.
  static List<Registry.Rule> support(Block block) {
    return TraitRules.of(block, SupportTrait::supportOf, Registry.Rule::new);
  }

  /// The rules of a block's partner trait, empty when no state of it has a partner.
  static List<Registry.Rule> partner(Block block) {
    return TraitRules.of(block, SupportTrait::partnerOf, Registry.Rule::new);
  }

  /// The direction from a state's cell to its support, or empty when the game keeps it in place by
  /// no neighbor other than its partner or by more than one. The upper half of a door or a tall
  /// plant stands on its lower half, which is its partner, so it has none.
  static Optional<Registry.Direction> supportOf(BlockState state) {
    Optional<Direction> partner = towardPartner(state);
    return towardSupport(state)
        .filter(direction -> !partner.equals(Optional.of(direction)))
        .map(direction -> Registry.Direction.valueOf(direction.name()));
  }

  /// The direction from a state's cell to its partner, or empty when it has none.
  static Optional<Registry.Direction> partnerOf(BlockState state) {
    return towardPartner(state).map(direction -> Registry.Direction.valueOf(direction.name()));
  }

  /// The game's direction to the other half of a door or a tall plant: up from the lower half, down
  /// from the upper. A pitcher crop too young to have grown its upper half has none below it.
  private static Optional<Direction> towardPartner(BlockState state) {
    Block block = state.getBlock();
    DoubleBlockHalf half;
    if (block instanceof DoorBlock) {
      half = state.getValue(DoorBlock.HALF);
    } else if (block instanceof DoublePlantBlock) {
      half = state.getValue(DoublePlantBlock.HALF);
    } else {
      return Optional.empty();
    }
    if (half == DoubleBlockHalf.UPPER) {
      return Optional.of(Direction.DOWN);
    }
    if (block instanceof PitcherCropBlock
        && state.getValue(PitcherCropBlock.AGE) < PITCHER_TWO_CELLS_AGE) {
      return Optional.empty();
    }
    return Optional.of(Direction.UP);
  }

  /// The game's direction to the one neighbor its `canSurvive` keeps a state in place by, which may
  /// be its partner. A subclass is tested before the class it extends, because it keeps its states
  /// in place differently.
  private static Optional<Direction> towardSupport(BlockState state) {
    Block block = state.getBlock();
    // A grindstone has a face, but its canSurvive is always true.
    if (block instanceof GrindstoneBlock) {
      return Optional.empty();
    }
    if (block instanceof FaceAttachedHorizontalDirectionalBlock) {
      Direction facing = state.getValue(FaceAttachedHorizontalDirectionalBlock.FACING);
      return Optional.of(
          switch (state.getValue(FaceAttachedHorizontalDirectionalBlock.FACE)) {
            case FLOOR -> Direction.DOWN;
            case CEILING -> Direction.UP;
            case WALL -> facing.getOpposite();
          });
    }
    if (block instanceof BellBlock) {
      // A bell on two walls checks only the wall its facing points at.
      return Optional.of(
          switch (state.getValue(BellBlock.ATTACHMENT)) {
            case FLOOR -> Direction.DOWN;
            case CEILING -> Direction.UP;
            case SINGLE_WALL, DOUBLE_WALL -> state.getValue(BellBlock.FACING);
          });
    }
    if (block instanceof WallTorchBlock) {
      return Optional.of(state.getValue(WallTorchBlock.FACING).getOpposite());
    }
    if (block instanceof RedstoneWallTorchBlock) {
      return Optional.of(state.getValue(RedstoneWallTorchBlock.FACING).getOpposite());
    }
    if (block instanceof LadderBlock) {
      return Optional.of(state.getValue(LadderBlock.FACING).getOpposite());
    }
    if (block instanceof WallSignBlock) {
      return Optional.of(state.getValue(WallSignBlock.FACING).getOpposite());
    }
    if (block instanceof WallBannerBlock) {
      return Optional.of(state.getValue(WallBannerBlock.FACING).getOpposite());
    }
    if (block instanceof TripWireHookBlock) {
      return Optional.of(state.getValue(TripWireHookBlock.FACING).getOpposite());
    }
    if (block instanceof BaseCoralWallFanBlock) {
      return Optional.of(state.getValue(BaseCoralWallFanBlock.FACING).getOpposite());
    }
    if (block instanceof AmethystClusterBlock) {
      return Optional.of(state.getValue(AmethystClusterBlock.FACING).getOpposite());
    }
    if (block instanceof CocoaBlock) {
      // A cocoa pod faces the log it grows on.
      return Optional.of(state.getValue(CocoaBlock.FACING));
    }
    if (block instanceof PointedDripstoneBlock) {
      return Optional.of(state.getValue(PointedDripstoneBlock.TIP_DIRECTION).getOpposite());
    }
    if (block instanceof LanternBlock) {
      return Optional.of(state.getValue(LanternBlock.HANGING) ? Direction.UP : Direction.DOWN);
    }
    if (block instanceof MangrovePropaguleBlock) {
      return Optional.of(
          state.getValue(MangrovePropaguleBlock.HANGING) ? Direction.UP : Direction.DOWN);
    }
    if (block instanceof MultifaceBlock) {
      // The game removes glow lichen or a sculk vein on one face when the block on that face goes.
      // On several faces it drops only the face whose block went, so no one neighbor keeps it.
      return onlyFace(state, List.of(Direction.values()), MultifaceBlock::getFaceProperty);
    }
    if (block instanceof VineBlock) {
      // A vine on a wall is also kept by a vine above it with the same face, so only a vine on the
      // block above and on no wall hangs from one neighbor alone.
      return onlyFace(state, VINE_FACES, VineBlock::getPropertyForFace)
          .filter(face -> face == Direction.UP);
    }
    if (hangs(block)) {
      return Optional.of(Direction.UP);
    }
    if (stands(block)) {
      return Optional.of(Direction.DOWN);
    }
    return Optional.empty();
  }

  /// The one face of those given that a state has, or empty when it has none or several.
  private static Optional<Direction> onlyFace(
      BlockState state, List<Direction> faces, Function<Direction, BooleanProperty> property) {
    List<Direction> had =
        faces.stream().filter(face -> state.getValue(property.apply(face))).toList();
    return had.size() == 1 ? Optional.of(had.get(0)) : Optional.empty();
  }

  /// Whether every state of a block hangs from the cell above it.
  private static boolean hangs(Block block) {
    return block instanceof CeilingHangingSignBlock
        || block instanceof SporeBlossomBlock
        || block instanceof HangingRootsBlock
        || block instanceof WeepingVinesBlock
        || block instanceof WeepingVinesPlantBlock
        || block instanceof CaveVinesBlock
        || block instanceof CaveVinesPlantBlock;
  }

  /// Whether every state of a block stands on the cell below it. The upper half of a door or a tall
  /// plant stands on its lower half.
  private static boolean stands(Block block) {
    return block instanceof TwistingVinesBlock
        || block instanceof TwistingVinesPlantBlock
        || block instanceof KelpBlock
        || block instanceof KelpPlantBlock
        || block instanceof TorchBlock
        || block instanceof StandingSignBlock
        || block instanceof BannerBlock
        || block instanceof BushBlock
        || block instanceof BasePressurePlateBlock
        || block instanceof BaseRailBlock
        || block instanceof CarpetBlock
        || block instanceof RedStoneWireBlock
        || block instanceof DiodeBlock
        || block instanceof DoorBlock
        || block instanceof CandleBlock
        || block instanceof CandleCakeBlock
        || block instanceof CakeBlock
        || block instanceof SnowLayerBlock
        || block instanceof CactusBlock
        || block instanceof SugarCaneBlock
        || block instanceof BambooStalkBlock
        || block instanceof BambooSaplingBlock
        || block instanceof BaseCoralPlantTypeBlock
        || block instanceof BigDripleafBlock
        || block instanceof FrogspawnBlock
        || block instanceof BubbleColumnBlock
        || block instanceof SoulFireBlock;
  }
}
