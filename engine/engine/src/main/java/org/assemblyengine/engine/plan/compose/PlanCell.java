package org.assemblyengine.engine.plan.compose;

import java.util.Comparator;
import java.util.Optional;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.world.Coordinates;

/// A cell of a plan's cell files: one the plan writes, one it confirms in place, or one whose
/// contenders conflict.
public sealed interface PlanCell permits WriteCell, ConfirmCell, ConflictCell {
  /// Ascending order of y, then of z, then of x: the order of a cell file and of a snapshot's
  /// cells.
  Comparator<PlanCell> BOTTOM_UP = Comparator.comparing(PlanCell::at, Coordinates.BOTTOM_UP);

  /// The cell.
  Position at();

  /// The element that owns the cell and the role it owns it under, empty for a written cell no
  /// element owns and for a conflict, which has no owner.
  default Optional<Owner> owned() {
    return switch (this) {
      case WriteCell write -> write.owner();
      case ConfirmCell confirm -> Optional.of(confirm.owner());
      case ConflictCell _ -> Optional.empty();
    };
  }

  /// The comparison the primary owner permits for air.
  enum Air {
    /// Only air holds air.
    EXACT,
    /// Running water also holds air.
    RUNNING_WATER
  }

  /// The element that owns a cell and the role it owns it under.
  ///
  /// @param element the element's name
  /// @param role the role
  record Owner(String element, Role role) {
    /// Whether this cell's primary owner admits running water.
    public Air air() {
      return role.runningWater() ? Air.RUNNING_WATER : Air.EXACT;
    }
  }

  /// A role: its name `<last id segment>:<name>`, its spatial class and its flags.
  ///
  /// @param name the role's name
  /// @param spatialClass the spatial class it declares, such as `body`
  /// @param scoped whether it is scoped
  /// @param runningWater whether owned air admits running water
  record Role(String name, String spatialClass, boolean scoped, boolean runningWater) {
    /// A role whose air must stay clear of water.
    public Role(String name, String spatialClass, boolean scoped) {
      this(name, spatialClass, scoped, false);
    }

    /// The kernel's one role, which a `cells` element owns its cells under.
    public static final Role BASE = new Role("core:base", "body", false);
  }
}
