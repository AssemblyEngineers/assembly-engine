package org.assemblyengine.authoring.api;

import java.util.Objects;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.space.Box;

/// One present box declared as a peer area of another element in the solver's scope.
///
/// @param element the name of the element that holds the box
/// @param kind the kind whose declaration marks the box as a peer area
/// @param member the top-level box member or the records member that contains it
/// @param box the full declared box, in absolute cell coordinates
public record ElementArea(Name element, Name kind, Name member, Box box) {
  /// Creates a peer area from its declaring element and box.
  ///
  /// @throws NullPointerException when a component is null
  public ElementArea {
    Objects.requireNonNull(element, "element");
    Objects.requireNonNull(kind, "kind");
    Objects.requireNonNull(member, "member");
    Objects.requireNonNull(box, "box");
  }
}
