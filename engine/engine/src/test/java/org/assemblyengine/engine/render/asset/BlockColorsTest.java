package org.assemblyengine.engine.render.asset;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.OptionalInt;
import org.assemblyengine.sync.protocol.Content;
import org.junit.jupiter.api.Test;

/// Pins the table of block colors against the game 1.20.1's `BlockColors.createDefault` in the
/// plains biome.
class BlockColorsTest {
  private static OptionalInt color(String block, int tintindex, String... properties) {
    var map = new LinkedHashMap<String, String>();
    for (int i = 0; i < properties.length; i += 2) {
      map.put(properties[i], properties[i + 1]);
    }

    return BlockColors.of(new Content.Plain(block, map), tintindex);
  }

  @Test
  void eachBlockOfTheTableTakesItsColorAtAnyTintindexButMinusOne() {
    var colors = new LinkedHashMap<String, Integer>();
    for (String grass :
        List.of(
            "grass_block",
            "grass",
            "fern",
            "tall_grass",
            "large_fern",
            "potted_fern",
            "sugar_cane")) {
      colors.put(grass, 0x91BD59);
    }

    for (String foliage :
        List.of("oak_leaves", "jungle_leaves", "acacia_leaves", "dark_oak_leaves", "vine")) {
      colors.put(foliage, 0x77AB2F);
    }

    colors.put("mangrove_leaves", 0x77AB2F);
    colors.put("spruce_leaves", 0x619961);
    colors.put("birch_leaves", 0x80A755);

    colors.put("water", 0x3F76E4);
    colors.put("bubble_column", 0x3F76E4);
    colors.put("water_cauldron", 0x3F76E4);

    colors.put("attached_melon_stem", 0xE0C71C);
    colors.put("attached_pumpkin_stem", 0xE0C71C);
    colors.put("lily_pad", 0x208030);

    for (var entry : colors.entrySet()) {
      for (int tintindex : new int[] {0, 1, 7, Integer.MAX_VALUE, -2}) {
        assertEquals(
            OptionalInt.of(entry.getValue()),
            color("minecraft:" + entry.getKey(), tintindex),
            entry.getKey() + " " + tintindex);
      }

      assertEquals(OptionalInt.empty(), color("minecraft:" + entry.getKey(), -1), entry.getKey());
    }
  }

  @Test
  void pinkPetalsTakeTheGrassColorOnlyAtATintindexOtherThanZero() {
    assertEquals(OptionalInt.empty(), color("minecraft:pink_petals", 0));
    assertEquals(OptionalInt.of(0x91BD59), color("minecraft:pink_petals", 1));
    assertEquals(OptionalInt.of(0x91BD59), color("minecraft:pink_petals", 2));
    assertEquals(OptionalInt.empty(), color("minecraft:pink_petals", -1));
  }

  @Test
  void redstoneWireTakesTheColorOfItsPower() {
    int[] colors = {
      0x4C0000, 0x700000, 0x7A0000, 0x840000, 0x8E0000, 0x990000, 0xA30000, 0xAD0000,
      0xB70000, 0xC10000, 0xCC0000, 0xD60000, 0xE00000, 0xEA0600, 0xF41B00, 0xFF3200
    };

    for (int power = 0; power < colors.length; power++) {
      assertEquals(
          OptionalInt.of(colors[power]),
          color("minecraft:redstone_wire", 0, "power", Integer.toString(power)),
          "power " + power);
    }
  }

  @Test
  void aStemTakesTheColorOfItsAge() {
    var colors =
        Map.of(
            0, 0x00FF00,
            3, 0x60E70C,
            7, 0xE0C71C);

    for (var entry : colors.entrySet()) {
      String age = Integer.toString(entry.getKey());

      assertEquals(
          OptionalInt.of(entry.getValue()), color("minecraft:pumpkin_stem", 0, "age", age), age);
      assertEquals(
          OptionalInt.of(entry.getValue()), color("minecraft:melon_stem", 0, "age", age), age);
    }
  }

  @Test
  void aPowerOrAgeTheGameDoesNotWriteGivesNoColor() {
    for (String power : List.of("16", "07", "015", "fifteen")) {
      assertEquals(OptionalInt.empty(), color("minecraft:redstone_wire", 0, "power", power), power);
    }

    assertEquals(OptionalInt.empty(), color("minecraft:redstone_wire", 0));

    for (String age : List.of("8", "03")) {
      assertEquals(OptionalInt.empty(), color("minecraft:pumpkin_stem", 0, "age", age), age);
    }

    assertEquals(OptionalInt.empty(), color("minecraft:melon_stem", 0));
  }

  @Test
  void aBlockTheTableDoesNotNameHasNoColor() {
    for (String block :
        List.of(
            "minecraft:dirt", "minecraft:stone", "mymod:grass_block", "minecraft:grass_blocks")) {
      assertEquals(OptionalInt.empty(), color(block, 0), block);
    }
  }
}
