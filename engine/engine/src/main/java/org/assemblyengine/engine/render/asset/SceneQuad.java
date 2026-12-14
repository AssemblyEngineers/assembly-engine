package org.assemblyengine.engine.render.asset;

import java.util.Optional;
import org.assemblyengine.engine.render.raster.Face;

/// One quad of a cell's scene drawing: one face of one element, as four vertices with texture
/// coordinates in whole numbers, relative to the cell's corner. It is a class and not a record so
/// that its numbers stay an `int` array that no one can change.
public final class SceneQuad {
  /// The count of numbers of a quad: for each of its four vertices `x`, `y`, `z`, `u` and `v`.
  public static final int NUMBERS = 20;

  private final Look look;
  private final int[] numbers;
  private final Source source;

  /// How a quad looks: its texture, its tint and whether its side's light shades it.
  ///
  /// @param texture the texture as `ns:path`, or none for a quad of one flat color
  /// @param tint the color multiplied into the texture as `0xRRGGBB`, -1 for none, or the flat
  ///   color of a quad with no texture
  /// @param shade whether the light of the side the quad looks toward falls on it
  /// @param opaque whether the quad hides what it covers
  record Look(Optional<String> texture, int tint, boolean shade, boolean opaque) {}

  /// Where a quad comes from in its drawing: its face's `cullface` and its element.
  ///
  /// @param cull the side the face's `cullface` names once the variant turns it, or none
  /// @param element the place of its element among the elements of the drawing, in the order of the
  ///   selected models and then of the elements of each
  /// @param cubeLike whether that element spans the cell
  record Source(Optional<Face> cull, int element, boolean cubeLike) {}

  /// A quad with the twenty numbers given, which are copied.
  SceneQuad(Look look, int[] numbers, Source source) {
    this.look = look;
    this.numbers = numbers.clone();
    this.source = source;
  }

  /// The texture as `ns:path`, or none for a quad of one flat color.
  public Optional<String> texture() {
    return look.texture();
  }

  /// The tint as `65536 * red + 256 * green + blue`, -1 for none, or the flat color of a quad with
  /// no texture.
  public int tint() {
    return look.tint();
  }

  /// Whether the light of the side the quad looks toward falls on it.
  public boolean shade() {
    return look.shade();
  }

  /// The side a neighbor hides the quad against, after the variant's turn, or none.
  public Optional<Face> cull() {
    return source.cull();
  }

  /// One of the twenty numbers: for vertex `k`, `5 * k` to `5 * k + 2` are its `x`, `y` and `z` in
  /// sixty-fourths of a block from the cell's corner, and `5 * k + 3` and `5 * k + 4` its `u` and
  /// `v` in sixty-fourths of a model unit.
  public int number(int index) {
    return numbers[index];
  }

  /// Whether the quad hides what it covers.
  boolean opaque() {
    return look.opaque();
  }

  /// Where the quad comes from in its drawing.
  Source source() {
    return source;
  }
}
