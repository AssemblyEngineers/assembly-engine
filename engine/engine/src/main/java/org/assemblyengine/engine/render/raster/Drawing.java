package org.assemblyengine.engine.render.raster;

import java.util.List;

/// What a scene cell with content is drawn as: rectangles inside the cell, each lit as the side it
/// looks toward, unless its element has `shade` off, and showing a texture. A fallback is the six
/// faces of a unit cube in the color `FF00FF`. The rasterizer draws any list of rectangles, so a
/// cell drawn from an asset archive's models is the same type as a fallback, with other rectangles
/// and textures.
///
/// @param quads the rectangles of the cell, in the order the game draws them (cull group, then
///   model, then element), which decides a tie between two at one distance: the last wins
/// @param fallback whether the cell is drawn as a fallback, which the entry of `renders.json`
///   counts
public record Drawing(List<Quad> quads, boolean fallback) {
  /// Copies the rectangles.
  public Drawing {
    quads = List.copyOf(quads);
  }

  /// A function of a point, `x * px + y * py + z * pz + constant`, which is how a rectangle turns a
  /// point on its plane into a position on itself without allocating.
  ///
  /// @param x the weight of the point's x
  /// @param y the weight of its y
  /// @param z the weight of its z
  /// @param constant what is added
  public record Affine(double x, double y, double z, double constant) {
    /// The value of the function at a point.
    double at(double px, double py, double pz) {
      return x * px + y * py + z * pz + constant;
    }

    /// This function with every weight and the constant multiplied by a factor.
    public Affine times(double factor) {
      return new Affine(x * factor, y * factor, z * factor, constant * factor);
    }

    /// This function with an addend added to its constant.
    public Affine plus(double addend) {
      return new Affine(x, y, z, constant + addend);
    }
  }

  /// One rectangle of a cell, in the cell's own coordinates, where the cell is the unit cube from
  /// the origin. A ray meets it only from the side it looks toward, and only inside the cell.
  ///
  /// @param side the side of the world the rectangle looks most nearly toward, which sets its light
  /// @param shade whether that side's light falls on it; one of an element with `shade` off shows
  ///   its texture's colors as they are
  /// @param normal the unit direction it looks toward
  /// @param offset the dot product of the normal with any point of the rectangle's plane
  /// @param across a point's position along the rectangle's top edge, from 0 to 1 inside it
  /// @param down a point's position along its left edge, from 0 to 1 inside it
  /// @param u a point's position along the texture's width, as a fraction
  /// @param v a point's position along the texture's height, as a fraction
  /// @param texture the texture the rectangle shows
  public record Quad(
      Face side,
      boolean shade,
      Pose.Vec normal,
      double offset,
      Affine across,
      Affine down,
      Affine u,
      Affine v,
      Texture texture) {}
}
