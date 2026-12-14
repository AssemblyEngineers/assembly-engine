package org.assemblyengine.sync.mod.v1_20_1;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.TagKey;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.ShulkerBoxBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Property;
import org.assemblyengine.sync.protocol.Registry;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/// Pins the registry dump against the game's own block registry: every block is listed and a
/// property's values come in the order the game declares them. It pins the support and partner
/// traits' rules too: they give each state the support and the partner read from it, which
/// [SupportTraitTest] holds to the game's own `canSurvive` and `updateShape`. [SturdyTraitTest]
/// holds the sturdy trait to the game's `isFaceSturdy`, and the replaceable trait is held to the
/// game's `canBeReplaced` here, and the connection exception trait to the game's
/// `isExceptionForConnection`.
class BlockDumpTest {
  private static Registry dump;

  @BeforeAll
  static void bootstrapTheGame() {
    GameBootstrap.run();
    dump = BlockDump.of("1.20.1", Map.of("minecraft", "1.20.1"), TestBiomes.lookup());
  }

  @Test
  void everyRegisteredBlockIsListed() {
    assertEquals(BuiltInRegistries.BLOCK.keySet().size(), dump.blocks().size());
    assertTrue(dump.blocks().containsKey("minecraft:stone"));
  }

  @Test
  void twoDumpsOfTheSameGameAndModsAreTheSameBytes() {
    // The sturdy faces come from the game's answer for a state in no world, so nothing
    // a first dump leaves behind changes a second.
    assertArrayEquals(
        dump.toBytes(),
        BlockDump.of("1.20.1", Map.of("minecraft", "1.20.1"), TestBiomes.lookup()).toBytes());
  }

  @Test
  void aChestListsItsPropertiesInTheOrderTheGameDeclaresThem() {
    Registry.Family chest = dump.blocks().get("minecraft:chest");

    // The game declares a facing in the order of its Direction enum, down, up, north, south, west
    // and east, so the horizontal ones come as north, south, west, east.
    assertEquals("minecraft", chest.mod());
    assertEquals(
        List.of("north", "south", "west", "east"), chest.states().properties().get("facing"));
    assertEquals(List.of("single", "left", "right"), chest.states().properties().get("type"));
    assertEquals(List.of("true", "false"), chest.states().properties().get("waterlogged"));
    assertEquals(
        Map.of("facing", "north", "type", "single", "waterlogged", "false"),
        chest.states().defaults());
    assertTrue(chest.traits().blockEntity());
  }

  @Test
  void aBlockWithNoPropertiesAndNoBlockEntityHasNeither() {
    Registry.Family air = dump.blocks().get("minecraft:air");

    assertEquals(Map.of(), air.states().properties());
    assertEquals(Map.of(), air.states().defaults());
    assertFalse(air.traits().blockEntity());
  }

  @Test
  void plantsAndFluidsAreReplaceableAndStoneAndEveryKindOfAirAreNot() {
    // The game counts air replaceable, and the trait leaves it out.
    for (String id :
        List.of(
            "minecraft:grass",
            "minecraft:tall_grass",
            "minecraft:vine",
            "minecraft:snow",
            "minecraft:water",
            "minecraft:lava",
            "minecraft:fire",
            "minecraft:soul_fire",
            "minecraft:bubble_column")) {
      assertTrue(dump.blocks().get(id).traits().replaceable(), id);
    }
    for (String id :
        List.of(
            "minecraft:stone",
            "minecraft:sand",
            "minecraft:oak_fence",
            "minecraft:air",
            "minecraft:cave_air",
            "minecraft:void_air")) {
      assertFalse(dump.blocks().get(id).traits().replaceable(), id);
    }
  }

  @Test
  void aBlockIsReplaceableExactlyWhenEveryStateIsAndNoneIsAir() {
    // Asked here of the game's own states rather than of the code that reads them.
    int replaceable = 0;
    for (Block block : BuiltInRegistries.BLOCK) {
      boolean every = true;
      for (BlockState state : block.getStateDefinition().getPossibleStates()) {
        every &= state.canBeReplaced() && !state.isAir();
      }
      String id = BuiltInRegistries.BLOCK.getKey(block).toString();
      assertEquals(every, dump.blocks().get(id).traits().replaceable(), id);
      replaceable += every ? 1 : 0;
    }

    assertTrue(replaceable > 0, "the game has a replaceable block");
  }

