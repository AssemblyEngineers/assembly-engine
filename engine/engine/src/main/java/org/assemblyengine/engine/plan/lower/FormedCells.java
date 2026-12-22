package org.assemblyengine.engine.plan.lower;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import org.assemblyengine.engine.space.Boxes;
import org.assemblyengine.extension.api.lowering.Anchor;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Path;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.world.physics.GroundScan;

/// The cells the forms of one element set as its lowerer returned them: before the parts under a
/// role the element's `owns` block does not list are dropped, before the site's bounds clip them,
/// and counting a cell the element loses to another element. A `Mark`, a `Feature`, a `Terminal`, a
/// `Span` and a `Carrier` set none.
///
/// It answers for one cell at a time instead of listing the cells, since a form may reach far
/// outside the bounds, where a lowering visits no cell.
final class FormedCells {
  /// The known membership of a cell before ownership drops any parts.
  enum Membership {
    UNSET,
    INDETERMINATE,
    SET
  }

  private final List<Form> forms;
  private final Map<Anchor, Position> anchors;
  private final FormContext context;

  /// The cells of the forms.
  ///
  /// @param anchors the position of each anchor of the forms, which all resolved
  FormedCells(List<Form> forms, Map<Anchor, Position> anchors, FormContext context) {
    this.forms = forms;
    this.anchors = anchors;
    this.context = context;
  }

  /// A known contribution settles membership even when another guard cannot read the cell.
  Membership membership(Position cell) {
    boolean indeterminate = false;
    for (Form form : forms) {
      Membership membership = formed(form, cell);
      if (membership == Membership.SET) {
        return Membership.SET;
      }
      indeterminate |= membership == Membership.INDETERMINATE;
    }
    return indeterminate ? Membership.INDETERMINATE : Membership.UNSET;
  }

  /// Whether the forms set a cell of the box, asked cell by cell up to the first one they set.
  boolean holds(Box box) {
    // Each loop ends at its last value itself, which can be the greatest a `long` holds.
    for (long y = box.min().y(); ; y++) {
      for (long z = box.min().z(); ; z++) {
        for (long x = box.min().x(); ; x++) {
          if (membership(new Position(x, y, z)) == Membership.SET) {
            return true;
          }
          if (x == box.max().x()) {
            break;
          }
        }
        if (z == box.max().z()) {
          break;
        }
      }
      if (y == box.max().y()) {
        return false;
      }
    }
  }

  /// A guard cannot tell whether it fills an uncaptured cell or one in a refused box.
  private Membership guarded(Form.GuardedSolid solid, Position cell) {
    if (!in(solid.box(), cell)) {
      return Membership.UNSET;
    }
    if (!Boxes.contains(context.bounds(), solid.box())) {
      return Membership.INDETERMINATE;
    }

    Optional<String> block = context.stored(cell);
    if (block.isEmpty()) {
      return Membership.INDETERMINATE;
    }
    return solid.over().contains(block.orElseThrow()) ? Membership.SET : Membership.UNSET;
  }

  /// The pre-drop cell membership of one form.
  private Membership formed(Form form, Position cell) {
    return switch (form) {
      case Form.GuardedSolid solid -> guarded(solid, cell);
      case Form.Solid solid -> in(solid.box(), cell) ? Membership.SET : Membership.UNSET;
      case Form.Clear clear -> in(clear.box(), cell) ? Membership.SET : Membership.UNSET;
      case Form.Cells cells -> cells.parts().containsKey(cell) ? Membership.SET : Membership.UNSET;
      case Form.Stamp stamp -> stamped(stamp, cell) ? Membership.SET : Membership.UNSET;
      case Form.Sweep sweep -> swept(sweep, cell) ? Membership.SET : Membership.UNSET;
      case Form.Columns columns ->
          filled(columns, cell, context.bounds(), context::stored)
              ? Membership.SET
              : Membership.UNSET;
      case Form.Removal removal ->
          in(removal.box(), cell) && cleared(removal, cell) ? Membership.SET : Membership.UNSET;
      case Form.Mark _, Form.Feature _, Form.Terminal _, Form.Span _, Form.Carrier _ ->
          Membership.UNSET;
    };
  }

