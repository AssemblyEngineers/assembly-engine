package org.assemblyengine.engine.solve;

import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.SortedMap;
import java.util.SortedSet;
import java.util.TreeMap;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.Part;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.extension.api.space.Side;

/// Lowers a solver's forms as a plan lowers an element's, under one captured registry and one
/// generation of components. It reads no world and sees no element.
public interface FormLowering {
  /// Lowers the forms as those of an element of the kind.
  ///
  /// @param component the id of the component that registered the kind
  /// @param bounds the site's bounds
  /// @throws IllegalArgumentException when a form reads the stored world or names another element
  Result lower(String component, String kind, Box bounds, List<Form> forms);

  /// Every block that lowering the forms reads in the registry, in code point order.
  SortedSet<String> blocks(List<Form> forms);

  /// A fingerprint of everything lowering reads of a block, or none when the registry does not list
  /// it. Two registries that give a block one fingerprint lower its parts alike.
  Optional<Fingerprint> fingerprint(String block);

  /// What the forms lower to, or why a plan would refuse them.
  sealed interface Result {
    /// The forms' cells, and the points of their slots by name.
    ///
    /// @param cells what each cell holds, by y, then z, then x
    /// @param slots the slots of the sweeps, in code point order of their names
    record Laid(SortedMap<Position, Cell> cells, SortedMap<String, Slot> slots) implements Result {
      /// Copies the maps in their own order.
      public Laid {
        cells = Collections.unmodifiableSortedMap(new TreeMap<>(cells));
        slots = Collections.unmodifiableSortedMap(new TreeMap<>(slots));
      }
    }

    /// A refusal.
    ///
    /// @param causes the causes the plan's finding would name, at least one, in its order
    record Refused(List<Cause> causes) implements Result {
      /// Copies the causes.
      public Refused {
        causes = List.copyOf(causes);
      }
    }
  }

  /// The state of one cell and the part that won it, or none for a cell a clear won.
  ///
  /// @param state the block with every property it has
  /// @param part the part as its form turned it, with the properties the part sets and the
  ///   directional ones a turn read from the registry
  record Cell(BlockState state, Optional<Part> part) {}

  /// The points of a slot, none when it is outside.
  ///
  /// @param outside whether a plan refuses a part element bound to the slot for leaving the bounds,
  ///   which a cell the slot passes between two points can cause
  record Slot(boolean outside, List<Point> points) {
    /// Copies the points.
    public Slot {
      points = List.copyOf(points);
    }
  }

  /// A slot point and the side a part stamped there has its east turned to.
  record Point(Position at, Side facing) {}
}
