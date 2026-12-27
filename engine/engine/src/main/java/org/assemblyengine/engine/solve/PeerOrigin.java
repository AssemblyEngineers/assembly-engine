package org.assemblyengine.engine.solve;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.assemblyengine.canonical.json.CodePointOrder;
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
      case "peerEnds" -> PeerEnds.Key.from(kind, argument);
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
    int order = CodePointOrder.INSTANCE.compare(query, other.query);
    if (order != 0) return order;
    order = CodePointOrder.INSTANCE.compare(kind, other.kind);
    if (order != 0) return order;
    return switch (query) {
      case "peers" -> 0;
      case "peerEnds" ->
          PeerEnds.Key.from(kind, argument).compareTo(PeerEnds.Key.from(kind, other.argument));
      case "peersNear" ->
          PeerAreaIntersections.canonical((JsonArray) argument)
              .compareTo(PeerAreaIntersections.canonical((JsonArray) other.argument));
      case "peerNeighborhoods", "peerByName" ->
          CodePointOrder.INSTANCE.compare(
              LinkDeclaration.word(argument), LinkDeclaration.word(other.argument));
      default -> throw SolveInputs.invalid();
    };
  }

  /// The peer reader must check the particular answer, not the union of all returned names.
  public interface Parents {
    /// Tests whether this exact query returned the named peer to the solver.
    boolean supplied(String solver, PeerOrigin origin, String name);
  }

  /// A validation pass has one binding. Several projections of one answer share its membership
  /// index, including a negative answer, but an edit starts a fresh pass.
  static final class Replay {
    private final PeerQueries peers;
    private final Map<PeerOrigin, Set<String>> answers = new LinkedHashMap<>();

    Replay(SolvedBinding binding, String solver, String target) {
      peers = new PeerQueries(binding, solver, target);
    }

    boolean returns(PeerOrigin origin, String name) {
      return answers.computeIfAbsent(origin, this::select).contains(name);
    }

    /// Count distinct candidate comparisons in this pass, independently of the number of links.
    long comparisons() {
      return peers.comparisons();
    }

    /// Recheck this exact question only once, even if it supplied many subjects.
    private Set<String> select(PeerOrigin origin) {
      var argument = origin.argument();
      var kind = origin.kind();
      var answer =
          switch (origin.query()) {
            case "peers" -> peers.ask(kind);
            case "peersNear" ->
                peers.near(kind, PeerAreaIntersections.canonical((JsonArray) argument));
            case "peerNeighborhoods" -> peers.neighborhood(LinkDeclaration.word(argument), kind);
            case "peerEnds" -> peers.endAnswer(PeerEnds.Key.from(kind, argument));
            case "peerByName" ->
                peers.lookup(kind, LinkDeclaration.word(argument)).stream().toList();
            default -> throw SolveInputs.invalid();
          };
      var names = new LinkedHashSet<String>();
      answer.forEach(peer -> names.add(peer.name()));
      return names;
    }
  }
}
