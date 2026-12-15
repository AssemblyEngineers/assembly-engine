package org.assemblyengine.authoring.api;

import java.util.List;
import java.util.Objects;
import org.assemblyengine.extension.api.Name;

/// A drag control whose points are identified by zero-based indexes, such as waypoints on a path.
/// The session supplies its current points and their optional bounds in each [State].
///
/// @param name the handle's name, unique within its tool
/// @param axes the axes the handle moves along, held in the order `X`, `Y`, `Z`
/// @param snap the snap increment in thousandths of a block, at least 1. The engine rounds movable
///   coordinates to the nearest multiple, with ties toward positive infinity.
public record Handle(Name name, List<Axis> axes, long snap) {
  /// Checks the parts and holds the axes in their order.
  ///
  /// @throws NullPointerException when the name or the list of axes is null, or an axis is null
  /// @throws IllegalArgumentException when there is no axis or one twice, or `snap` is below 1
  public Handle {
    Objects.requireNonNull(name, "a handle needs a name");
    List<Axis> given = List.copyOf(Objects.requireNonNull(axes, "a handle needs its axes"));
    if (given.isEmpty()) {
      throw new IllegalArgumentException("the handle " + name.text() + " needs at least one axis");
    }
    Checks.distinct(given, axis -> axis, "the handle " + name.text() + " names the axis ");
    if (snap < 1) {
      throw new IllegalArgumentException(
          "the handle " + name.text() + " snaps by " + snap + ", below 1");
    }
    axes = given.stream().sorted().toList();
  }
}
