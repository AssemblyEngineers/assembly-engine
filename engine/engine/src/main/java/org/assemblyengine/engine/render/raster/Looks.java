package org.assemblyengine.engine.render.raster;

import java.util.function.Function;
import org.assemblyengine.sync.protocol.Content;

/// How a scene draws a cell with content, given the biomes that decide its colors. A cell of a
/// block that takes no color from its biome is drawn the same in every biome, so the scene asks for
/// the biomes only of the cells that need them.
public interface Looks {
  /// Which biomes decide how a cell is drawn.
  enum Need {
    /// None: the cell is drawn the same wherever it is.
    NONE,
    /// The biome of the cell.
    OWN,
    /// The biome of the cell and of the cell below it, for the upper half of a tall plant.
    OWN_AND_BELOW
  }

  /// Which biomes decide how a cell with this content is drawn.
  Need need(Content content);

  /// How a cell with this content is drawn.
  ///
  /// @param biomes the biomes of the cell, read as far as [#need] says they matter
  Drawing of(Content content, CellBiomes biomes);

  /// Drawings that depend on the content alone, whatever the biome.
  static Looks plain(Function<Content, Drawing> drawingOf) {
    return new Looks() {
      @Override
      public Need need(Content content) {
        return Need.NONE;
      }

      @Override
      public Drawing of(Content content, CellBiomes biomes) {
        return drawingOf.apply(content);
      }
    };
  }
}
