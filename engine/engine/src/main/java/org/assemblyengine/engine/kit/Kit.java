package org.assemblyengine.engine.kit;

import java.util.List;
import java.util.Optional;
import org.assemblyengine.extension.api.Rational;
import org.assemblyengine.extension.api.space.BlockState;

/// A kit with no finding. Every list is in the order of the file.
///
/// @param name the name of the `kit` entry
/// @param roles the kit's names for blocks, which the engine gives no meaning
/// @param legend the letters that rows are drawn with
/// @param braces the blocks a sloped line takes, one set for each brace
/// @param sections the cross-sections of a path
/// @param parts the small stamps
/// @param surfaces partial heights in the order written
public record Kit(
    String name,
    List<Role> roles,
    List<Letter> legend,
    List<Brace> braces,
    List<Section> sections,
    List<Part> parts,
    List<Surface> surfaces) {
  /// A version 1 kit.
  public Kit(
      String name,
      List<Role> roles,
      List<Letter> legend,
      List<Brace> braces,
      List<Section> sections,
      List<Part> parts) {
    this(name, roles, legend, braces, sections, parts, List.of());
  }

  /// The format version is fixed by the presence of partial heights.
  public int version() {
    return surfaces.isEmpty() ? 1 : 2;
  }

  /// Copies the lists.
  public Kit {
    roles = List.copyOf(roles);
    legend = List.copyOf(legend);
    braces = List.copyOf(braces);
    sections = List.copyOf(sections);
    parts = List.copyOf(parts);
    surfaces = List.copyOf(surfaces);
  }

  /// The partial heights written for one role.
  public record Surface(String name, List<Variant> variants) {
    /// Keeps the order written.
    public Surface {
      variants = List.copyOf(variants);
    }
  }

  /// A partial block as written and its declared height.
  public record Variant(BlockState block, Rational height) {}

  /// A name for a block.
  public record Role(String name, BlockState block) {}

  /// A letter of the legend and the role or brace it paints.
  public record Letter(String letter, String paint) {}

  /// The block a sloped line takes for each slope band.
  public record Brace(
      String name, BlockState flat, BlockState gentle, BlockState diagonal, BlockState steep) {}

  /// A cross-section of a path, as it is seen looking along the path.
  ///
  /// @param name the section's name
  /// @param bay how many blocks a preview repeats the section over
  /// @param column the column of the cell on the path, from 0 at the left
  /// @param row the row of the cell on the path, from 0 at the top
  /// @param cells the rows from the top down, each from left to right, every row as long as the
  ///   first
  public record Section(String name, long bay, long column, long row, List<List<Square>> cells) {
    /// Copies the rows.
    public Section {
      cells = cells.stream().map(List::copyOf).toList();
    }

    /// How many cells a row has.
    public int width() {
      return cells.getFirst().size();
    }

    /// How many rows the section has.
    public int height() {
      return cells.size();
    }
  }

  /// One cell of a section's grid: the role or brace that paints it, or nothing where the file has
  /// a dot.
  public record Square(Optional<String> paint) {}

  /// A small stamp.
  ///
  /// @param name the part's name
  /// @param cells the blocks the stamp sets
  /// @param fallback the part to use where this one does not fit, which the file writes as `else`
  public record Part(String name, List<Cell> cells, Optional<String> fallback) {
    /// Copies the cells.
    public Part {
      cells = List.copyOf(cells);
    }
  }

  /// One cell of a part, placed from the placing point on a path that runs east.
  public record Cell(long forward, long up, long right, String role) {}
}
