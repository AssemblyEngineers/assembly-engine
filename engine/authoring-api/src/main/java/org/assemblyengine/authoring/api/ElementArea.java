package org.assemblyengine.authoring.api;

import java.util.Objects;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.space.Box;

/// One present box declared as a peer area of another element in the solver's scope.
///
/// @param member the top-level box member or the records member that contains it
public record ElementArea(Name element, Name kind, Name member, Box box) {
  /// Refuses absent identifiers or geometry.
  public ElementArea {
    Objects.requireNonNull(element, "element");
    Objects.requireNonNull(kind, "kind");
    Objects.requireNonNull(member, "member");
    Objects.requireNonNull(box, "box");
  }
}
