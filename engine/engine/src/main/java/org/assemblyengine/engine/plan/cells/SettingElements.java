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
  /// composed, as [#ownerAfter] tells it. Only a cell that several elements set asks who else sets
  /// it, so judging each cell of a large element does not search every element for it.
  boolean owns(Lowered.Composed element, Position at, Set<String> held) {
    if (composition.shared().containsKey(at)) {
      String name = element.element().name();
      return ownerAfter(at, held).filter(owner -> owner.element().equals(name)).isPresent();
    }

    Lowered.SetCell set = element.cells().get(at);
    return set != null && set.owner().isPresent();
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
