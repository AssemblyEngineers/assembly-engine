package org.assemblyengine.engine.plan.compose;

import java.util.List;
import org.assemblyengine.extension.api.space.Position;

/// A cell whose contenders conflict: the plan writes nothing there and names them.
///
/// @param at the cell
/// @param elements the names of the cell's contenders, two or more, in strictly ascending code
///   point order
public record ConflictCell(Position at, List<String> elements) implements PlanCell {
  /// Copies the names.
  public ConflictCell {
    elements = List.copyOf(elements);
  }
}
