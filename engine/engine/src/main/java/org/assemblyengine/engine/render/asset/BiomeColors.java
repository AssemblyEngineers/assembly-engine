package org.assemblyengine.engine.render.asset;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.render.raster.CellBiomes;
import org.assemblyengine.engine.render.raster.Looks;
import org.assemblyengine.sync.protocol.Content;
import org.jspecify.annotations.Nullable;

/// The grass, foliage and water colors of the biomes of a registry dump, with the archive's
/// colormaps: what the contract of biome colors makes of a cell's biome. Everything is whole
/// numbers. A cell with no biome, a biome the dump does not list, a dump without biomes and a
/// colormap the archive lacks all give the plains colors, so an instance with no entries colors
/// every cell as the plains do.
public final class BiomeColors {
  // The entries of the colormaps in the archive, at the game's paths.
  private static final String GRASS_MAP = "assets/minecraft/textures/colormap/grass.png";
  private static final String FOLIAGE_MAP = "assets/minecraft/textures/colormap/foliage.png";
  private static final int MAP_SIZE = TexturePng.COLORMAP_SIZE;
  private static final int RGB = 0xFFFFFF;
  private static final int LOW_BITS = 0xFEFEFE;
  private static final int DARK_GREEN = 0x28340A;
  // The grass the swamp modifier gives where the game's noise is at least -0.1, the more common.
  private static final int SWAMP_GRASS = 0x6A7039;
  private static final String DARK_FOREST = "dark_forest";
  private static final String SWAMP = "swamp";
  // The colors of a colormap that the archive lacks.
  private static final int[] ABSENT = new int[0];

  /// What a registry dump says of one biome.
  ///
  /// @param x the column of the colormaps at which the game reads the biome's colors
  /// @param y the row of the colormaps at which the game reads them
  /// @param water the water color as `0xRRGGBB`
  /// @param modifier the name of the biome's grass color modifier
  /// @param grass the biome's own grass color, when it sets one
  /// @param foliage the biome's own foliage color, when it sets one
  public record Entry(
      int x, int y, int water, String modifier, OptionalInt grass, OptionalInt foliage) {}

  private final Map<String, Entry> entries;
  // The colors of a colormap row by row, or no colors when the archive has none that counts.
  private final int[] grassMap;
  private final int[] foliageMap;
  // The tint of each group in each biome already worked out; only read by key.
  private final Map<Key, Tint> tints = new LinkedHashMap<>();

  /// What a tint depends on: the group of the block and the biome that decides its color.
  private record Key(BlockColors.Group group, Optional<String> biome) {}

  private BiomeColors(Map<String, Entry> entries, int[] grass, int[] foliage) {
    this.entries = entries;
    this.grassMap = grass;
    this.foliageMap = foliage;
  }

  /// Every cell in the plains biome.
  public static BiomeColors plains() {
    return new BiomeColors(Map.of(), ABSENT, ABSENT);
  }

  /// The colors of the entries of a dump over the colormaps of an archive.
  ///
  /// @param entries the biomes of the dump by biome id, empty for a dump without biomes
  /// @param archive the entries of the asset archive by name
  public static BiomeColors of(Map<String, Entry> entries, Map<String, byte[]> archive) {
    if (entries.isEmpty()) {
      return plains();
    }

    return new BiomeColors(
        Collections.unmodifiableMap(new LinkedHashMap<>(entries)),
        colormap(archive.get(GRASS_MAP)),
        colormap(archive.get(FOLIAGE_MAP)));
  }

  /// The biomes of a registry dump, from the `biomes` member of its value. A dump without the
  /// member, or an entry that is not made of the members the schema gives, has no such entry.
  public static Map<String, Entry> entriesOf(JsonValue registry) {
    var entries = new LinkedHashMap<String, Entry>();
    if (!(registry instanceof JsonObject root)
        || !(root.members().get("biomes") instanceof JsonObject biomes)) {
      return entries;
    }

    for (Map.Entry<String, JsonValue> biome : biomes.members().entrySet()) {
      entry(biome.getValue()).ifPresent(found -> entries.put(biome.getKey(), found));
    }
    return entries;
  }

