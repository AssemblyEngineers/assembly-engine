package org.assemblyengine.engine.plan.core;

import java.util.Collections;
import java.util.List;
import java.util.OptionalInt;
import java.util.SortedSet;
import java.util.TreeSet;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.sync.protocol.Registry;

/// The terminal-seam and captured-support conditions the components of a load declare, as data
/// naming an element kind and what its cells must meet. It is in the shared plan package for the
/// reason [Connection] is: the cell planner evaluates it, and it names no class that runs component
/// code.
///
/// @param seams the terminal-seam conditions, in the order of the components and then of their
///   declarations
/// @param supports the captured-support conditions, in the same order
public record Conditions(List<Seam> seams, List<Support> supports) {
  /// No condition.
  public static final Conditions NONE = new Conditions(List.of(), List.of());

  /// The margin of a condition: each reports only cells one step from a cell of the element.
  static final int MARGIN = 1;

  /// Copies the lists.
  public Conditions {
    seams = List.copyOf(seams);
    supports = List.copyOf(supports);
  }

  /// The plan manifest's `rule_margin`: the largest margin a condition declares, empty when the
  /// components declare none.
  public OptionalInt margin() {
    return seams.isEmpty() && supports.isEmpty() ? OptionalInt.empty() : OptionalInt.of(MARGIN);
  }

  /// A terminal-seam condition of the elements of an element kind of a component.
  ///
  /// @param component the id of the component that declared it
  /// @param kind the element kind's name
  /// @param kinds the names of the element kinds whose elements may own a seam cell
  /// @param blocks the block ids a seam cell may hold
  public record Seam(
      String component, String kind, SortedSet<String> kinds, SortedSet<String> blocks) {
    /// Copies the sets in code point order.
    public Seam {
      kinds = sorted(kinds);
      blocks = sorted(blocks);
    }
  }

  /// A captured-support condition of the cells of a role of the elements of an element kind of a
  /// component.
  ///
  /// @param component the id of the component that declared it
  /// @param kind the element kind's name
  /// @param role the role's full name, `<last id segment>:<name>`
  /// @param side the direction from a cell of the role to the neighbor it leans on
  /// @param blocks the block ids the neighbor may hold
  /// @param sturdy whether the neighbor may instead have its face toward the cell sturdy
  public record Support(
      String component,
      String kind,
      String role,
      Registry.Direction side,
      SortedSet<String> blocks,
      boolean sturdy) {
    /// Copies the blocks in code point order.
    public Support {
      blocks = sorted(blocks);
    }
  }

  /// Returns an immutable copy ordered by Unicode code point.
  private static SortedSet<String> sorted(SortedSet<String> given) {
    var copy = new TreeSet<String>(CodePointOrder.INSTANCE);
    copy.addAll(given);

    return Collections.unmodifiableSortedSet(copy);
  }
}
