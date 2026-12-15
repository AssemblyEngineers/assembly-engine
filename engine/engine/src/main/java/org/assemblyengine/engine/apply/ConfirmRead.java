package org.assemblyengine.engine.apply;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.SortedSet;
import java.util.TreeSet;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.plan.core.ContentEquality;
import org.assemblyengine.engine.plan.directory.PlanPaths;
import org.assemblyengine.engine.plan.directory.PlanReading;
import org.assemblyengine.engine.store.Servers;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Equality;
import org.assemblyengine.sync.protocol.Mask;
import org.assemblyengine.world.Coordinates;
import org.assemblyengine.world.snapshot.SnapshotView;

/// Step 6 of the apply pipeline: reads each `confirm` cell of a plan from the target again, by
/// [RegionReads], and refuses the plan when the world no longer holds what the plan adopts.
final class ConfirmRead {
  private ConfirmRead() {}

  /// The elements that own a `confirm` cell whose content in an answer differs from its `from`, and
  /// those that own one an answer gives no content.
  private static final class Elements {
    private final SortedSet<String> differing = new TreeSet<>(CodePointOrder.INSTANCE);
    private final SortedSet<String> unknown = new TreeSet<>(CodePointOrder.INSTANCE);

    SortedSet<String> differing() {
      return differing;
    }

    SortedSet<String> unknown() {
      return unknown;
    }
  }

  /// The findings that refuse the plan, or none when every `confirm` cell holds its `from`. A cell
  /// holds it when the content the answers give it is equal to it under `masks`. A plan with no
  /// `confirm` cell sends nothing.
  static List<Finding> check(
      PlanReading.Request request, Servers.Server target, Map<String, Mask> masks)
      throws EngineIoException {
    var equality = new Equality(masks);
    var elements = new Elements();
    List<Finding> unusable =
        RegionReads.read(
            target,
            request.dimension(),
            request.cells().confirms(),
            PlanReading.Confirm::at,
            (cells, answer) -> compare(cells, answer, equality, elements));

    return unusable.isEmpty() ? findings(request.planId(), elements) : unusable;
  }

  /// Marks the element of each cell whose content in the answer is not equal to its `from` under
  /// the masks, and of each the answer gives no content.
  private static void compare(
      List<PlanReading.Confirm> cells, SnapshotView view, Equality equality, Elements elements) {
    for (PlanReading.Confirm cell : cells) {
      var at = Coordinates.fromSync(cell.at());
      Optional<Content> held = view.knows(new Box(at, at)) ? view.contentAt(at) : Optional.empty();
      if (held.isEmpty()) {
        elements.unknown().add(cell.element());
      } else if (!ContentEquality.equal(equality, held.get(), cell.from())) {
        elements.differing().add(cell.element());
      }
    }
  }

  /// One finding for each element and cause, in code point order of the elements and with an
  /// element's `differs` before its `unknown_content`, placed at the plan's directory.
  private static List<Finding> findings(String planId, Elements elements) {
    var place = new Place.WholeFile(PlanPaths.directory(planId));
    var refused = new TreeSet<String>(CodePointOrder.INSTANCE);
    refused.addAll(elements.differing());
    refused.addAll(elements.unknown());

    var findings = new ArrayList<Finding>();
    for (String element : refused) {
      if (elements.differing().contains(element)) {
        findings.add(new Finding.Named(Code.CONFIRM, Cause.DIFFERS, place, element));
      }
      if (elements.unknown().contains(element)) {
        findings.add(new Finding.Named(Code.CONFIRM, Cause.UNKNOWN_CONTENT, place, element));
      }
    }

    return List.copyOf(findings);
  }
}
