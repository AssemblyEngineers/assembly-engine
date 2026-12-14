package org.assemblyengine.sync.mod.v1_20_1;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeSet;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.SupportType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Property;
import org.assemblyengine.sync.protocol.Registry;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/// Pins the sturdy trait to the game itself, not to the code that reads it: the faces of every
/// state of every block are asked of the game's `isFaceSturdy` in this test, and the rules of the
/// trait must give each state exactly those, name exactly the properties that change them, and come
/// in the order the protocol gives.
class SturdyTraitTest {
  private static final List<Registry.Direction> ALL = List.of(Registry.Direction.values());
  private static Registry dump;

  @BeforeAll
  static void bootstrapTheGame() {
    GameBootstrap.run();
    dump = BlockDump.of("1.20.1", Map.of("minecraft", "1.20.1"), TestBiomes.lookup());
  }

  @Test
  void stoneAndGlassHaveSixSturdyFacesWhateverTheirState() {
    // Neither has a property, so each has one rule that names none.
    var every = new Registry.FaceRule(ALL, Map.of());

    assertEquals(List.of(every), sturdy("minecraft:stone"));
    assertEquals(List.of(every), sturdy("minecraft:glass"));
  }

  @Test
  void aSlabIsSturdyOnlyOnTheSideItFills() {
    // The game declares type as top, bottom, double. Waterlogged changes no face, so the rules
    // name the type alone.
    assertEquals(
        List.of(
            new Registry.FaceRule(List.of(Registry.Direction.UP), Map.of("type", "top")),
            new Registry.FaceRule(List.of(Registry.Direction.DOWN), Map.of("type", "bottom")),
            new Registry.FaceRule(ALL, Map.of("type", "double"))),
        sturdy("minecraft:oak_slab"));
  }

  @Test
  void aFenceAndAirHaveNoSturdyFace() {
    assertEquals(List.of(), sturdy("minecraft:oak_fence"));
    assertEquals(List.of(), sturdy("minecraft:air"));
  }

  @Test
  void aStairIsSturdyOnItsBackAndOnItsBottomOrTopFace() {
    Registry.Traits stairs = dump.blocks().get("minecraft:oak_stairs").traits();

    // A straight stair facing north rises toward the north, so its bottom half fills its down and
    // north faces, and its top half its up and north faces.
    assertEquals(
        List.of(Registry.Direction.DOWN, Registry.Direction.NORTH),
        stairs.sturdyFacesOf(
            Map.of(
                "facing", "north", "half", "bottom", "shape", "straight", "waterlogged", "false")));
    assertEquals(
        List.of(Registry.Direction.UP, Registry.Direction.NORTH),
        stairs.sturdyFacesOf(
            Map.of("facing", "north", "half", "top", "shape", "straight", "waterlogged", "false")));
  }

  @Test
  void theRulesGiveEveryStateOfEveryBlockTheFacesTheGameReportsSturdy() {
    int withFaces = 0;
    for (Block block : BuiltInRegistries.BLOCK) {
      Registry.Traits traits =
          dump.blocks().get(BuiltInRegistries.BLOCK.getKey(block).toString()).traits();
      for (BlockState state : block.getStateDefinition().getPossibleStates()) {
        var properties = new LinkedHashMap<String, String>();
        for (Property<?> property : state.getProperties()) {
          properties.put(property.getName(), CellContents.valueName(state, property));
        }
        List<Registry.Direction> faces = theGamesFaces(state);
        assertEquals(faces, traits.sturdyFacesOf(properties), state.toString());
        withFaces += faces.isEmpty() ? 0 : 1;
      }
    }

    assertTrue(withFaces > 0, "the game has a state with a sturdy face");
  }

  @Test
  void theRulesNameExactlyThePropertiesThatChangeAStatesFaces() {
    for (Block block : BuiltInRegistries.BLOCK) {
      var changing = new TreeSet<String>();
      for (BlockState state : block.getStateDefinition().getPossibleStates()) {
        for (Property<?> property : block.getStateDefinition().getProperties()) {
          if (!theGamesFaces(state).equals(theGamesFaces(state.cycle(property)))) {
            changing.add(property.getName());
          }
        }
      }
      var named = new TreeSet<String>();
      List<Registry.FaceRule> rules =
          dump.blocks().get(BuiltInRegistries.BLOCK.getKey(block).toString()).traits().sturdy();
      if (!rules.isEmpty()) {
        named.addAll(rules.get(0).when().keySet());
      }

      assertEquals(changing, named, BuiltInRegistries.BLOCK.getKey(block).toString());
    }
  }

  @Test
  void aStateHasNoRuleExactlyWhenItHasNoSturdyFace() {
    for (Block block : BuiltInRegistries.BLOCK) {
      for (BlockState state : block.getStateDefinition().getPossibleStates()) {
        Optional<List<Registry.Direction>> faces = SturdyTrait.sturdyOf(state);

        assertEquals(theGamesFaces(state).isEmpty(), faces.isEmpty(), state.toString());
      }
    }
  }

  /// The faces the game reports sturdy for a state, asked here as the test's own question.
  private static List<Registry.Direction> theGamesFaces(BlockState state) {
    var faces = new ArrayList<Registry.Direction>();
    for (Direction direction :
        List.of(
            Direction.DOWN,
            Direction.UP,
            Direction.NORTH,
            Direction.SOUTH,
            Direction.WEST,
            Direction.EAST)) {
      if (state.isFaceSturdy(
          EmptyBlockGetter.INSTANCE, BlockPos.ZERO, direction, SupportType.FULL)) {
        faces.add(Registry.Direction.valueOf(direction.name()));
      }
    }
    return faces;
  }

  private static List<Registry.FaceRule> sturdy(String block) {
    return dump.blocks().get(block).traits().sturdy();
  }
}
