package org.assemblyengine.engine.editor;

import java.util.List;
import java.util.Optional;

/// What painting the grids of a kit's text gives: the edits of that text, or why there are none.
public sealed interface KitPaint {
  /// One section to paint.
  ///
  /// @param name the section's name
  /// @param cells the whole grid, the rows from the top down and each from left to right
  record Section(String name, List<List<Cell>> cells) {
    /// Copies the rows.
    public Section {
      cells = cells.stream().map(List::copyOf).toList();
    }
  }

  /// One cell of a grid, with its role or brace, or nothing when it is empty.
  record Cell(Optional<String> paint) {}

  /// The new text of one half-open range of the given text, in code points.
  record Edit(int start, int end, String newText) {}

  /// The edits that paint the text, in ascending order, none overlapping another. There are none
  /// when every grid is as it was.
  record Edited(List<Edit> edits) implements KitPaint {
    /// Copies the edits.
    public Edited {
      edits = List.copyOf(edits);
    }
  }

  /// The text has a finding, so it is no kit to paint.
  record UnreadableKit() implements KitPaint {}

  /// The kit has no section of a requested name.
  record UnknownSection(String section) implements KitPaint {}

  /// A requested grid has another width or height than its section.
  record InvalidGrid(String section) implements KitPaint {}

  /// A cell names neither a role nor a brace of the kit.
  record UnknownPaint(String section, String paint) implements KitPaint {}

  /// A paint needs a letter and the legend has them all.
  record NoLetterLeft(String paint) implements KitPaint {}
}
