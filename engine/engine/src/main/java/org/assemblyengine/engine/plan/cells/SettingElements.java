package org.assemblyengine.engine.plan.cells;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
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
import org.assemblyengine.engine.space.CellTree;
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
    return setterAt(at).map(Composition.Setter::content);
  }

  /// Who sets a cell and how: its one setter, or the source of a cell several elements set. A cell
  /// in conflict has neither.
  private Optional<Composition.Setter> setterAt(Position at) {
    var cell = new Box(at, at);

    switch (composition.shared().get(at)) {
      case Outcome.Won won -> {
        if (names.contains(won.source().name())) {
          return Optional.of(won.source());
        }
      }
      case Outcome.Conflict _ -> {}
      case null -> {
        for (Site.Element element : cellsElements) {
          if (Boxes.contains(element.box(), cell)) {
            return Optional.of(composition.setter(element, at));
          }
        }

        for (Lowered.Composed element : extensions) {
          Lowered.SetCell set = element.cells().get(at);
          if (set != null) {
            return Optional.of(composition.setter(element.element().name(), set));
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
  /// one it owns or one a guard of it leaves, that holds a block other than air, or columns that no
  /// other element has replaced. It stops at the first such cell.
  boolean builds(Lowered.Composed element, Set<String> held) {
    return element.cells().entrySet().stream()
            .anyMatch(set -> holds(element, set.getKey(), set.getValue().block(), held))
        || element.guardedFill().guards().stream()
            .anyMatch(guard -> Boxes.cells(guard.box()).anyMatch(at -> leaves(element, at, guard)))
        || keepsColumns(element);
  }

  /// Whether the element has columns in whose box it sets no cell of a block other than air.
  /// Columns that stand set no cell, since their own blocks are ground, so no cell can be asked of
  /// them. This is asked only once no cell of the element holds its block, so a cell it still sets
  /// there is one that another element took.
  private static boolean keepsColumns(Lowered.Composed element) {
    List<Box> columns = element.carrying().columns();
    if (columns.isEmpty()) {
      return false;
    }

    var taken =
        new CellTree(
            element.cells().entrySet().stream()
                .filter(set -> !set.getValue().block().equals(AIR))
                .map(Map.Entry::getKey)
                .toList());

    return columns.stream().anyMatch(box -> !taken.any(box));
  }

  /// Whether the element has a cell of a guarded solid's box because the solid leaves it as it
  /// stands: none of the element's cells, set to no other block, at no standing above the solid's
  /// part and in no conflict. A solid of air leaves none. So a cell that would take the fill from
  /// the solid's element before a plan is applied is not the element's afterwards either.
  boolean leaves(Lowered.Composed element, Position at, Lowered.Guard guard) {
    return !guard.block().equals(AIR)
        && !element.cells().containsKey(at)
        && !(composition.shared().get(at) instanceof Outcome.Conflict)
        && setterAt(at)
            .map(setter ->
                setter.content().block().equals(guard.block())
                    && setter.standing().compareTo(guard.standing()) <= 0)
            .orElse(true);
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
