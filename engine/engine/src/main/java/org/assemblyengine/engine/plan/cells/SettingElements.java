package org.assemblyengine.engine.plan.cells;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.engine.language.Site;
import org.assemblyengine.engine.plan.compose.Composition;
import org.assemblyengine.engine.plan.compose.Composition.Outcome;
import org.assemblyengine.engine.plan.compose.Lowered;
import org.assemblyengine.engine.plan.compose.PlanCell;
import org.assemblyengine.engine.space.Boxes;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.sync.protocol.Content;

/// The elements whose cells the plan sets, and who sets and owns a cell once the elements compose.
///
/// An element sets cells when it has no cause of `AE5001`, though it may get `AE5007` for cells
/// already in place, which only its planned cells show. The planner adds each such element as it
/// finds it, and the cell prediction and the findings read the set after that. A cell that several
/// elements set goes to the composition's outcome for it; any other cell goes to the first setting
/// element that holds it.
final class SettingElements {
  private static final String AIR = "minecraft:air";

  private final Composition composition;

  /// The `cells` elements that set cells.
  private final List<Site.Element> cellsElements = new ArrayList<>();

  /// The extension elements that set cells.
  private final List<Lowered.Composed> extensions = new ArrayList<>();

  /// The names of the elements in `cellsElements` and `extensions`.
  private final Set<String> names = new TreeSet<>(CodePointOrder.INSTANCE);

  /// An empty set of elements that compose by `composition`.
  SettingElements(Composition composition) {
    this.composition = composition;
  }

  /// Adds a `cells` element that sets cells.
  void add(Site.Element element) {
    cellsElements.add(element);
    names.add(element.name());
  }

  /// Adds an extension element that sets cells.
  void add(Lowered.Composed element) {
    extensions.add(element);
    names.add(element.element().name());
  }

  List<String> boxNames() {
    return cellsElements.stream().map(Site.Element::name).toList();
  }

  List<String> extensionNames() {
    return extensions.stream().map(element -> element.element().name()).toList();
  }

  /// What the design sets a cell to, before its own prediction, when it is a set cell, or none. A
  /// cell several elements set is set to its source's content, and a conflict sets none.
  Optional<Content> contentAt(Position at) {
    var cell = new Box(at, at);

    switch (composition.shared().get(at)) {
      case Outcome.Won won -> {
        if (names.contains(won.source().name())) {
          return Optional.of(won.source().content());
        }
      }
      case Outcome.Conflict _ -> {}
      case null -> {
        for (Site.Element element : cellsElements) {
          if (Boxes.contains(element.box(), cell)) {
            return Optional.of(composition.block(element).at(element.box().min().y(), at.y()));
          }
        }

        for (Lowered.Composed element : extensions) {
          Lowered.SetCell set = element.cells().get(at);
          if (set != null) {
            return Optional.of(composition.composed(set));
          }
        }
      }
    }

    return Optional.empty();
  }

  /// Whether an extension element that is in the plan owns a cell it sets once the elements are
  /// composed, alone or with another element: as the cell's source, as a co-owner, or as one that
  /// set what the source did and lost the cell to its name alone, so that no name decides the
  /// answer. Only a cell that several elements set asks who else sets it, so judging each cell of a
  /// large element does not search every element for it.
  boolean owns(Lowered.Composed element, Position at, Set<String> held) {
    Lowered.SetCell set = element.cells().get(at);
    if (set == null || set.owner().isEmpty()) {
      return false;
    }

    String name = element.element().name();
    return switch (composition.shared().get(at)) {
      case null -> true;
      case Outcome.Won won ->
          composition.alike(at, name)
              || ((won.source().name().equals(name) || won.coOwners().contains(name))
                  && !held.contains(won.source().name())
                  && won.coOwners().stream().noneMatch(held::contains));
      case Outcome.Conflict _ -> false;
    };
  }

  /// Whether an extension element that is in the plan has a block of its own there: a cell it has,
  /// one it owns or one a guard of it leaves, that holds a block other than air. It stops at the
  /// first such cell.
  boolean builds(Lowered.Composed element, Set<String> held) {
    return element.cells().entrySet().stream()
            .anyMatch(set -> holds(element, set.getKey(), set.getValue().block(), held))
        || element.guardedFill().guards().stream()
            .anyMatch(guard ->
                Boxes.cells(guard.box()).anyMatch(at -> leaves(element, at, guard.block())));
  }

  /// Whether the element has a cell of the box of a guarded solid of the block because the solid
  /// leaves it as it stands: none of the element's cells, set to no other block and in no conflict.
  /// A solid of air leaves none. The cells a plan filled answer this the same once it is applied,
  /// when the guard skips them.
  boolean leaves(Lowered.Composed element, Position at, String block) {
    return !block.equals(AIR)
        && !element.cells().containsKey(at)
        && !(composition.shared().get(at) instanceof Outcome.Conflict)
        && contentAt(at).map(content -> content.block().equals(block)).orElse(true);
  }

  /// Whether the cell holds, once the elements are composed, the block the element sets it to,
  /// which is not air, and the element owns it.
  private boolean holds(Lowered.Composed element, Position at, String block, Set<String> held) {
    return !block.equals(AIR)
        && owns(element, at, held)
        && (!(composition.shared().get(at) instanceof Outcome.Won won)
            || won.source().content().block().equals(block));
  }

  /// The element and role that own a cell once the elements are composed, empty when no element
  /// that is in the plan sets it or its contenders conflict. A cell is owned whether or not the
  /// plan writes it, since one that is in place already is still its source's.
  ///
  /// @param held the elements held out of the plan, which own nothing
  Optional<PlanCell.Owner> ownerAfter(Position at, Set<String> held) {
    var cell = new Box(at, at);

    switch (composition.shared().get(at)) {
      case Outcome.Won won -> {
        if (!held.contains(won.source().name())
            && won.coOwners().stream().noneMatch(held::contains)) {
          return won.source().owner();
        }
      }
      case Outcome.Conflict _ -> {}
      case null -> {
        for (Site.Element element : cellsElements) {
          if (!held.contains(element.name()) && Boxes.contains(element.box(), cell)) {
            return Optional.of(new PlanCell.Owner(element.name(), PlanCell.Role.BASE));
          }
        }

        for (Lowered.Composed element : extensions) {
          Lowered.SetCell set = element.cells().get(at);
          if (set != null && !held.contains(element.element().name())) {
            return set.owner();
          }
        }
      }
    }

    return Optional.empty();
  }
}
