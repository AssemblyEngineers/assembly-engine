package org.assemblyengine.cli;

import java.nio.file.Path;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.assemblyengine.authoring.SiteSettings;
import org.assemblyengine.authoring.api.DesignEdit;
import org.assemblyengine.authoring.api.DesignLink;
import org.assemblyengine.authoring.api.DesignRow;
import org.assemblyengine.authoring.api.ProposedView;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.editor.DesignChange;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.solve.DesignRewrite;
import org.assemblyengine.engine.solve.PeerAreaIntersections;
import org.assemblyengine.engine.solve.PeerOrigin;
import org.assemblyengine.engine.solve.PeerQueries;
import org.assemblyengine.engine.solve.ProposedAnswers;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.serve.ToolBinding;

/// The solver sees a second, independent graph of peer and design questions. The projected binding
/// uses only the member edit, so other changes cannot silently replace an answer.
final class WorkerProposed implements ProposedView {
  private final Map<String, String> values;
  private final EditorResult.SolvedBinding binding;
  private final String target;
  private final String solver;
  private final SiteSettings settings;
  private final PeerQueries peers;
  private final WorkerLinks links;
  private final Element element;
  private final Map<PeerView, Element> views = new LinkedHashMap<>();
  private final Map<String, JsonValue> presence = new LinkedHashMap<>();
  private boolean targetRead;

  /// An answer grants access only through the origin that supplied this object.
  private record PeerView(String name, PeerOrigin origin) {}

  /// The same printer inputs are available in the worker and in the staged review.
  private record Capture(
      Map<String, EditorResult.Source> sources,
      Map<String, EditorResult.Source> open,
      EditorResult.Metadata metadata,
      EditorResult.RegisteredLoad load,
      EditorResult.AuthoringCapture authoring,
      List<EditorResult.Input> inputs,
      EditorResult.Element target) {
    /// Bind the edited target without consulting a proposed solved file or later jobs.
    EditorResult.SolvedBinding project(Path site, Map<String, String> values)
        throws EngineIoException {
      return Engine.projectMembers(
          site,
          new DesignRewrite.Request(
              sources,
              metadata,
              load,
              authoring,
              inputs,
              new DesignRewrite.Origin.Solved(target, List.of()),
              Set.of(),
              List.of(new DesignChange.Members(values, "")),
              open));
    }
  }

  /// Build the proposal before giving any of its answers to the solver.
  WorkerProposed(
      Path site,
      ToolBinding captured,
      Map<String, EditorResult.Source> open,
      EditorResult.Element original,
      String solver,
      SiteSettings settings,
      DesignEdit.Members edit) {
    this.values = DesignOffer.values(edit.edits());
    this.solver = solver;
    this.target = WorkerBinding.local(original.name());
    this.settings = settings;
    var facts = captured.facts();
    var input =
        new Capture(
            captured.sources(),
            open,
            captured.metadata().orElseThrow(),
            facts.load().orElseThrow(),
            facts.authoring().orElseThrow(),
            facts.inputs().orElse(List.of()),
            original);
    try {
      binding = input.project(site, values);
    } catch (EngineIoException failure) {
      throw new IllegalArgumentException("cannot project members of " + target, failure);
    }
    var edited =
        binding.elements().stream()
            .filter(candidate -> candidate.name().equals(target))
            .findFirst()
            .orElseThrow();
    element = view(edited);
    peers = new PeerQueries(binding, solver, target);
    links = new WorkerLinks(binding, solver, edited, element);
  }

  /// Order does not matter, but every written assignment must be identical.
  boolean same(DesignEdit.Members edit) {
    return values.equals(DesignOffer.values(edit.edits()));
  }

  /// A missing edit is a refusal even when it would have printed no text changes.
  synchronized void requireEdit(List<DesignEdit> edits) {
    var members =
        edits.stream()
            .filter(DesignEdit.Members.class::isInstance)
            .map(DesignEdit.Members.class::cast)
            .toList();
    if (members.size() != 1 || !same(members.getFirst())) {
      throw new IllegalArgumentException(target + " must return the exact proposed member edit");
    }
  }

  @Override
  public synchronized Element element() {
    targetRead = true;
    return element;
  }

  @Override
  public synchronized List<Element> peersNear(Name kind) {
    return neighborhood(target, kind, peers.nearTarget(kind.text()));
  }

  @Override
  public synchronized List<Element> peersNear(Name kind, List<Box> boxes) {
    var query =
        new PeerAreaIntersections.Query(
            List.copyOf(boxes).stream().map(WorkerProblem::boundBox).toList());
    var origin = new PeerOrigin("peersNear", kind.text(), query.encodedSubjects());
    return peers.near(kind.text(), query).stream().map(peer -> peer(peer, origin)).toList();
  }

