package org.assemblyengine.engine.render.scene;

import java.util.List;
import org.assemblyengine.engine.render.asset.SceneQuad;

/// The quads of one scene tile, or why the tile cannot be built.
public sealed interface TileQuads permits TileQuads.Built, TileQuads.Refused {
  /// Why a tile cannot be built.
  enum Refusal {
    /// A cell the tile reads is drawn from models with a number out of the range a tile holds.
    MODEL_NUMBER,
    /// The tile would hold more quads than [SceneTiles#MOST_QUADS].
    TOO_MANY_QUADS
  }

  /// A tile refused for one reason, a number out of range when both hold.
  ///
  /// @param refusal the reason
  record Refused(Refusal refusal) implements TileQuads {}

  /// The quads of a tile in ascending y, then z, then x of their cell, and the quads of one cell in
  /// the order the game draws them, each held in the arrays of the tile file: quad `i` has its
  /// mark, shade, texture index, tint and translucency at `i`, and its twenty numbers from `20 *
  /// i`. A class and not a record, so the arrays stay its own.
  final class Built implements TileQuads {
    private final List<String> textures;
    private final int[] marks;
    private final int[] shades;
    private final int[] textureIndexes;
    private final int[] tints;
    private final int[] translucents;
    private final int[] vertices;

    /// A tile of these textures and the quads in the arrays given, which are kept and not copied,
    /// since only the builder makes one.
    ///
    /// @param marks the mark of each quad
    /// @param shades 1 for a quad its side's light shades, 0 for one it does not
    /// @param textureIndexes the index of each quad's texture in `textures`, or -1
    /// @param tints the tint of each quad
    /// @param translucents 1 for a quad of water, which a client draws blended, 0 for any other
    /// @param vertices twenty numbers for each quad
    Built(
        List<String> textures,
        int[] marks,
        int[] shades,
        int[] textureIndexes,
        int[] tints,
        int[] translucents,
        int[] vertices) {
      this.textures = List.copyOf(textures);
      this.marks = marks;
      this.shades = shades;
      this.textureIndexes = textureIndexes;
      this.tints = tints;
      this.translucents = translucents;
      this.vertices = vertices;
    }

    /// The texture of each quad that has one, as `ns:path`, each once and in ascending code point
    /// order.
    public List<String> textures() {
      return textures;
    }

    /// The count of quads.
    public int count() {
      return marks.length;
    }

    /// The mark of a quad.
    public int mark(int quad) {
      return marks[quad];
    }

    /// 1 when the light of the side a quad looks toward shades it, and 0 when it does not.
    public int shade(int quad) {
      return shades[quad];
    }

    /// The index of a quad's texture in [#textures], or -1 for a quad of one flat color.
    public int texture(int quad) {
      return textureIndexes[quad];
    }

    /// The tint of a quad, or its flat color when it has no texture.
    public int tint(int quad) {
      return tints[quad];
    }

    /// 1 when a client draws the quad blended with what lies behind it, which a quad of water is,
    /// and 0 for every other quad.
    public int translucent(int quad) {
      return translucents[quad];
    }

    /// One of the twenty numbers of a quad: for vertex `k`, `5 * k` to `5 * k + 2` are its `x`, `y`
    /// and `z` in sixty-fourths of a block, and `5 * k + 3` and `5 * k + 4` its `u` and `v` in
    /// sixty-fourths of a model unit.
    public int vertex(int quad, int number) {
      return vertices[quad * SceneQuad.NUMBERS + number];
    }
  }
}
