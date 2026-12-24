package org.assemblyengine.engine.plan.cells;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Predicate;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.FindingCells;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.language.Site;
import org.assemblyengine.engine.plan.compose.Lowered;
import org.assemblyengine.engine.space.Boxes;
import org.assemblyengine.engine.space.CellTree;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.world.Coordinates;

/// Finds the spans that hold none of their element's cells and the spans nothing carries, once
/// every element is placed, and has [SharedStretches] judge each element whose spans it judges. An
/// element's span cells are the cells inside its span boxes that it owns in the plan, alone or with
/// another element, or that a guarded solid of it leaves as they stand, and each must lie in the
/// box of a carrier that names it, returned by another element that is in the plan and has a block
/// of its own there. No block of the world is read to judge a span, since a carrier the design no
/// longer has can leave its blocks standing.
///
/// A failed element is one the plan cannot take at its word: its own spans are not judged, its
/// carriers do not count, and no element that a member of it names is judged for what carries it,
/// since it may be that element's carrier.
final class SpanFindings {
  private final SettingElements setting;

  /// Spans judged against the ownership of the elements that set cells.
  SpanFindings(SettingElements setting) {
    this.setting = setting;
  }

  /// A finding of `AE4174` for each label of each element with a box that holds none of its cells,
  /// of `AE4173`, with the cells, for each label under which some cell is not carried, and of
  /// `AE4175` for each element that carries the same stretch as another.
  ///
  /// @param lowered what the extension elements lowered to
  /// @param failed the elements with a finding of `AE3003`, `AE3005`, `AE3510` or `AE5001`
  /// @param held the elements that are kept out of the plan
  /// @param places the place of each element, by name
  List<Finding> findings(
      List<Lowered> lowered,
      Set<String> failed,
      Set<String> held,
      Map<String, Place.Position> places) {
    List<Lowered.Composed> composed = Lowered.composed(lowered);
    Set<String> unjudged = new TreeSet<>(CodePointOrder.INSTANCE);
    unjudged.addAll(failed);
    unjudged.addAll(held);
    // Whether the element has a block is asked only of one with a carrier.
    Map<String, SortedMap<String, List<Box>>> carriers =
        carriers(
            composed,
            element ->
                !unjudged.contains(element.element().name()) && setting.builds(element, held));
    // An element held out for a conflict still claims, so that two copies of it say why.
    var shared =
        new SharedStretches(
            carriers(
                composed,
                element ->
                    !failed.contains(element.element().name()) && SharedStretches.claims(element)));
    var named = new TreeSet<String>(CodePointOrder.INSTANCE);
    for (Lowered element : lowered) {
      if (failed.contains(element.element().name())) {
        namedBy(element.element().effective(), named);
      }
    }

    var findings = new ArrayList<Finding>();
    for (Lowered.Composed element : composed) {
      String name = element.element().name();
      if (element.carrying().spans().isEmpty() || unjudged.contains(name)) {
        continue;
      }

      Place place = Objects.requireNonNull(places.get(name), "the place of " + name);
      for (String label : element.carrying().empty()) {
        findings.add(
            new Finding.Named(
                Code.PHYSICAL_EMPTY_SPAN, Cause.NO_CELLS, place, name, FindingCells.NONE, label));
      }
      // A claim holds cells outside the spans too, so those a guard leaves there are wanted as
      // well.
      var judged = new ArrayList<Box>(shared.claimed(name));
      element.carrying().spans().forEach(span -> judged.add(span.box()));
      List<Position> has = cellsOf(element, judged, held);
      if (!named.contains(name)) {
        SortedMap<String, List<Box>> on = carriers.getOrDefault(name, Collections.emptySortedMap());
        uncarried(element.carrying().spans(), uncarriedCells(has, on), findings, place, name);
      }
      shared.judge(name, has, element.carrying().spans(), places, findings);
    }

    return findings;
  }

  /// The boxes of the carriers of the elements that count, by the element they carry and then by
  /// the element that returned them. A carrier that names its own element is left out.
  private static Map<String, SortedMap<String, List<Box>>> carriers(
      List<Lowered.Composed> composed, Predicate<Lowered.Composed> counts) {
    var carriers = new TreeMap<String, SortedMap<String, List<Box>>>(CodePointOrder.INSTANCE);
    for (Lowered.Composed element : composed) {
      String name = element.element().name();
      List<Form.Carrier> returned = element.carrying().carriers();
      if (returned.isEmpty() || !counts.test(element)) {
        continue;
      }

      for (Form.Carrier carrier : returned) {
        String carried = carrier.element().text();
        if (!carried.equals(name)) {
          carriers
              .computeIfAbsent(carried, _ -> new TreeMap<>(CodePointOrder.INSTANCE))
              .computeIfAbsent(name, _ -> new ArrayList<>())
              .add(carrier.box());
        }
      }
    }

    return carriers;
  }

  /// Adds the elements that the members hold, those inside records included.
  private static void namedBy(Map<String, Site.MemberValue> members, Set<String> names) {
    for (Site.MemberValue value : members.values()) {
      if (value instanceof Site.MemberValue.ElementValue(String name)) {
        names.add(name);
      } else if (value instanceof Site.MemberValue.ElementsValue(List<String> listed)) {
        names.addAll(listed);
      } else if (value instanceof Site.MemberValue.RecordsValue(var records)) {
        records.forEach(record -> namedBy(record, names));
      }
    }
  }

  /// The cells the element has, from the bottom up: those it owns, and those inside one of the
  /// boxes that its guarded solids leave.
  private List<Position> cellsOf(Lowered.Composed element, List<Box> judged, Set<String> held) {
    var has = new TreeSet<Position>(Coordinates.BOTTOM_UP);
    element.cells().keySet().stream()
        .filter(at -> setting.owns(element, at, held))
        .forEach(has::add);
    for (Lowered.Guard guard : element.guardedFill().guards()) {
      Boxes.cells(guard.box(), judged)
          .filter(at -> setting.leaves(element, at, guard))
          .forEach(has::add);
    }

    return List.copyOf(has);
  }

  /// The cells that no carrier's box holds, in their order.
  private static List<Position> uncarriedCells(
      List<Position> has, SortedMap<String, List<Box>> carriers) {
    var tree = new CellTree(has);
    for (List<Box> boxes : carriers.values()) {
      boxes.forEach(tree::take);
    }
    return tree.left();
  }

  /// Adds the finding of each label whose boxes hold one of the uncarried cells.
  private static void uncarried(
      List<Form.Span> spans,
      List<Position> open,
      List<Finding> findings,
      Place place,
      String name) {
    SortedMap<String, List<Box>> stretches = new TreeMap<>(CodePointOrder.INSTANCE);
    for (Form.Span span : spans) {
      stretches.computeIfAbsent(span.label(), _ -> new ArrayList<>()).add(span.box());
    }

    var tree = new CellTree(open);
    stretches.forEach((label, boxes) -> {
      boxes.forEach(tree::take);
      if (tree.taken() > 0) {
        List<FindingCells.Cell> listed =
            tree.firstTaken(FindingCells.CAP).stream()
                .map(at -> new FindingCells.Cell(at.x(), at.y(), at.z()))
                .toList();
        var cells = new FindingCells(listed, tree.taken() - listed.size());
        findings.add(
            new Finding.Named(
                Code.PHYSICAL_UNCARRIED_SPAN, Cause.UNCARRIED, place, name, cells, label));
      }
      tree.release();
    });
  }
}
