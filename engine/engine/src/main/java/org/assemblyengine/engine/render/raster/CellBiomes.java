package org.assemblyengine.engine.render.raster;

import java.util.Optional;

/// The biomes that decide how a cell is drawn: its own, which colors its grass, foliage and water,
/// and that of the cell below it, which colors the upper half of a tall plant. A cell with no known
/// biome, or whose block no biome colors, has none.
///
/// @param own the biome of the cell, or none
/// @param below the biome of the cell below it, or none
public record CellBiomes(Optional<String> own, Optional<String> below) {
  /// No biome at all, which draws a cell in the plains.
  public static final CellBiomes NONE = new CellBiomes(Optional.empty(), Optional.empty());
}
