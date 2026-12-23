package org.assemblyengine.sync.mod.v1_20_1;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.LevelAccessor;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CrossCollisionBlock;
import net.minecraft.world.level.block.FenceBlock;
import net.minecraft.world.level.block.IronBarsBlock;
import net.minecraft.world.level.block.WallBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BooleanProperty;
import net.minecraft.world.level.block.state.properties.EnumProperty;
import net.minecraft.world.level.block.state.properties.WallSide;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/// Holds the table of `engine/conformance/fixtures/neighbor-states/wall-posts` to the game: the
/// sides and the post that a wall's own update gives it under each fence, pane and bars. The engine
/// holds its plans to the same table.
class WallPostConformanceTest {
  private static final Path TABLE =
      Path.of("..", "conformance", "fixtures", "neighbor-states", "wall-posts", "table.txt");

  @BeforeAll
  static void bootstrapTheGame() {
    SharedConstants.tryDetectVersion();
    Bootstrap.bootStrap();
  }

  @Test
  void everyFenceAndPaneGivesTheWallUnderItTheSidesAndPostOfTheTable() throws IOException {
    List<String> lines = Files.readAllLines(TABLE, StandardCharsets.UTF_8);
    List<String> header = List.of(lines.get(0).split(" ", -1));
    List<Block> caps =
        BuiltInRegistries.BLOCK.stream()
            .filter(block -> block instanceof FenceBlock || block instanceof IronBarsBlock)
            .toList();

    assertEquals(17, lines.size(), "a row for each set of connected sides");
    assertEquals(17, header.size(), "a column for each set of arms");
    assertTrue(
        caps.containsAll(
            List.of(
                Blocks.OAK_FENCE, Blocks.NETHER_BRICK_FENCE, Blocks.GLASS_PANE, Blocks.IRON_BARS)),
        "the game's fences and panes");

    for (String line : lines.subList(1, lines.size())) {
      List<String> row = List.of(line.split(" ", -1));
      assertEquals(header.size(), row.size(), line);

      for (int column = 1; column < header.size(); column++) {
        for (Block cap : caps) {
          assertGameSettles(cap, row.get(0), header.get(column), row.get(column));
        }
      }
    }
  }

  // The four letters of a set of sides are north, south, west and east, in that order.
  private static void assertGameSettles(Block cap, String connects, String arms, String post) {
    BlockState wall =
        Blocks.COBBLESTONE_WALL
            .defaultBlockState()
            .setValue(WallBlock.NORTH_WALL, connected(connects.charAt(0)))
            .setValue(WallBlock.SOUTH_WALL, connected(connects.charAt(1)))
            .setValue(WallBlock.WEST_WALL, connected(connects.charAt(2)))
            .setValue(WallBlock.EAST_WALL, connected(connects.charAt(3)));
    BlockState above =
        arm(
            arm(
                arm(
                    arm(cap.defaultBlockState(), CrossCollisionBlock.NORTH, arms.charAt(0)),
                    CrossCollisionBlock.SOUTH,
                    arms.charAt(1)),
                CrossCollisionBlock.WEST,
                arms.charAt(2)),
            CrossCollisionBlock.EAST,
            arms.charAt(3));
    BlockPos at = new BlockPos(0, 64, 0);

    BlockState settled = wall.updateShape(Direction.UP, above, unreadLevel(), at, at.above());

    String where = cap + " over " + connects + " with arms " + arms;
    assertSide(settled, WallBlock.NORTH_WALL, connects.charAt(0), arms.charAt(0), where);
    assertSide(settled, WallBlock.SOUTH_WALL, connects.charAt(1), arms.charAt(1), where);
    assertSide(settled, WallBlock.WEST_WALL, connects.charAt(2), arms.charAt(2), where);
    assertSide(settled, WallBlock.EAST_WALL, connects.charAt(3), arms.charAt(3), where);
    assertEquals(post.equals("R"), settled.getValue(WallBlock.UP), where + ", the post");
  }

  private static WallSide connected(char side) {
    return side == '-' ? WallSide.NONE : WallSide.LOW;
  }

  private static BlockState arm(BlockState state, BooleanProperty side, char arm) {
    return state.setValue(side, arm != '-');
  }

  private static void assertSide(
      BlockState wall, EnumProperty<WallSide> side, char connects, char arm, String where) {
    WallSide expected = connects == '-' ? WallSide.NONE : arm == '-' ? WallSide.LOW : WallSide.TALL;
    assertEquals(expected, wall.getValue(side), where + ", the " + side.getName());
  }

  // A wall that is not waterlogged settles under a block without reading the level, so every call
  // on this one is a mistake of the test.
  private static LevelAccessor unreadLevel() {
    return (LevelAccessor)
        Proxy.newProxyInstance(
            LevelAccessor.class.getClassLoader(),
            new Class<?>[] {LevelAccessor.class},
            (proxy, method, arguments) -> {
              throw new UnsupportedOperationException(method.getName());
            });
  }
}
