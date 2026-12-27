package org.assemblyengine.engine.solve;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.editor.EditorResult.Element;
import org.assemblyengine.engine.editor.EditorResult.SolvedBinding;

/// A question from a returned view uses that subject's whole place, not the caller's raw boxes.
final class PeerNeighborhoods {
  private PeerNeighborhoods() {}

  /// There is one full-place question per subject and requested kind.
  record Key(String subject, String kind) implements Comparable<Key> {
    @Override
    public int compareTo(Key other) {
      int order = CodePointOrder.INSTANCE.compare(subject, other.subject);
      return order != 0 ? order : CodePointOrder.INSTANCE.compare(kind, other.kind);
    }
  }

  /// An unknown place has no boxes to record and cannot exclude any candidate.
  record Answer(JsonValue boxes, List<Element> peers) {
    /// Keep the full raw geometry separate from the answer's own digests.
    JsonArray encode(SolvedBinding binding, Key key) {
      return new JsonArray(
          List.of(
              new JsonString(key.subject()),
              new JsonString(key.kind()),
              boxes,
              PeerQueries.encodePeers(PeerQueries.recorded(binding, peers))));
    }
  }

  /// Validate rows before testing reachability across both kinds of peer questions.
  static Map<Key, List<String>> read(List<JsonValue> rows) {
    var edges = new LinkedHashMap<Key, List<String>>();
    for (var row : rows) {
      var items = ((JsonArray) row).elements();
      if (items.size() != 4) throw SolveInputs.invalid();
      var key = new Key(LinkDeclaration.word(items.getFirst()), LinkDeclaration.word(items.get(1)));
      if (!edges.isEmpty() && edges.lastEntry().getKey().compareTo(key) >= 0)
        throw SolveInputs.invalid();
      if (items.get(2) != JsonNull.NULL) {
        PeerAreaIntersections.canonical((JsonArray) items.get(2));
      }
      edges.put(
          key,
          PeerQueries.peers((JsonArray) items.getLast()).stream()
              .map(PeerQueries.Peer::name)
              .toList());
    }
    return edges;
  }
}
