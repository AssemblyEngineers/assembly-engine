package org.assemblyengine.engine.solve;

import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.editor.EditorResult.SolvedBinding;
import org.assemblyengine.engine.schema.Forms;
import org.jspecify.annotations.Nullable;

/// A separate question graph rooted at the edited target. The member edit belongs to the private
/// review. The continuing answers can be replayed directly on the accepted design.
public final class ProposedAnswers {
  private final String target;
  private final String solver;
  private final @Nullable String digest;
  private final PeerSelections.@Nullable Saved peers;
  private final DesignLinks.@Nullable Saved links;

  /// Read only the direct and full-place questions available through the proposed view.
  public ProposedAnswers(JsonObject observation) {
    var fields = new LinkedHashMap<>(observation.members());
    target = LinkDeclaration.word(Objects.requireNonNull(fields.remove("target")));
    solver = LinkDeclaration.text(Objects.requireNonNull(fields.remove("solver")));
    if (!Forms.COMPONENT_ID.matcher(solver).matches() || fields.isEmpty())
      throw SolveInputs.invalid();
    digest = Optional.ofNullable(fields.remove("digest")).map(LinkDeclaration::text).orElse(null);
    if (digest != null && !digest.matches("[0-9a-f]{64}")) throw SolveInputs.invalid();
    var saved = Optional.ofNullable(fields.remove("links")).map(DesignLinks::read).orElse(null);
    links = saved;
    if (!Set.of("peersNear", "peerNeighborhoods", "referencePlaces", "peerEnds")
        .containsAll(fields.keySet())) {
      throw SolveInputs.invalid();
    }
    peers = fields.isEmpty() ? null : PeerSelections.proposed(fields, solver, target);
    if (saved != null) {
      if (!saved.solver().equals(solver)) throw SolveInputs.invalid();
      saved.validateOrigins(
          (owner, origin, name) -> peers != null && peers.supplied(owner, origin, name));
    }
  }

  /// All questions in a single solved member belong to the same solver.
  public void requireSolver(String component) {
    if (!solver.equals(component)) throw SolveInputs.invalid();
  }

  /// The edited target's digest is needed only when the solver requested its view directly.
  public static Optional<JsonObject> observed(
      String solver, String target, PeerQueries peers, DesignLinks links, String digest) {
    var fields = new LinkedHashMap<String, JsonValue>(peers.selections());
    links.observed().ifPresent(rows -> fields.put("links", rows));
    if (!digest.isEmpty()) fields.put("digest", new JsonString(digest));
    if (fields.isEmpty()) return Optional.empty();
    fields.put("solver", new JsonString(solver));
    fields.put("target", new JsonString(target));
    return Optional.of(new JsonObject(fields));
  }

  /// Count all distinct peer comparisons even if a different observation has gone stale.
  public PeerSelections.Replay replay(SolvedBinding binding, String element) {
    var result =
        peers == null ? new PeerSelections.Replay(true, 0) : peers.replay(binding, element);
    boolean matches =
        result.matches()
            && target.equals(element)
            && binding.uses().contains(solver)
            && (digest == null
                || digest.equals(HexFormat.of().formatHex(binding.ownDigests().apply(element))))
            && (links == null || links.matches(binding, element));
    return new PeerSelections.Replay(matches, result.comparisons());
  }

  /// A query forbids additions of the same kind even if its answer was empty.
  public boolean asked(String owner, String kind) {
    return peers != null && peers.asked(owner, kind);
  }

  /// Only actual peers expand the scope of inherited values and member defaults.
  public Set<String> viewNames() {
    return peers == null ? Set.of() : peers.viewNames();
  }
}