  @Test
  void theGameGivesEveryStateOfABlockTheSameAnswerForReplaceable() {
    // The trait is the block's, so a block whose states differ would be left out.
    for (Block block : BuiltInRegistries.BLOCK) {
      boolean first = block.defaultBlockState().canBeReplaced();
      for (BlockState state : block.getStateDefinition().getPossibleStates()) {
        assertEquals(first, state.canBeReplaced(), state.toString());
      }
    }
  }

  @Test
  void leavesTheBarrierAndTheGourdsAreExceptionsForConnectionAndStoneAndFencesAreNot() {
    // The blocks the game excepts from connection though their faces are sturdy.
    for (String id :
        List.of(
            "minecraft:oak_leaves",
            "minecraft:azalea_leaves",
            "minecraft:barrier",
            "minecraft:pumpkin",
            "minecraft:carved_pumpkin",
            "minecraft:jack_o_lantern",
            "minecraft:melon")) {
      assertTrue(dump.blocks().get(id).traits().connectionException(), id);
    }
    for (String id :
        List.of(
            "minecraft:stone",
            "minecraft:glass",
            "minecraft:oak_fence",
            "minecraft:oak_slab",
            "minecraft:cobblestone_wall",
            "minecraft:air",
            "minecraft:oak_log")) {
      assertFalse(dump.blocks().get(id).traits().connectionException(), id);
    }
  }

  @Test
  void aBlockIsAnExceptionForConnectionExactlyWhenTheGameSaysSoOfEveryState() {
    // Asked here of the game's own `Block.isExceptionForConnection` for each state
    // rather than of the code that reads it.
    int exceptions = 0;
    for (Block block : BuiltInRegistries.BLOCK) {
      boolean every = true;
      for (BlockState state : block.getStateDefinition().getPossibleStates()) {
        every &= Block.isExceptionForConnection(state);
      }
      String id = BuiltInRegistries.BLOCK.getKey(block).toString();
      assertEquals(every, dump.blocks().get(id).traits().connectionException(), id);
      exceptions += every ? 1 : 0;
    }

    assertTrue(exceptions > 0, "the game excepts a block from connection");
  }

  @Test
  void theGameGivesEveryStateOfABlockTheSameAnswerForConnectionException() {
    // The trait is the block's, so a block whose states differ would be left out.
    for (Block block : BuiltInRegistries.BLOCK) {
      boolean first = Block.isExceptionForConnection(block.defaultBlockState());
      for (BlockState state : block.getStateDefinition().getPossibleStates()) {
        assertEquals(first, Block.isExceptionForConnection(state), state.toString());
      }
    }
  }

  @Test
  void everyShulkerBoxIsAnExceptionForConnectionOnceTheGameHasBoundItsTags() {
    // The game reads the shulker boxes from a block tag, which a server binds from its
    // data before it answers and `Bootstrap` alone does not. The test binds the tag to the game's
    // shulker box class, as the data does, and puts the registry's tags back as they were, bound
    // or not, so the outcome does not depend on whether another class bound the game's tags first.
    var before = new LinkedHashMap<TagKey<Block>, List<Holder<Block>>>();
    BuiltInRegistries.BLOCK
        .getTags()
        .forEach(tag -> before.put(tag.getFirst(), tag.getSecond().stream().toList()));
    var shulkers = new ArrayList<Holder<Block>>();
    for (Block block : BuiltInRegistries.BLOCK) {
      if (block instanceof ShulkerBoxBlock) {
        shulkers.add(
            BuiltInRegistries.BLOCK.getHolderOrThrow(
                BuiltInRegistries.BLOCK.getResourceKey(block).orElseThrow()));
      }
    }
    var bound = new LinkedHashMap<>(before);
    bound.put(BlockTags.SHULKER_BOXES, shulkers);
    BuiltInRegistries.BLOCK.bindTags(bound);
    try {
      Registry rebound = BlockDump.of("1.20.1", Map.of("minecraft", "1.20.1"), TestBiomes.lookup());

      assertEquals(17, shulkers.size());
      for (Holder<Block> shulker : shulkers) {
        String id = BuiltInRegistries.BLOCK.getKey(shulker.value()).toString();
        assertTrue(rebound.blocks().get(id).traits().connectionException(), id);
      }
      assertFalse(rebound.blocks().get("minecraft:chest").traits().connectionException());
    } finally {
      if (before.isEmpty()) {
        BuiltInRegistries.BLOCK.resetTags();
      } else {
        BuiltInRegistries.BLOCK.bindTags(before);
      }
    }
  }

