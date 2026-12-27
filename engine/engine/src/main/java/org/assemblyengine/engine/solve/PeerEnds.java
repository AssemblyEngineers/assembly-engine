package org.assemblyengine.engine.solve;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.editor.EditorResult.Element;
import org.assemblyengine.engine.editor.EditorResult.SolvedBinding;
import org.jspecify.annotations.Nullable;

/// Exact contacts between written positions, independent of place and reach.
final class PeerEnds {
  private PeerEnds() {}

  /// One subject and position list per question, regardless of the supplying views.
  record Key(String subject, String kind, String member) implements Comparable<Key> {
    /// Canonical row order.
    @Override
    public int compareTo(Key other) {
      int order = CodePointOrder.INSTANCE.compare(subject, other.subject);
      if (order != 0) return order;
      order = CodePointOrder.INSTANCE.compare(kind, other.kind);
      return order != 0 ? order : CodePointOrder.INSTANCE.compare(member, other.member);
    }

    PeerOrigin origin() {
      return new PeerOrigin("peerEnds", kind, PeerQueries.pair(subject, new JsonString(member)));
    }

    static Key from(String kind, JsonValue argument) {
      var pair = PeerQueries.items(argument);
      return new Key(
          LinkDeclaration.word(pair.getFirst()), kind, LinkDeclaration.word(pair.getLast()));
    }
  }

  /// An omission contributes no ends, even if a member declaration supplies a default.
  static List<JsonValue> ends(Element element, String member) {
    var written = element.members().get(member);
    if (written == null) return List.of();
    var positions = LinkDeclaration.array(written.value());
    if (positions.size() <= 1) return positions;
    return List.of(positions.getFirst(), positions.getLast());
  }

  /// A question has one answer but may have several independently supplied subject views.
  static final class Answer {
    private final List<Element> peers;
    private final Set<PeerOrigin> parents = new java.util.TreeSet<>();

    Answer(List<Element> peers) {
      this.peers = peers;
    }

    List<Element> peers() {
      return peers;
    }

    Set<PeerOrigin> parents() {
      return parents;
    }

    /// A direct question has no parents. All other origins remain distinct in the saved row.
    JsonArray encode(SolvedBinding binding, String component, Key key) {
      JsonValue origins =
          parents.isEmpty()
              ? JsonNull.NULL
              : new JsonArray(
                  parents.stream().<JsonValue>map(parent -> parent.wire(component)).toList());
      return new JsonArray(
          List.of(
              new JsonString(key.subject()),
              new JsonString(key.kind()),
              new JsonString(key.member()),
              origins,
              PeerQueries.encodePeers(PeerQueries.recorded(binding, peers))));
    }
  }

  /// The validated saved answer, with the exact origins to check before replay.
  record Row(Key key, List<PeerOrigin> parents, List<PeerQueries.Peer> peers) {
    Row {
      parents = List.copyOf(parents);
      peers = List.copyOf(peers);
    }

    /// Parent questions must be unique and ordered, even when they supplied identical views.
    static Row read(JsonValue value, String component) {
      var items = LinkDeclaration.exact(value, 5);
      var key =
          new Key(
              LinkDeclaration.word(items.getFirst()),
              LinkDeclaration.word(items.get(1)),
              LinkDeclaration.word(items.get(2)));
      var parents = new ArrayList<PeerOrigin>();
      var origins = items.get(3);
      if (origins != JsonNull.NULL) {
        for (var item : LinkDeclaration.array(origins)) {
          var parent = PeerOrigin.read(item, component, key.kind());
          if (!parents.isEmpty() && parents.getLast().compareTo(parent) >= 0)
            throw SolveInputs.invalid();
          parents.add(parent);
        }
        if (parents.isEmpty()) throw SolveInputs.invalid();
      }
      var peers = PeerQueries.peers((JsonArray) items.getLast());
      if (peers.stream().anyMatch(peer -> peer.name().equals(key.subject())))
        throw SolveInputs.invalid();
      return new Row(key, parents, peers);
    }
  }

  /// A direct row identifies the target even in an ordinary context without a target field.
  static Map<Key, Row> read(List<JsonValue> values, String component, @Nullable String proposed) {
    var rows = new TreeMap<Key, Row>();
    String target = proposed;
    for (var value : values) {
      var row = Row.read(value, component);
      var key = row.key();
      if (!rows.isEmpty() && rows.lastKey().compareTo(key) >= 0) throw SolveInputs.invalid();
      rows.put(key, row);
      if (row.parents().isEmpty()) {
        if (target != null && !target.equals(key.subject())) throw SolveInputs.invalid();
        target = key.subject();
      }
    }
    if (target != null) {
      for (var row : rows.values()) {
        if (row.key().subject().equals(target) != row.parents().isEmpty())
          throw SolveInputs.invalid();
      }
    }
    return rows;
  }
}
