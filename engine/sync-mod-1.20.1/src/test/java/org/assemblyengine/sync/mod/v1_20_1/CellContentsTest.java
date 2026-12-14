package org.assemblyengine.sync.mod.v1_20_1;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashMap;
import java.util.Map;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import org.assemblyengine.sync.protocol.Content;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

/// Pins how a content becomes the game's block state for a write: the inverse of how a cell becomes
/// a content for a snapshot, so what the mod reads back is what it wrote.
@ExtendWith(GameBootstrap.class)
class CellContentsTest {
  @Test
  void aContentNamesTheStateWithEveryPropertyItSets() {
    var content =
        new Content.Plain(
            "minecraft:oak_stairs",
            Map.of("facing", "east", "half", "top", "shape", "inner_left", "waterlogged", "true"));

    BlockState state = CellContents.stateOf(content);

    assertTrue(state.is(Blocks.OAK_STAIRS));
    assertEquals(content, CellContents.of(state, new HashMap<>(), CompoundTag::new));
  }

  @Test
  void aBlockWithNoPropertiesIsItsDefaultState() {
    BlockState state = CellContents.stateOf(new Content.Plain("minecraft:stone", Map.of()));

    assertEquals(Blocks.STONE.defaultBlockState(), state);
  }

  @Test
  void aBlockEntityBlockKeepsItsPropertiesAndTheStateIsReadBackWithItsPayload() {
    var content =
        new Content.WithPayload(
            "minecraft:chest",
            Map.of("facing", "south", "type", "left", "waterlogged", "false"),
            "CgAACQAFSXRlbXMAAAAAAAA=");

    BlockState state = CellContents.stateOf(content);

    assertTrue(state.hasBlockEntity());
    var data = new CompoundTag();
    data.put("Items", new net.minecraft.nbt.ListTag());
    assertEquals(content, CellContents.of(state, new HashMap<>(), () -> data));
  }

  @Test
  void aBlockThePropertyOrTheValueTheGameLacksIsABrokenInvariantThatNamesNoCell() {
    var ghost = new Content.Plain("example:ghost", Map.of());
    var wrongProperty = new Content.Plain("minecraft:stone", Map.of("facing", "north"));
    var wrongValue = new Content.Plain("minecraft:oak_stairs", Map.of("half", "middle"));

    for (Content content : new Content[] {ghost, wrongProperty, wrongValue}) {
      var thrown = assertThrows(IllegalStateException.class, () -> CellContents.stateOf(content));
      assertFalse(thrown.getMessage().contains("ghost"), thrown.getMessage());
      assertFalse(thrown.getMessage().contains("middle"), thrown.getMessage());
    }
  }
}
