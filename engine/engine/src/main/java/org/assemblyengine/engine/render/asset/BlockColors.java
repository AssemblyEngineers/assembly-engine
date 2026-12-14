package org.assemblyengine.engine.render.asset;

import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import org.assemblyengine.sync.protocol.Content;

/// The color the game multiplies into the texture of a face whose `tintindex` is not -1, by the
/// block of the cell's content, as the game 1.20.1's `BlockColors.createDefault` gives it. The
/// grass, foliage and water colors are those of the cell's biome ([Tint]), and the plains biome's
/// where the cell has none. A block the table does not name, a mod block among them, has none, and
/// neither has a face whose `tintindex` is -1. Every other `tintindex`, a negative one among them,
/// selects the color.
final class BlockColors {
  private static final int NO_TINT = -1;
  private static final String PINK_PETALS = "minecraft:pink_petals";
  private static final String REDSTONE_WIRE = "minecraft:redstone_wire";
  private static final int MOST_POWER = 15;
  private static final int MOST_AGE = 7;
  // `RedStoneWireBlock.getColorForPower`, by power from 0.
  private static final int[] POWER = {
    0x4C0000, 0x700000, 0x7A0000, 0x840000, 0x8E0000, 0x990000, 0xA30000, 0xAD0000,
    0xB70000, 0xC10000, 0xCC0000, 0xD60000, 0xE00000, 0xEA0600, 0xF41B00, 0xFF3200
  };
  // The blocks that take the color of their biome, by group.
  private static final Map<String, Group> BIOME =
      Map.ofEntries(
          Map.entry("minecraft:grass_block", Group.GRASS),
          Map.entry("minecraft:grass", Group.GRASS),
          Map.entry("minecraft:fern", Group.GRASS),
          Map.entry("minecraft:tall_grass", Group.GRASS),
          Map.entry("minecraft:large_fern", Group.GRASS),
          Map.entry("minecraft:potted_fern", Group.GRASS),
          Map.entry("minecraft:sugar_cane", Group.GRASS),
          Map.entry(PINK_PETALS, Group.GRASS),
          Map.entry("minecraft:oak_leaves", Group.FOLIAGE),
          Map.entry("minecraft:jungle_leaves", Group.FOLIAGE),
          Map.entry("minecraft:acacia_leaves", Group.FOLIAGE),
          Map.entry("minecraft:dark_oak_leaves", Group.FOLIAGE),
          Map.entry("minecraft:mangrove_leaves", Group.FOLIAGE),
          Map.entry("minecraft:vine", Group.FOLIAGE),
          Map.entry("minecraft:water", Group.WATER),
          Map.entry("minecraft:bubble_column", Group.WATER),
          Map.entry("minecraft:water_cauldron", Group.WATER));
  private static final Map<String, Integer> FIXED =
      Map.ofEntries(
          Map.entry("minecraft:spruce_leaves", 0x619961),
          Map.entry("minecraft:birch_leaves", 0x80A755),
          Map.entry("minecraft:attached_melon_stem", 0xE0C71C),
          Map.entry("minecraft:attached_pumpkin_stem", 0xE0C71C),
          Map.entry("minecraft:lily_pad", 0x208030));

  /// The color a block takes from its cell's biome.
  enum Group {
    GRASS,
    FOLIAGE,
    WATER
  }

  private BlockColors() {}

  /// The group of the biome color a block takes, or none for a block that takes no such color.
  static Optional<Group> group(Content content) {
    return Optional.ofNullable(BIOME.get(content.block()));
  }

  /// Whether the cell is the upper half of a tall grass or a large fern, which the game colors by
  /// the cell below.
  static boolean upperHalf(Content content) {
    String block = content.block();
    return (block.equals("minecraft:tall_grass") || block.equals("minecraft:large_fern"))
        && "upper".equals(content.properties().get("half"));
  }

  /// The block color of a face of a cell with this content in the plains biome.
  static OptionalInt of(Content content, int tintindex) {
    return of(content, tintindex, Tint.PLAINS);
  }

  /// The block color of a face of a cell with this content, as `0xRRGGBB`, when it has one, the
  /// colors of its biome being the tint's.
  static OptionalInt of(Content content, int tintindex, Tint tint) {
    if (tintindex == NO_TINT) {
      return OptionalInt.empty();
    }
    String block = content.block();
    Group group = BIOME.get(block);
    if (group != null) {
      // The first `tintindex` of `pink_petals` is the flower's own color, which is none.
      return block.equals(PINK_PETALS) && tintindex == 0
          ? OptionalInt.empty()
          : OptionalInt.of(tint.color(group));
    }

    return switch (block) {
      case REDSTONE_WIRE -> {
        OptionalInt power = level(content, "power", MOST_POWER);
        if (power.isEmpty()) {
          yield OptionalInt.empty();
        }

        yield OptionalInt.of(POWER[power.getAsInt()]);
      }
      case "minecraft:melon_stem", "minecraft:pumpkin_stem" -> {
        // `StemBlock`'s color: red 32 times the age, green 255 less 8 times it, blue 4 times it.
        OptionalInt age = level(content, "age", MOST_AGE);
        if (age.isEmpty()) {
          yield OptionalInt.empty();
        }

        int value = age.getAsInt();
        yield OptionalInt.of((value * 32) << 16 | (255 - value * 8) << 8 | value * 4);
      }
      default -> {
        Integer fixed = FIXED.get(block);
        yield fixed == null ? OptionalInt.empty() : OptionalInt.of(fixed);
      }
    };
  }

  /// The value of a property that is one of `0` to `most` as the game writes them, so `07` is not
  /// 7.
  private static OptionalInt level(Content content, String property, int most) {
    String value = content.properties().get(property);

    for (int level = 0; level <= most; level++) {
      if (Integer.toString(level).equals(value)) {
        return OptionalInt.of(level);
      }
    }
    return OptionalInt.empty();
  }
}
