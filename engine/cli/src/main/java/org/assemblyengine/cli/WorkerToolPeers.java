package org.assemblyengine.cli;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import org.assemblyengine.authoring.SiteSettings;
import org.assemblyengine.authoring.api.ToolPeers;
import org.assemblyengine.authoring.api.ToolView;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.solve.PeerAreaIntersections;
import org.assemblyengine.engine.solve.ToolPeerSelection;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Setting;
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

  /// Peer reads need more facts than lookup of a site setting.
  static ToolView capture(
      ToolBinding binding,
      String component,
      EditorResult.Kind subject,
      EditorResult.@Nullable Element target) {
    var facts = binding.facts();
    var metadata = binding.metadata().orElseThrow();
    var view = new WorkerToolPeers(facts, metadata, component, subject, target);
    var peers = view.hasPeers() ? Optional.<ToolPeers>of(view) : Optional.<ToolPeers>empty();
    return view.hasSettings() ? new ToolView(peers, view::setting) : new ToolView(peers);
  }

  /// Each peer needs both its registered kind and its own digest in the captured binding.
  private boolean hasPeers() {
    var capture = facts.authoring();
    if (capture.isEmpty() || capture.orElseThrow().constraints().isEmpty()) return false;
    var own = capture.orElseThrow().own();
    var kinds =
        metadata.kinds().stream()
            .filter(kind -> kind.component().equals(component))
            .map(EditorResult.Kind::name)
            .toList();
    return facts.elements().stream()
        .filter(element -> element.component().equals(component))
        .noneMatch(element -> !kinds.contains(element.kind()) || !own.containsKey(element.name()));
  }

  /// A legacy checkpoint may omit the block list. A block or an inherited member can also prove
  /// that a declaration is missing. Neither case establishes that a scalar is unwritten.
  private boolean hasSettings() {
    if (!facts.settingsCaptured() || facts.load().isEmpty()) return false;
    var load = facts.load().orElseThrow();
    var groups = new LinkedHashMap<String, EditorResult.Group>();
    for (var group : metadata.groups()) {
      if (!load.fingerprints().containsKey(group.component())
          || groups.put(group.component(), group) != null) return false;
    }
    if (!hasValidBlocks(load, groups)) return false;
    for (var kind : metadata.kinds()) {
      var group = groups.get(kind.component());
      for (var member : kind.presentation().members().values()) {
        if (member.facts().members().get("inherits") instanceof JsonString(String name)
            && (group == null || !group.members().containsKey(name))) return false;
      }
    }
    return true;
  }

  /// The reader indexes blocks by group name, so each must belong to a used registration.
  private boolean hasValidBlocks(
      EditorResult.RegisteredLoad load, Map<String, EditorResult.Group> groups) {
    var written = new LinkedHashSet<String>();
    for (var block : facts.settings()) {
      var group = groups.get(block.component());
      if (group == null
          || !load.uses().contains(block.component())
          || !written.add(block.group())
          || !group.name().equals(block.group())
          || !group.members().keySet().containsAll(block.members().keySet())) return false;
    }
    return true;
  }

  /// Keep the captured facts after the worker releases the opening request.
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

  private synchronized Optional<Setting> setting(Name group, Name name) {
    return Optional.of(settings().setting(group, name));
  }

  /// Both paths share one reader, without the solve's observation recorders.
  private SiteSettings settings() {
    if (settings == null) {
      settings = WorkerBinding.settings(metadata, facts.load().orElseThrow(), facts.settings());
    }
    return settings;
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
    var kind =
        metadata.kinds().stream()
            .filter(candidate ->
                candidate.component().equals(component) && candidate.name().equals(peer.kind()))
            .findFirst()
            .orElseThrow();
    var digest =
        Objects.requireNonNull(facts.authoring().orElseThrow().own().get(peer.name())).bytes();
    return WorkerBinding.peer(kind, peer, digest).peer(settings());
  }
}
