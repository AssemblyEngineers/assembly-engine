package org.assemblyengine.engine.render.asset;

import java.util.Set;
import org.assemblyengine.sync.protocol.Content;

/// The liquid a cell holds, which a scene tile draws as quads of its own beside the cell's block.
/// The game fills a cell with water for these blocks without giving them a `waterlogged` property,
/// and for any other block when that property is `true`; it fills a cell with lava only for lava.
public enum Liquid {
  /// The cell holds no liquid.
  NONE,
  /// The cell holds water.
  WATER,
  /// The cell holds lava.
  LAVA;

  private static final int MOST_LEVEL = 15;
  private static final String LAVA_BLOCK = "minecraft:lava";
  private static final Set<String> ALWAYS_WATER =
      Set.of(
          "minecraft:water",
          "minecraft:bubble_column",
          "minecraft:kelp",
          "minecraft:kelp_plant",
          "minecraft:seagrass",
          "minecraft:tall_seagrass");
  // The blocks whose own drawing is nothing, since the liquid is all they show.
  private static final Set<String> BLOCKS_OF_NOTHING =
      Set.of("minecraft:water", LAVA_BLOCK, "minecraft:bubble_column");

  /// The liquid a content holds.
  public static Liquid of(Content content) {
    String block = content.block();
    if (block.equals(LAVA_BLOCK)) {
      return LAVA;
    }

    boolean waterlogged = "true".equals(content.properties().get("waterlogged"));
    return ALWAYS_WATER.contains(block) || waterlogged ? WATER : NONE;
  }

  /// Whether a block is only the liquid it holds, so that the block itself has no quads.
  static boolean isOnlyLiquid(Content content) {
    return BLOCKS_OF_NOTHING.contains(content.block());
  }

  /// The level a content holds its liquid at, from 0 to 15: the `level` of a water or lava block
  /// when it is a whole number in that range written in digits with no leading zero, and 0 for
  /// every other cell.
  public static int levelOf(Content content) {
    String block = content.block();
    if (!block.equals("minecraft:water") && !block.equals(LAVA_BLOCK)) {
      return 0;
    }

    String level = content.properties().get("level");
    for (int candidate = 0; candidate <= MOST_LEVEL; candidate++) {
      if (Integer.toString(candidate).equals(level)) {
        return candidate;
      }
    }
    return 0;
  }
}