  @Test
  void aLeverIsHeldByWhatItsFaceAndFacingPointAt() {
    // Powered changes no lever's support, so the rules name face and facing alone, in product
    // order: face first by name, each through its values as the game declares them.
    var floor = Registry.Direction.DOWN;
    assertEquals(
        List.of(
            rule(floor, "face", "floor", "facing", "north"),
            rule(floor, "face", "floor", "facing", "south"),
            rule(floor, "face", "floor", "facing", "west"),
            rule(floor, "face", "floor", "facing", "east"),
            rule(Registry.Direction.SOUTH, "face", "wall", "facing", "north"),
            rule(Registry.Direction.NORTH, "face", "wall", "facing", "south"),
            rule(Registry.Direction.EAST, "face", "wall", "facing", "west"),
            rule(Registry.Direction.WEST, "face", "wall", "facing", "east"),
            rule(Registry.Direction.UP, "face", "ceiling", "facing", "north"),
            rule(Registry.Direction.UP, "face", "ceiling", "facing", "south"),
            rule(Registry.Direction.UP, "face", "ceiling", "facing", "west"),
            rule(Registry.Direction.UP, "face", "ceiling", "facing", "east")),
        support("minecraft:lever"));
  }

  @Test
  void aWallTorchIsHeldByTheWallBehindIt() {
    assertEquals(
        List.of(
            rule(Registry.Direction.SOUTH, "facing", "north"),
            rule(Registry.Direction.NORTH, "facing", "south"),
            rule(Registry.Direction.EAST, "facing", "west"),
            rule(Registry.Direction.WEST, "facing", "east")),
        support("minecraft:wall_torch"));
  }

  @Test
  void aCocoaPodIsHeldByTheLogItFaces() {
    assertEquals(
        List.of(
            rule(Registry.Direction.NORTH, "facing", "north"),
            rule(Registry.Direction.SOUTH, "facing", "south"),
            rule(Registry.Direction.WEST, "facing", "west"),
            rule(Registry.Direction.EAST, "facing", "east")),
        support("minecraft:cocoa"));
  }

  @Test
  void aHangingLanternIsHeldByTheBlockAboveItAndAStandingOneByTheBlockBelow() {
    assertEquals(
        List.of(
            rule(Registry.Direction.UP, "hanging", "true"),
            rule(Registry.Direction.DOWN, "hanging", "false")),
        support("minecraft:lantern"));
  }

  @Test
  void aBellOnTwoWallsIsHeldByTheWallItFaces() {
    Registry.Traits bell = dump.blocks().get("minecraft:bell").traits();

    assertEquals(
        Optional.of(Registry.Direction.EAST),
        bell.supportOf(Map.of("attachment", "double_wall", "facing", "east", "powered", "false")));
    assertEquals(
        Optional.of(Registry.Direction.UP),
        bell.supportOf(Map.of("attachment", "ceiling", "facing", "east", "powered", "false")));
  }

  @Test
  void aTorchIsHeldByTheBlockBelowItWhateverItsState() {
    assertEquals(
        List.of(new Registry.Rule(Registry.Direction.DOWN, Map.of())), support("minecraft:torch"));
  }

  @Test
  void glowLichenOnOneFaceIsHeldByTheBlockOnThatFaceAndOnTwoByNoOneBlock() {
    Registry.Traits lichen = dump.blocks().get("minecraft:glow_lichen").traits();
    var west = new LinkedHashMap<String, String>();
    for (String face : List.of("down", "east", "north", "south", "up")) {
      west.put(face, "false");
    }
    west.put("waterlogged", "true");
    west.put("west", "true");
    var westAndDown = new LinkedHashMap<String, String>(west);
    westAndDown.put("down", "true");

    // Waterlogged changes no support, so the six rules name the six faces alone.
    assertEquals(6, lichen.support().size());
    assertEquals(Optional.of(Registry.Direction.WEST), lichen.supportOf(west));
    assertEquals(Optional.empty(), lichen.supportOf(westAndDown));
  }

