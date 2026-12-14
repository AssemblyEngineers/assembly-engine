package org.assemblyengine.extension.api.space;

import java.util.List;
import java.util.Objects;
import java.util.function.Predicate;
import org.assemblyengine.extension.api.space.lines.Band;
import org.assemblyengine.extension.api.space.lines.CurvedLine;
import org.assemblyengine.extension.api.space.lines.SegmentedLine;

/// A path of corners, each rounded by an arc of its radius, and the cells it lays at an offset from
/// it. The kernel lays every sweep with [#cells(long)], and an extension that draws a line of its
/// own beside a sweep calls the same method, so the two agree cell for cell.
///
/// A path is laid one of two ways. A walked path lies in the plane of one y and is walked one face
/// at a time along its line, so each of its cells shares a face with the next, on a diagonal too;
/// each corner with a leg on both sides is rounded by an arc tangent to both legs, which for a
/// radius of 0 is a sharp corner. A segmented path has cells of straight segments from one corner
/// to the next, which on a diagonal touch only by an edge, and has no arcs.
///
/// @param corners the corners, at least two
/// @param radii the radius in cells of the arc that rounds each corner, 0 for a sharp corner and
///   for each terminal
/// @param laying how the path is laid
public record Path(List<Position> corners, List<Long> radii, Laying laying) {
  /// How a path's cells are laid.
  public enum Laying {
    /// Walked one face at a time along the line, so each cell shares a face with the next.
    WALKED,
    /// Laid by straight segments from one corner to the next, with no arcs.
    SEGMENTED
  }

  /// One cell of a path and the side it faces, the way the path runs there.
  ///
  /// @param at the cell
  /// @param facing `NORTH`, `EAST`, `SOUTH` or `WEST`
  public record Cell(Position at, Side facing) {
    /// Checks the position and the side.
    ///
    /// @throws NullPointerException when either is null
    public Cell {
      Objects.requireNonNull(at, "a cell needs a position");
      Objects.requireNonNull(facing, "a cell needs a side");
    }
  }

  /// One cell of a band and the offset it has there.
  ///
  /// @param at the cell
  /// @param across the offset of the line the cell is on, or of the hole it fills
  public record BandCell(Position at, long across) {
    /// Checks the position.
    ///
    /// @throws NullPointerException when the position is null
    public BandCell {
      Objects.requireNonNull(at, "a band cell needs a position");
    }
  }

  /// A path laid walked when a radius is above 0 and segmented otherwise, so a path whose radii are
  /// all 0 keeps the cells of its segments.
  ///
  /// @param corners the corners, at least two
  /// @param radii the radius in cells of the arc that rounds each corner
  /// @throws NullPointerException when a list, or something in one, is null
  /// @throws IllegalArgumentException when the corners and radii are refused as by the canonical
  ///   constructor
  public Path(List<Position> corners, List<Long> radii) {
    this(corners, radii, layingOf(radii));
  }

  /// Copies the lists and checks them.
  ///
  /// @throws NullPointerException when a list, or something in one, or the laying is null
  /// @throws IllegalArgumentException when there are fewer than two corners, the radii and the
  ///   corners differ in size, a radius is below 0, the first or the last radius is not 0, the path
  ///   is segmented with a radius above 0, or it is walked and cannot be laid
  public Path {
    corners = List.copyOf(Objects.requireNonNull(corners, "a path needs corners"));
    radii = List.copyOf(Objects.requireNonNull(radii, "a path needs radii"));
    Objects.requireNonNull(laying, "a path needs a laying");

    if (corners.size() < 2) {
      throw new IllegalArgumentException("a path needs two corners, not " + corners.size());
    }

    if (radii.size() != corners.size()) {
      throw new IllegalArgumentException(
          "a path needs a radius for each of its "
              + corners.size()
              + " corners, not "
              + radii.size());
    }

    if (radii.stream().anyMatch(radius -> radius < 0)) {
      throw new IllegalArgumentException("a radius is not below 0");
    }

    if (radii.getFirst() != 0 || radii.getLast() != 0) {
      throw new IllegalArgumentException("the first and the last radius are 0");
    }

    if (laying == Laying.SEGMENTED && curved(radii)) {
      throw new IllegalArgumentException("a segmented path has no arcs, so no radius above 0");
    }

    if (laying == Laying.WALKED && !CurvedLine.fits(corners, radii)) {
      throw new IllegalArgumentException("the walked path cannot be laid");
    }
  }

