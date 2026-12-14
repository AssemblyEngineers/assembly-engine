package org.assemblyengine.authoring.api;

import java.util.List;
import java.util.Objects;
import org.assemblyengine.extension.api.Name;

/// Something a user drags: one point, or several known by their index from 0, such as the waypoints
/// of a path. A handle declares no range; a session gives each point's range with its state.
///
/// @param name the handle's name, unique within its tool
/// @param axes the axes the handle moves along, held in the order `X`, `Y`, `Z`
/// @param snap the step it moves by, in thousandths of a block, at least 1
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
