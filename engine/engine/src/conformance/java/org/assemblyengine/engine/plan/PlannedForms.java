package org.assemblyengine.engine.plan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.plan.compose.Lowered;
import org.assemblyengine.engine.plan.lower.SolverLowering;
import org.assemblyengine.engine.registry.Registration;
import org.assemblyengine.engine.solve.FormLowering;
import org.assemblyengine.engine.solve.FormLowering.Result;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.sync.protocol.Registry;
import org.assemblyengine.world.Coordinates;

/// Holds a solver's lowering of a sweep to what the plan made of the same sweep, for the
/// conformance tests that plan sweeps.
final class PlannedForms {
  private static final String FACING = "facing";

  private PlannedForms() {}

  /// Makes the solver's call for the sweep of a planned element. It expects the plan's causes for a
  /// sweep the plan refused, and otherwise the plan's cells in the plan's order and, for each slot,
  /// the points a part element bound to it is stamped at.
  ///
  /// @param host the registration of the element that gave the sweep
  /// @param road what the plan made of that element
  /// @param studs what the plan made of the part element of each slot, by the slot's name. Its one
  ///   part is at its origin, with a `facing` that is east before it is turned.
  static void assertSame(
      Registration host,
      Registry registry,
      Box bounds,
      Form.Sweep sweep,
      Lowered road,
      Map<String, Lowered> studs) {
    Result answer =
        new SolverLowering(registry, List.of(host), Map.of(), Map.of())
            .lower(host.component(), host.name(), bounds, List.of(sweep));
    if (road instanceof Lowered.Unresolved unresolved) {
      assertEquals(new Result.Refused(List.copyOf(unresolved.causes())), answer);
      return;
    }

    Lowered.Composed planned = assertInstanceOf(Lowered.Composed.class, road);
    if (planned.outside()) {
      assertEquals(new Result.Refused(List.of(Cause.OUTSIDE_BOUNDS)), answer);
      return;
    }

    Result.Laid laid = assertInstanceOf(Result.Laid.class, answer);
    assertEquals(cells(planned, registry), cells(laid), "a solver's cells");
    assertEquals(studs.keySet(), laid.slots().keySet(), "a solver's slots");
    studs.forEach((name, stud) -> {
      Lowered.Composed stamped = assertInstanceOf(Lowered.Composed.class, stud);
      FormLowering.Slot slot = Objects.requireNonNull(laid.slots().get(name));
      assertEquals(stamped.outside(), slot.outside(), "slot " + name + " reaches outside");
      if (slot.outside()) {
        assertTrue(slot.points().isEmpty(), "slot " + name + " has no points");
      } else {
        assertEquals(points(stamped), points(slot), "the points of slot " + name);
      }
    });
  }

  /// The plan's cells, with each property a part leaves out at the registry's default.
  private static List<String> cells(Lowered.Composed planned, Registry registry) {
    var lines = new ArrayList<String>();
    planned
        .cells()
        .forEach((at, cell) -> {
          var family = Objects.requireNonNull(registry.blocks().get(cell.block()));
          var properties = new TreeMap<String, String>(family.states().defaults());
          properties.putAll(cell.properties());
          lines.add(line(at, cell.block(), properties, cell.properties()));
        });
    return lines;
  }

  private static List<String> cells(Result.Laid laid) {
    var lines = new ArrayList<String>();
    laid.cells()
        .forEach((at, cell) -> {
          var given = cell.part().orElseThrow().content();
          assertEquals(given.block(), cell.state().block());
          lines.add(line(at, given.block(), cell.state().properties(), given.properties()));
        });
    return lines;
  }

  /// A cell with its whole state, then the properties its part sets.
  private static String line(
      Position at, String block, Map<String, String> state, Map<String, String> set) {
    return at + " " + block + new TreeMap<>(state) + " from " + new TreeMap<>(set);
  }

  /// The cells a part element was stamped at, with the way each stamp faces.
  private static Map<Position, String> points(Lowered.Composed stamped) {
    var points = new TreeMap<Position, String>(Coordinates.BOTTOM_UP);
    stamped
        .cells()
        .forEach(
            (at, cell) -> points.put(at, Objects.requireNonNull(cell.properties().get(FACING))));
    return points;
  }

  /// The cells of a slot's points. Where two share a cell, the later one's stamp sets it.
  private static Map<Position, String> points(FormLowering.Slot slot) {
    var points = new TreeMap<Position, String>(Coordinates.BOTTOM_UP);
    slot.points()
        .forEach(point -> points.put(point.at(), point.facing().name().toLowerCase(Locale.ROOT)));
    return points;
  }
}
