package org.assemblyengine.engine.solve;

import java.util.Optional;
import org.assemblyengine.engine.editor.EditorResult.Element;
import org.assemblyengine.engine.editor.EditorResult.Kind;
import org.assemblyengine.engine.editor.EditorResult.SolvedBinding;
import org.assemblyengine.engine.reference.BoundCalculations;
import org.assemblyengine.extension.api.ReferencePlace;

/// Compute a complete place from the current binding. A missing calculation, unreadable path or
/// failing calculation can never justify excluding a candidate.
final class ReferencePlaces {
  private ReferencePlaces() {}

  /// Only the matching registration can interpret the retained tree.
  static Optional<PeerPlaces.Geometry> geometry(SolvedBinding binding, Kind kind, Element element) {
    var declaration = kind.referencePlace().orElseThrow();
    var owner = new ReferencePlace.Target(kind.component(), kind.name());
    var place = binding.calculations().get(owner);
    if (place == null
        || !declaration.implementation().equals(place.implementation())
        || !declaration.inputs().equals(place.inputs())) return Optional.empty();
    try {
      return BoundCalculations.calculate(
              place,
              element.name(),
              element.members(),
              () ->
                  new ReferenceInputs(binding, kind.component())
                      .project(kind, element, place.inputs()))
          .map(ReferencePlaces::geometry);
    } catch (IllegalArgumentException
        | ArithmeticException
        | ClassCastException
        | NullPointerException
        | java.util.NoSuchElementException
        | StackOverflowError failure) {
      return Optional.empty();
    }
  }

  /// The returned boxes already cover all effects. Only direct questions use the reach.
  private static PeerPlaces.Geometry geometry(ReferencePlace.Bound bound) {
    var boxes = bound.boxes().stream().map(box -> SolveInputs.box(box.min(), box.max())).toList();
    var canonical = new PeerAreaIntersections.Query(boxes).subjects();
    var reach = new PeerPlaces.Reach(bound.horizontal(), bound.up(), bound.down());
    return new PeerPlaces.Geometry(
        canonical, canonical.stream().map(SolveInputs::spatialBox).toList(), reach);
  }
}
