package org.assemblyengine.engine.solve;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import org.assemblyengine.engine.editor.EditorResult.Element;
import org.assemblyengine.engine.editor.EditorResult.Kind;
import org.assemblyengine.engine.editor.EditorResult.SolvedBinding;
import org.assemblyengine.engine.solve.PeerPlaces.Place;
import org.assemblyengine.engine.solve.PeerPlaces.Query;
import org.jspecify.annotations.Nullable;

/// The solver's membership and place rules without its evidence. A moving pointer can supply
/// arbitrarily many different boxes, so cache the candidates and places, never the questions.
public final class ToolPeerSelection {
  private final SolvedBinding binding;
  private final String component;
  private final Kind subject;
  private final @Nullable Element target;
  private final Supplier<SolvedBinding> calculations;
  private final Map<String, List<Element>> members = new LinkedHashMap<>();
  private final Map<String, Place> places = new LinkedHashMap<>();
  private @Nullable SolvedBinding calculated;

  /// A new element has no target to exclude and no written members to resolve.
  public static ToolPeerSelection scratch(
      SolvedBinding binding, String component, Kind subject, Supplier<SolvedBinding> calculations) {
    return new ToolPeerSelection(binding, component, subject, null, calculations);
  }

  /// An existing edit takes its place from the captured target.
  public static ToolPeerSelection begin(
      SolvedBinding binding,
      String component,
      Kind subject,
      Element target,
      Supplier<SolvedBinding> calculations) {
    return new ToolPeerSelection(binding, component, subject, target, calculations);
  }

  /// The session shares one captured registration across all its questions.
  private ToolPeerSelection(
      SolvedBinding binding,
      String component,
      Kind subject,
      @Nullable Element target,
      Supplier<SolvedBinding> calculations) {
    this.binding = binding;
    this.component = component;
    this.subject = subject;
    this.target = target;
    this.calculations = calculations;
  }

  /// The same immutable membership as the solver, without recording digests.
  public List<Element> peers(String kind) {
    return members.computeIfAbsent(
        kind,
        name -> {
          PeerSelections.declaration(binding, component, name);
          return PeerQueries.select(
              binding, component, name, target == null ? null : target.name());
        });
  }

  /// Keep the full place of each element across successive calls with different boxes.
  public List<Element> near(String kind, PeerAreaIntersections.Query boxes) {
    var candidates = peers(kind);
    var declaration = PeerSelections.declaration(binding, component, kind);
    var reach =
        target != null
            ? place(subject, target).geometry().map(PeerPlaces.Geometry::reach)
            : PeerPlaces.scratch(subject);
    if (reach.isEmpty()) return candidates;
    Query query = reach.orElseThrow().query(boxes.subjects());
    return candidates.stream().filter(peer -> query.meets(place(declaration, peer))).toList();
  }

  /// An unknown place is also an answer. Never retry a failed calculation during a move.
  private Place place(Kind kind, Element element) {
    return places.computeIfAbsent(
        element.name(),
        _ ->
            PeerPlaces.place(
                kind.referencePlace().isPresent() ? calculatedBinding() : binding, kind, element));
  }

  private SolvedBinding calculatedBinding() {
    if (calculated == null) calculated = calculations.get();
    return calculated;
  }
}
