package org.assemblyengine.engine.command;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;

/// What `ae query` prints of a box: the cells of the box, taken y ascending and then z and then x,
/// cut into runs along x, with the contents the runs hold listed in the order of the first run that
/// holds each.
///
/// @param dimension the dimension of the snapshot
/// @param snapshot the content hash of the file the selector named, `sha256:` and 64 digits
/// @param tick the snapshot's tick, a manifest's being the least of its tiles'
/// @param cells the count of cells in the box
/// @param unknown the count of cells the snapshot gives no content
/// @param palette the contents the runs hold, each once
/// @param runs the runs, in order
public record Queried(
    String dimension,
    String snapshot,
    long tick,
    long cells,
    long unknown,
    List<Content> palette,
    List<Run> runs) {
  /// Copies the lists.
  public Queried {
    palette = List.copyOf(palette);
    runs = List.copyOf(runs);
  }

  /// What a cell holds: a block, its properties by name, and the block entity's data as the
  /// snapshot stores it, in base64, when the block has one.
  ///
  /// @param block the block's resource location
  /// @param properties the value of each property
  /// @param payload the block entity's data, or none
  public record Content(String block, Map<String, String> properties, Optional<String> payload) {
    /// Copies the properties.
    public Content {
      properties = Map.copyOf(properties);
    }
  }

  /// Cells of one row, `y` and `z`, from `fromX` to `toX`, that are all unknown or all hold the
  /// same content.
  ///
  /// @param content the index of the content in the palette, or none for unknown cells
  /// @param fromX the x of the first cell
  /// @param toX the x of the last cell
  /// @param y the y of the row
  /// @param z the z of the row
  public record Run(OptionalInt content, int fromX, int toX, int y, int z) {}
}