  @Test
  void aVineOnlyOnTheBlockAboveHangsFromIt() {
    assertEquals(
        List.of(
            rule(
                Registry.Direction.UP,
                "east",
                "false",
                "north",
                "false",
                "south",
                "false",
                "up",
                "true",
                "west",
                "false")),
        support("minecraft:vine"));
  }

  @Test
  void stoneHasNoSupport() {
    assertEquals(List.of(), support("minecraft:stone"));
    assertEquals(List.of(), partner("minecraft:stone"));
  }

  @Test
  void aDoorsHalvesAreEachOthersPartnersAndOnlyTheLowerHalfHasSupport() {
    // The game declares half as upper, then lower. The lower half stands on the block below it, and
    // the upper half stands only on the lower half, its partner, so it has no support.
    var lower = rule(Registry.Direction.DOWN, "half", "lower");
    assertEquals(
        List.of(
            rule(Registry.Direction.DOWN, "half", "upper"),
            rule(Registry.Direction.UP, "half", "lower")),
        partner("minecraft:oak_door"));
    assertEquals(List.of(lower), support("minecraft:oak_door"));
  }

  @Test
  void aTallPlantsHalvesAreEachOthersPartnersAndOnlyTheLowerHalfHasSupport() {
    var lower = rule(Registry.Direction.DOWN, "half", "lower");
    assertEquals(
        List.of(
            rule(Registry.Direction.DOWN, "half", "upper"),
            rule(Registry.Direction.UP, "half", "lower")),
        partner("minecraft:tall_grass"));
    assertEquals(List.of(lower), support("minecraft:tall_grass"));
  }

  @Test
  void aPitcherCropHasAnUpperHalfAsItsPartnerOnlyOnceItHasGrownOne() {
    Registry.Traits crop = dump.blocks().get("minecraft:pitcher_crop").traits();

    assertEquals(Optional.empty(), crop.partnerOf(Map.of("age", "2", "half", "lower")));
    assertEquals(
        Optional.of(Registry.Direction.DOWN), crop.supportOf(Map.of("age", "2", "half", "lower")));
    assertEquals(
        Optional.of(Registry.Direction.UP), crop.partnerOf(Map.of("age", "3", "half", "lower")));
    // The lower half stands on the block below it whether or not it has grown an upper half, so
    // the support rules name `half` alone.
    assertEquals(
        Optional.of(Registry.Direction.DOWN), crop.supportOf(Map.of("age", "3", "half", "lower")));
    assertEquals(
        Optional.of(Registry.Direction.DOWN), crop.partnerOf(Map.of("age", "0", "half", "upper")));
    assertEquals(Optional.empty(), crop.supportOf(Map.of("age", "0", "half", "upper")));
    assertEquals(
        List.of(rule(Registry.Direction.DOWN, "half", "lower")), support("minecraft:pitcher_crop"));
  }

  @Test
  void theRulesGiveEveryStateOfEveryBlockTheSupportAndPartnerReadFromIt() {
    for (Block block : BuiltInRegistries.BLOCK) {
      Registry.Traits traits =
          dump.blocks().get(BuiltInRegistries.BLOCK.getKey(block).toString()).traits();
      for (BlockState state : block.getStateDefinition().getPossibleStates()) {
        var properties = new LinkedHashMap<String, String>();
        for (Property<?> property : state.getProperties()) {
          properties.put(property.getName(), CellContents.valueName(state, property));
        }
        assertEquals(SupportTrait.supportOf(state), traits.supportOf(properties), state.toString());
        assertEquals(SupportTrait.partnerOf(state), traits.partnerOf(properties), state.toString());
      }
    }
  }

  private static List<Registry.Rule> support(String block) {
    return dump.blocks().get(block).traits().support();
  }

  private static List<Registry.Rule> partner(String block) {
    return dump.blocks().get(block).traits().partner();
  }

  private static Registry.Rule rule(Registry.Direction direction, String... when) {
    var values = new LinkedHashMap<String, String>();
    for (int i = 0; i < when.length; i += 2) {
      values.put(when[i], when[i + 1]);
    }
    return new Registry.Rule(direction, values);
  }
}
