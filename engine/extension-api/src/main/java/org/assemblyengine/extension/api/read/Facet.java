package org.assemblyengine.extension.api.read;

import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;

/// The cells another element sets under one of its roles, each with its composed content, as a
/// facet read gives them. A component reads it by position, since the classes it may name give it
/// no way to walk a collection.
public interface Facet {
  /// Whether the facet holds the cell.
  ///
  /// @param at the cell
  /// @return whether the element sets it under the role
  /// @throws NullPointerException when the position is null
  boolean sets(Position at);

  /// The composed content of a cell of the facet.
  ///
  /// @param at the cell
  /// @return its block and the properties the composed content gives it
  /// @throws NullPointerException when the position is null
  /// @throws IllegalArgumentException when the facet does not hold the cell
  BlockState content(Position at);

  /// Whether the facet holds no cell.
  ///
  /// @return whether it is empty
  boolean isEmpty();

  /// The smallest box that holds every cell of the facet.
  ///
  /// @return the box
  /// @throws IllegalStateException when the facet is empty
  Box bounds();
}