  private static boolean in(Box box, Position cell) {
    return Boxes.contains(box, new Box(cell, cell));
  }

  /// Whether a part of the stamp lands on the cell, turned and moved from the stamp's origin.
  private boolean stamped(Form.Stamp stamp, Position cell) {
    Position origin = anchors.get(stamp.origin());
    if (origin == null) {
      return false;
    }

    return stamp.parts().keySet().stream()
        .anyMatch(offset ->
            CellGeometry.stamped(origin, offset, stamp.turns()).filter(cell::equals).isPresent());
  }

  /// Whether a section of the sweep's profile or of its keys, laid along its path, one of its
  /// braces or a hole its sections fill reaches the cell. A sweep refused for a section past a
  /// band's bound reaches none.
  private boolean swept(Form.Sweep sweep, Position cell) {
    List<Position> path = sweep.path().stream().map(anchors::get).toList();
    if (path.contains(null)) {
      return false;
    }

    if (VaryingSweep.varies(sweep)) {
      return VaryingSweep.lay(sweep, path) instanceof VaryingSweep.Laying.Laid laid
          && laid.sweep().reaches(cell);
    }

    if (sweep.profile().stream().anyMatch(section -> HoleFill.past(section.across()))) {
      return false;
    }

    if (sweep.laying() == Path.Laying.WALKED) {
      return reaches(sweep, path, cell);
    }

    return CellGeometry.laidAt(path, sweep.profile(), cell)
        || HoleFill.fills(new Path(path, sweep.radii(), sweep.laying()), sweep.profile(), cell);
  }

  /// Whether a profile laid along a walked path, or a hole it fills, reaches the cell, wherever the
  /// bounds are, and no cell when the path cannot be laid. The line is walked for the cell and
  /// never held, since a path can be far longer than the site.
  private boolean reaches(Form.Sweep sweep, List<Position> path, Position cell) {
    var geometry = new CurvedGeometry(context.bounds());
    return geometry.lay(path, sweep.radii(), sweep.laying(), sweep.profile())
            instanceof CurvedGeometry.Laid.Within within
        && (geometry.reaches(within.lines(), sweep.profile(), cell)
            || HoleFill.fills(within.lines().path(), sweep.profile(), cell));
  }

  /// A cell in the authored box is filled unless the snapshot gives ground at or above it in the
  /// column inside the site. Terminals judge even a column dropped by ownership or refused for
  /// reaching outside the site. Only known ground in the clipped segment can stop that column.
  static boolean filled(
      Form.Columns columns,
      Position cell,
      Box bounds,
      Function<Position, Optional<String>> stored) {
    Box box = columns.box();
    if (!in(box, cell)) {
      return false;
    }

    var segment = new Box(cell, new Position(cell.x(), box.max().y(), cell.z()));
    if (!Boxes.overlaps(bounds, segment)) {
      return true;
    }

    long top = Math.min(box.max().y(), bounds.max().y());
    long bottom = Math.max(cell.y(), bounds.min().y());
    for (long y = top; ; y--) {
      Optional<String> block = stored.apply(new Position(cell.x(), y, cell.z()));
      if (block.isPresent() && GroundScan.ground(columns.passes(), block.orElseThrow())) {
        return false;
      }
      // The bottom itself can be ground, and stepping below it can wrap.
      if (y == bottom) {
        return true;
      }
    }
  }

  /// Whether the removal clears the cell: the stored snapshot gives it no content, or one of the
  /// removal's blocks. The snapshot is read inside the bounds alone, as for columns, so a cell it
  /// is not read for counts as cleared.
  private boolean cleared(Form.Removal removal, Position cell) {
    return !in(context.bounds(), cell)
        || context.stored(cell).filter(block -> !removal.blocks().contains(block)).isEmpty();
  }
}
