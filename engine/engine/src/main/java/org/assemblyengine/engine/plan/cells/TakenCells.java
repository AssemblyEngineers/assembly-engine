package org.assemblyengine.engine.plan.cells;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.FindingCells;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.language.explain.EditorQueries;
import org.assemblyengine.engine.plan.compose.Composition;
import org.assemblyengine.engine.plan.compose.Lowered;
import org.assemblyengine.extension.api.space.Position;
import org.jspecify.annotations.Nullable;

/// Finds the pairs of elements of which the one written later in their design file takes a block
/// from a solved one. The plan builds the later element's block, so the next solve of the solved
/// element finds a block there that is not its own. Only what the elements set is compared, so a
/// cell that no world read decides gives the finding whether or not it is built.
final class TakenCells {
  private static final String AIR = "minecraft:air";

  private final Composition composition;

  /// Pairs judged by what the composition gives each cell.
  TakenCells(Composition composition) {
    this.composition = composition;
  }

  /// A finding of `AE3006` at each element of each pair, with the cells the solved one loses.
  ///
  /// @param lowered what the extension elements lowered to
  /// @param held the elements that are kept out of the plan, which are in no pair
  /// @param places the place of each element, by name
  List<Finding> findings(
      List<Lowered> lowered, Set<String> held, Map<String, Place.Position> places) {
    var composed = new TreeMap<String, Lowered.Composed>(CodePointOrder.INSTANCE);
    Lowered.composed(lowered).forEach(element -> composed.put(element.element().name(), element));

    var findings = new ArrayList<Finding>();
    composition
        .taken()
        .forEach((loser, cells) -> {
          Lowered.Composed element = composed.get(loser);
          if (element == null || !element.solved() || held.contains(loser)) {
            return;
          }
          // The site can neither solve nor edit an element of a locked library, so it loses no
          // work with the cell. Both of a pair are of one file, so the winner is the library's too.
          if (EditorQueries.isLibraryFile(element.element().place().path())) {
            return;
          }

          var lost = new TreeMap<String, List<FindingCells.Cell>>(CodePointOrder.INSTANCE);
          cells.forEach((at, winner) -> {
            Lowered.SetCell set = Objects.requireNonNull(element.cells().get(at), "a cell it sets");
            if (!held.contains(winner) && changed(at, set)) {
              lost.computeIfAbsent(winner, _ -> new ArrayList<>())
                  .add(new FindingCells.Cell(at.x(), at.y(), at.z()));
            }
          });
          lost.forEach((winner, found) -> {
            if (names(element, winner) || names(composed.get(winner), loser)) {
              return;
            }

            FindingCells listed = FindingCells.of(found);
            findings.add(finding(loser, winner, listed, places));
            findings.add(finding(winner, loser, listed, places));
          });
        });

    return findings;
  }

  /// Whether the element that loses the cell has a block of its structure there, and the cell gets
  /// other content than that block.
  private boolean changed(Position at, Lowered.SetCell set) {
    return set.standing() == Lowered.Standing.STRUCTURE
        && !set.block().equals(AIR)
        && composition.shared().get(at) instanceof Composition.Outcome.Won won
        && !won.source().content().equals(composition.composed(set));
  }

  /// Whether a member of the element names the other. A `cells` element, which is given as null,
  /// has no member that names an element.
  private static boolean names(Lowered.@Nullable Composed element, String other) {
    if (element == null) {
      return false;
    }

    var named = new TreeSet<String>(CodePointOrder.INSTANCE);
    SpanFindings.namedBy(element.element().effective(), named);
    return named.contains(other);
  }

  /// The finding at one element of a pair, with the other after its message.
  private static Finding finding(
      String name, String other, FindingCells cells, Map<String, Place.Position> places) {
    Place.Position place = Objects.requireNonNull(places.get(name), () -> "the place of " + name);
    return new Finding.Named(
        Code.TAKEN_FROM_SOLVED, Cause.TAKEN_FROM_SOLVED, place, name, cells, other);
  }
}
