package org.assemblyengine.sync.mod.v1_20_1;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.SupportType;
import net.minecraft.world.level.block.state.BlockState;
import org.assemblyengine.sync.protocol.Registry;

/// Reads a block's sturdy trait from the game. A face of a state is sturdy when the game's
/// `isFaceSturdy` with `SupportType.FULL` says so, which is what a fence, a pane, bars or a wall
/// asks of the cell it connects to. The game answers for a state in no world and at no position,
/// the way it caches the answer for every state of a block whose shape does not depend on its
/// surroundings, so a dump of the same game and mods is the same bytes.
final class SturdyTrait {
  private SturdyTrait() {}

  /// The rules of a block's sturdy trait, empty when no state of it has a sturdy face.
  static List<Registry.FaceRule> sturdy(Block block) {
    return TraitRules.of(block, SturdyTrait::sturdyOf, Registry.FaceRule::new);
  }

  /// The sturdy faces of a state, in the protocol's direction order, or empty when it has none.
  static Optional<List<Registry.Direction>> sturdyOf(BlockState state) {
    var faces = new ArrayList<Registry.Direction>();
    for (Registry.Direction face : Registry.Direction.values()) {
      Direction direction = Direction.valueOf(face.name());
      if (state.isFaceSturdy(
          EmptyBlockGetter.INSTANCE, BlockPos.ZERO, direction, SupportType.FULL)) {
        faces.add(face);
      }
    }
    return faces.isEmpty() ? Optional.empty() : Optional.of(faces);
  }
}
