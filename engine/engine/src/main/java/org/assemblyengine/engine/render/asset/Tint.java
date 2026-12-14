package org.assemblyengine.engine.render.asset;

/// The colors a cell's biome gives the faces of its block: the grass, the foliage and the water
/// color as `0xRRGGBB`, and -1 for a color the block does not use, so that two cells of one block
/// in biomes with other colors for other blocks share a drawing. A color is never negative, so -1
/// stands for none and water of color 0 is black.
///
/// @param grass the grass color, or -1
/// @param foliage the foliage color, or -1
/// @param water the water color, or -1
record Tint(int grass, int foliage, int water) {
  /// The block uses no color of its biome.
  static final Tint NONE = new Tint(-1, -1, -1);

  /// The colors of the plains biome, which a cell has when its biome or the colormap is unknown.
  static final Tint PLAINS = new Tint(0x91BD59, 0x77AB2F, 0x3F76E4);

  /// The tint of a block of one group, with the color of that group and none of the others.
  static Tint of(BlockColors.Group group, int color) {
    return switch (group) {
      case GRASS -> new Tint(color, -1, -1);
      case FOLIAGE -> new Tint(-1, color, -1);
      case WATER -> new Tint(-1, -1, color);
    };
  }

  /// The color this tint holds for a group.
  int color(BlockColors.Group group) {
    return switch (group) {
      case GRASS -> grass;
      case FOLIAGE -> foliage;
      case WATER -> water;
    };
  }
}