  /// The entry a value holds, or none when it lacks a member or holds a position off the colormaps.
  private static Optional<Entry> entry(JsonValue value) {
    if (!(value instanceof JsonObject object)
        || !(object.members().get("colormap") instanceof JsonObject colormap)
        || !(colormap.members().get("x") instanceof JsonInteger(long x))
        || !(colormap.members().get("y") instanceof JsonInteger(long y))
        || !(object.members().get("water_color") instanceof JsonInteger(long water))
        || !(object.members().get("grass_modifier") instanceof JsonString(String modifier))
        || x < 0
        || x >= MAP_SIZE
        || y < 0
        || y >= MAP_SIZE) {
      return Optional.empty();
    }

    return Optional.of(
        new Entry(
            (int) x,
            (int) y,
            (int) water,
            modifier,
            color(object.members().get("grass_color")),
            color(object.members().get("foliage_color"))));
  }

  private static OptionalInt color(@Nullable JsonValue value) {
    return value instanceof JsonInteger(long color)
        ? OptionalInt.of((int) color)
        : OptionalInt.empty();
  }

  /// The colors of a colormap entry, or none when the archive has no such entry or it is not a PNG
  /// this reads of exactly 256 by 256 pixels.
  private static int[] colormap(byte @Nullable [] file) {
    return file == null ? ABSENT : TexturePng.colormap(file).orElse(ABSENT);
  }

  /// Whether a cell with this content is drawn in colors that depend on its biome, and on which
  /// biomes. A dump with no entries colors every cell as the plains, so no cell's biome matters.
  public Looks.Need need(Content content) {
    if (entries.isEmpty() || BlockColors.group(content).isEmpty()) {
      return Looks.Need.NONE;
    }

    return BlockColors.upperHalf(content) ? Looks.Need.OWN_AND_BELOW : Looks.Need.OWN;
  }

  /// Whether the dump lists any biome, so that a cell's biome can change a color.
  boolean hasBiomes() {
    return !entries.isEmpty();
  }

  /// The water color of a cell, whatever its block: its own biome's, or the plains water.
  int waterColor(CellBiomes cell) {
    return color(BlockColors.Group.WATER, cell.own().orElse(null));
  }

  /// The colors a cell with this content takes from its biome, and none of the groups its block
  /// does not use. The upper half of a tall grass or a large fern takes the grass color of the cell
  /// below.
  ///
  /// @param cell the biomes of the cell; the cell below it is read only for an upper half
  Tint tint(Content content, CellBiomes cell) {
    Optional<BlockColors.Group> group = BlockColors.group(content);
    if (group.isEmpty()) {
      return Tint.NONE;
    }

    Optional<String> decisive = BlockColors.upperHalf(content) ? cell.below() : cell.own();
    var key = new Key(group.get(), decisive);
    return tints.computeIfAbsent(
        key, _ -> Tint.of(group.get(), color(group.get(), decisive.orElse(null))));
  }

  /// The color of a group in a biome, which is the plains color without an entry.
  private int color(BlockColors.Group group, @Nullable String biome) {
    Entry entry = biome == null ? null : entries.get(biome);
    if (entry == null) {
      return Tint.PLAINS.color(group);
    }

    return switch (group) {
      case GRASS -> grass(entry);
      case FOLIAGE -> foliage(entry);
      case WATER -> entry.water() & RGB;
    };
  }

  /// The grass color of an entry: the plains grass when the grass colormap is absent, and else its
  /// own grass color or the colormap's pixel, with the entry's modifier applied.
  private int grass(Entry entry) {
    if (grassMap.length == 0) {
      return Tint.PLAINS.grass();
    }

    int base =
        entry.grass().isPresent()
            ? entry.grass().getAsInt()
            : grassMap[entry.y() * MAP_SIZE + entry.x()];
    return switch (entry.modifier()) {
      case DARK_FOREST -> ((base & LOW_BITS) + DARK_GREEN) >> 1;
      case SWAMP -> SWAMP_GRASS;
      default -> base;
    };
  }

  /// The foliage color of an entry: the plains foliage when the foliage colormap is absent, and
  /// else its own foliage color or the colormap's pixel.
  private int foliage(Entry entry) {
    if (foliageMap.length == 0) {
      return Tint.PLAINS.foliage();
    }

    return entry.foliage().isPresent()
        ? entry.foliage().getAsInt()
        : foliageMap[entry.y() * MAP_SIZE + entry.x()];
  }
}