  @Override
  public synchronized List<Element> peersNear(Element subject, Name kind) {
    Objects.requireNonNull(subject);
    var name = peerSubject(subject).name();
    return neighborhood(name, kind, peers.around(name, kind.text()));
  }

  /// A peer from the original binding cannot authorize a question on the proposed binding.
  private PeerView peerSubject(Element subject) {
    return views.entrySet().stream()
        .filter(entry -> entry.getValue().equals(subject))
        .map(Map.Entry::getKey)
        .findFirst()
        .orElseThrow(
            () -> new IllegalArgumentException("not a peer returned by this proposed view"));
  }

  @Override
  public synchronized List<Element> peersAtEnds(Name member) {
    return endViews(peers.atEnds(Objects.requireNonNull(member).text()));
  }

  @Override
  public synchronized List<Element> peersAtEnds(Element subject, Name member) {
    Objects.requireNonNull(subject);
    Objects.requireNonNull(member);
    var view = peerSubject(subject);
    return endViews(peers.atEnds(view.name(), member.text(), view.origin()));
  }

  private List<Element> endViews(PeerQueries.EndAnswer answer) {
    return answer.peers().stream().map(found -> peer(found, answer.origin())).toList();
  }

  private List<Element> neighborhood(String name, Name kind, List<EditorResult.Element> answer) {
    var origin = new PeerOrigin("peerNeighborhoods", kind.text(), new JsonString(name));
    return answer.stream().map(peer -> peer(peer, origin)).toList();
  }

  private Element peer(EditorResult.Element found, PeerOrigin origin) {
    return views.computeIfAbsent(
        new PeerView(found.name(), origin), _ -> links.peer(found, view(found), origin));
  }

  /// A peer has its own digest but no files or digests through references.
  private Element view(EditorResult.Element found) {
    var kind = SolveInputsProof.kind(binding.metadata(), found);
    presence.put(found.name(), WorkerBinding.peerPresence(kind, found));
    return WorkerBinding.peer(kind, found, binding.ownDigests().apply(found.name())).peer(settings);
  }

  @Override
  public synchronized List<DesignRow> incoming(DesignLink link) {
    return links.incoming(link);
  }

  @Override
  public synchronized List<DesignRow> outgoing(DesignLink link) {
    return links.outgoing(link);
  }

  /// Both passes count their own candidate comparisons.
  synchronized long comparisons() {
    return peers.comparisons();
  }

  /// Returned peers can supply inherited settings and member defaults.
  synchronized Set<String> viewNames() {
    return peers.viewNames();
  }

  /// Keep the continuing questions apart from the edit that produced them.
  synchronized Optional<JsonObject> observation() {
    var digest = targetRead ? HexFormat.of().formatHex(binding.ownDigests().apply(target)) : "";
    return ProposedAnswers.observed(solver, target, peers, links.observed(), digest);
  }

  /// A no-op edit and an unused view still bind the offer to this exact proposal.
  synchronized JsonObject evidence() {
    var assignments = new LinkedHashMap<String, JsonValue>();
    values.forEach((member, text) -> assignments.put(member, new JsonString(text)));
    var proof = new LinkedHashMap<String, JsonValue>();
    proof.put("members", new JsonObject(assignments));
    proof.put("presence", new JsonObject(presence));
    observation().ifPresent(answer -> proof.put("answers", answer));
    return new JsonObject(proof);
  }

  /// Reconstruct this job's projection on the staged inputs before its own changes. The ordinary
  /// solved-file check then verifies the same answers on the complete edited design.
  static void check(
      Path site,
      EditorResult before,
      String target,
      JsonObject evidence,
      Map<String, EditorResult.Source> open)
      throws EngineIoException {
    var fields = evidence.members();
    var assignments = (JsonObject) Objects.requireNonNull(fields.get("members"));
    var edits = new LinkedHashMap<String, String>();
    assignments.members().forEach((name, value) -> edits.put(name, ((JsonString) value).value()));
    var bound = before.bound().orElseThrow();
    var input =
        new Capture(
            before.sources(),
            open,
            before.metadata().orElseThrow(),
            bound.registeredLoad().orElseThrow(),
            bound.authoring().orElseThrow(),
            bound.inputs(),
            SolveChanges.element(before, target));
    var projected = input.project(site, edits);
    if (fields.get("answers") instanceof JsonObject answers
        && !new ProposedAnswers(answers).replay(projected, WorkerBinding.local(target)).matches()) {
      throw new IllegalArgumentException("the proposed answers changed for " + target);
    }
    var presence = (JsonObject) Objects.requireNonNull(fields.get("presence"));
    SolveInputsProof.checkPeers(projected.metadata(), projected.elements(), presence);
  }
}