  /// Lays the cells of the path as seen by a line `across` cells to its right.
  ///
  /// A segmented path gives, for each segment in order and each of its cells, the cell moved
  /// `across` toward the segment's right, facing the way the segment faces, leaving out a cell at
  /// the place of the cell before it. A walked path gives the cells of its line, each sharing a
  /// face with the next, worked out in fixed point. The cells of a walked path are walked when the
  /// list is first read. The line is also walked once here, holding few cells, and refused as soon
  /// as one of its folds passes its bound, so a path that cannot be laid is refused whatever its
  /// length.
  ///
  /// @param across how many cells to the right of the path, negative for the left
  /// @return the cells in the order of the path, unmodifiable
  /// @throws IllegalArgumentException when the path is walked and unfit at this offset, or when a
  ///   cell does not fit a `long` or the cells do not fit a list
  public List<Cell> cells(long across) {
    if (laying == Laying.WALKED) {
      return CurvedLine.cells(corners, radii, across);
    }

    return SegmentedLine.cells(corners, across);
  }

  /// Lays the cells between two offsets: the cells of [#cells(long)] at every whole offset from
  /// `from` to `to`, and the holes those lines leave, so that a caller laying cells side by side
  /// misses none on a turn.
  ///
  /// The holes are found in plan, whatever the y of the cells. A column is a cell's x and z, and a
  /// line column one that holds a cell of a line. The reach is the greater of 1 and half the number
  /// of lines rounded down. A column that is not a line column is a hole when no walk of face steps
  /// through such columns leads from it to one farther than the reach from every line column, along
  /// x and along z alike, so a narrow pocket the lines close in is filled and a wide one is not.
  ///
  /// A cell on a line has the offset of least size among the lines it is on, the negative of two of
  /// one size. The holes take their offsets in rounds: in each, every hole without one that shares
  /// a face with a line column or a hole that took one in an earlier round takes the first of their
  /// offsets, by least size, then the negative one, then the lowest y, and its y with it. The cells
  /// depend on the path and the offsets alone.
  ///
  /// The lines are read whole, and no grid of the box they lie in is made: what is held besides the
  /// cells given is the columns a walk visits, each within the reach of a line column or next to
  /// one.
  ///
  /// @param from the lowest offset, at or below `to`
  /// @param to the highest offset
  /// @return each cell of the band once, in ascending order of y, then z, then x, unmodifiable
  /// @throws IllegalArgumentException when `from` is above `to`, either lies farther than 33554432
  ///   from 0, or [#cells(long)] refuses an offset from `from` to `to`, before any line is laid
  public List<BandCell> band(long from, long to) {
    return Band.cells(this, from, to);
  }

  /// Whether the path can be laid at an offset, which is whether [#cells(long)] and [#visit(long,
  /// Predicate)] accept it. A segmented path can be laid at any offset that its cells fit a `long`
  /// at.
  ///
  /// @param across how many cells to the right of the path, negative for the left
  /// @return whether the cells at this offset are defined
  public boolean fitsAt(long across) {
    return laying == Laying.SEGMENTED || CurvedLine.fitsAt(corners, radii, across);
  }

  /// Gives each cell of [#cells(long)] to a visitor, in order, until it answers `false`. A caller
  /// that wants to stop at the first cell it cannot use, on a path as long as the world, visits the
  /// cells instead of listing them: a walked path's cells are handed on once no fold of its line
  /// can undo them, and what is held back for a fold is bounded by the rule for each walk of the
  /// line, not by the length of the path.
  ///
  /// @param across how many cells to the right of the path, negative for the left
  /// @param visitor takes a cell and answers whether to go on
  /// @return whether every cell was visited
  /// @throws IllegalArgumentException when the path is walked and unfit at this offset, which for a
  ///   fold too deep is found where the line reaches it, after the cells before it were visited
  ///   (ask [#fitsAt(long)] first), or when a cell does not fit a `long` or the cells do not fit a
  ///   list
  public boolean visit(long across, Predicate<Cell> visitor) {
    Objects.requireNonNull(visitor, "a visit needs a visitor");
    if (laying == Laying.WALKED) {
      return CurvedLine.visit(corners, radii, across, visitor);
    }

    return cells(across).stream().allMatch(visitor);
  }

  /// Whether some radius is above 0.
  private static boolean curved(List<Long> radii) {
    return radii.stream().anyMatch(radius -> radius > 0);
  }

  /// The laying of a path made without one: walked when a radius is above 0.
  private static Laying layingOf(List<Long> radii) {
    return curved(Objects.requireNonNull(radii, "a path needs radii"))
        ? Laying.WALKED
        : Laying.SEGMENTED;
  }
}
