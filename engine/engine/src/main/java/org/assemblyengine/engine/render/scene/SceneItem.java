package org.assemblyengine.engine.render.scene;

import org.assemblyengine.engine.render.raster.CellBiomes;
import org.assemblyengine.sync.protocol.Content;

/// What a layer of a scene holds at a cell: a content drawn from the asset archive, or a flat cube
/// of one color that marks a design cell with no content to draw, and the mark its quads carry.
public sealed interface SceneItem permits SceneItem.Block, SceneItem.Flat {
  /// The number every quad of the cell carries, which says why the cell is in the layer.
  int mark();

  /// A cell drawn from its content, as a render draws it.
  ///
  /// @param content the block state, whose payload is not read
  /// @param mark the mark of the cell's quads
  /// @param biomes the biomes that color its grass, foliage and water, none for a cell of a block
  ///   that takes no color from its biome, or for a cell of the design layer
  record Block(Content content, int mark, CellBiomes biomes) implements SceneItem {
    /// A cell of no biome, which is drawn in the plains.
    public Block(Content content, int mark) {
      this(content, mark, CellBiomes.NONE);
    }
  }

  /// A cell drawn as a cube of one color that hides nothing.
  ///
  /// @param tint the color as `0xRRGGBB`
  /// @param mark the mark of the cell's quads
  record Flat(int tint, int mark) implements SceneItem {}
}
