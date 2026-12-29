package org.assemblyengine.cli;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import org.assemblyengine.authoring.SiteSettings;
import org.assemblyengine.authoring.api.ToolPeers;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.solve.PeerAreaIntersections;
import org.assemblyengine.engine.solve.ToolPeerSelection;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.serve.ToolBinding;
import org.jspecify.annotations.Nullable;

/// The session's read-only projection of the same checkpoint as its picks.
final class WorkerToolPeers implements ToolPeers {
  private final ToolBinding.Facts facts;
  private final EditorResult.Metadata metadata;
  private final String component;
  private final EditorResult.Kind subject;
  private final EditorResult.@Nullable Element target;
  private final Map<String, Element> elements = new LinkedHashMap<>();
  private @Nullable ToolPeerSelection selection;
  private @Nullable SiteSettings settings;

  /// Older checkpoints can still open a tool even when they lack facts needed for peer reads.
  static Optional<ToolPeers> capture(
      ToolBinding binding,
      String component,
      EditorResult.Kind subject,
      EditorResult.@Nullable Element target) {
    var facts = binding.facts();
    var metadata = binding.metadata().orElseThrow();
    var capture = facts.authoring();
    if (capture.isEmpty() || capture.orElseThrow().constraints().isEmpty()) return Optional.empty();
    var own = capture.orElseThrow().own();
    var kinds =
        metadata.kinds().stream()
            .filter(kind -> kind.component().equals(component))
            .map(EditorResult.Kind::name)
            .toList();
    if (facts.elements().stream()
        .filter(element -> element.component().equals(component))
        .anyMatch(element -> !kinds.contains(element.kind()) || !own.containsKey(element.name()))) {
      return Optional.empty();
    }
    return Optional.of(new WorkerToolPeers(facts, metadata, component, subject, target));
  }

  /// Keep only the facts needed for peer reads after the worker releases the opening request.
  private WorkerToolPeers(
      ToolBinding.Facts facts,
      EditorResult.Metadata metadata,
      String component,
      EditorResult.Kind subject,
      EditorResult.@Nullable Element target) {
    this.facts = facts;
    this.metadata = metadata;
    this.component = component;
    this.subject = subject;
    this.target = target;
  }

  @Override
  public synchronized List<Element> peers(Name kind) {
    Objects.requireNonNull(kind, "kind");
    return views(selection().peers(kind.text()));
  }

  @Override
  public synchronized List<Element> peersNear(Name kind, List<Box> boxes) {
    Objects.requireNonNull(kind, "kind");
    var query =
        new PeerAreaIntersections.Query(
            List.copyOf(boxes).stream().map(WorkerProblem::boundBox).toList());
    return views(selection().near(kind.text(), query));
  }

  /// A tool using only the original callbacks never constructs a selection or loads calculations.
  private ToolPeerSelection selection() {
    if (selection == null) {
      var capture = facts.authoring().orElseThrow();
      var load = facts.load().orElseThrow();
      var binding =
          new EditorResult.SolvedBinding(
              metadata,
              load.uses(),
              capture.constraints().orElseThrow(),
              facts.elements(),
              facts.settings(),
              name -> Objects.requireNonNull(capture.own().get(name), name).bytes());
      selection =
          target == null
              ? ToolPeerSelection.scratch(
                  binding, component, subject, () -> Engine.capturedPeerPlaces(load, binding))
              : ToolPeerSelection.begin(
                  binding,
                  component,
                  subject,
                  target,
                  () -> Engine.capturedPeerPlaces(load, binding));
    }
    return selection;
  }

  private List<Element> views(List<EditorResult.Element> peers) {
    return peers.stream()
        .map(peer -> elements.computeIfAbsent(peer.name(), _ -> view(peer)))
        .toList();
  }

  /// Use the solver's restricted projection, including its own digest and inherited settings.
  private Element view(EditorResult.Element peer) {
    if (settings == null) {
      settings = WorkerBinding.settings(metadata, facts.load().orElseThrow(), facts.settings());
    }
    var kind =
        metadata.kinds().stream()
            .filter(candidate ->
                candidate.component().equals(component) && candidate.name().equals(peer.kind()))
            .findFirst()
            .orElseThrow();
    var digest =
        Objects.requireNonNull(facts.authoring().orElseThrow().own().get(peer.name())).bytes();
    return WorkerBinding.peer(kind, peer, digest).peer(settings);
  }
}
