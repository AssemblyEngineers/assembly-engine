package org.assemblyengine.engine.solve;

import java.util.Arrays;
import java.util.List;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.editor.EditorResult.SolvedBinding;

/// Identifies the exact query that supplied a view, even when several answers include its name.
public record PeerOrigin(String query, String kind, JsonValue argument)
    implements Comparable<PeerOrigin> {
  /// Only queries that can supply a view have an origin.
  public PeerOrigin {
    switch (query) {
      case "peers" -> {
        if (argument != JsonNull.NULL) throw SolveInputs.invalid();
      }
      case "peersNear" -> PeerAreaIntersections.canonical((JsonArray) argument);
      case "peerNeighborhoods", "peerByName" -> LinkDeclaration.word(argument);
      default -> throw SolveInputs.invalid();
    }
  }

  /// Ordinary peers retain their original three-part encoding.
  JsonArray wire(String component) {
    var prefix = List.of(new JsonString(query), new JsonString(component), new JsonString(kind));
    if (argument == JsonNull.NULL) return new JsonArray(List.copyOf(prefix));
    return new JsonArray(List.of(prefix.getFirst(), prefix.get(1), prefix.getLast(), argument));
  }

  /// The recorded kind and component must agree with the subject.
  static PeerOrigin read(JsonValue value, String component, String kind) {
    var items = LinkDeclaration.array(value);
    if (items.size() != 3 && items.size() != 4) throw SolveInputs.invalid();
    var origin =
        new PeerOrigin(
            LinkDeclaration.text(items.getFirst()),
            kind,
            items.size() == 3 ? JsonNull.NULL : items.getLast());
    if (!origin.wire(component).equals(value)) throw SolveInputs.invalid();
    return origin;
  }

  /// Distinct origins break ties between projections of the same subject and members.
  @Override
  public int compareTo(PeerOrigin other) {
    return Arrays.compareUnsigned(
        CanonicalJson.write(wire("")), CanonicalJson.write(other.wire("")));
  }

  /// The peer reader must check the particular answer, not the union of all returned names.
  public interface Parents {
    /// Tests whether this exact query returned the named peer to the solver.
    boolean supplied(String solver, PeerOrigin origin, String name);
  }

  /// A condition can be rechecked independently of a solved file, using the exact parent scope.
  boolean returns(SolvedBinding binding, String solver, String target, String name) {
    var peers = new PeerQueries(binding, solver, target);
    var answer =
        switch (query) {
          case "peers" -> peers.ask(kind);
          case "peersNear" ->
              peers.near(kind, PeerAreaIntersections.canonical((JsonArray) argument));
          case "peerNeighborhoods" -> peers.neighborhood(LinkDeclaration.word(argument), kind);
          case "peerByName" -> peers.lookup(kind, LinkDeclaration.word(argument)).stream().toList();
          default -> throw SolveInputs.invalid();
        };
    return answer.stream().anyMatch(peer -> peer.name().equals(name));
  }
}
