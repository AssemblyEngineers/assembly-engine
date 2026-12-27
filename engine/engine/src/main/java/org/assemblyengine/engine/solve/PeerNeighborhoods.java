package org.assemblyengine.engine.solve;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.editor.EditorResult.Element;
import org.assemblyengine.engine.editor.EditorResult.SolvedBinding;
import org.assemblyengine.extension.api.Name;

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

  /// Validate rows before testing reachability. A later row may supply the first view of an earlier
  /// subject, and even a cycle is legal when a direct question reaches it.
  static List<Key> read(List<JsonValue> rows, Set<String> views) {
    var keys = new ArrayList<Key>();
    var edges = new LinkedHashMap<String, List<String>>();
    for (var row : rows) {
      var items = ((JsonArray) row).elements();
      if (items.size() != 4) throw SolveInputs.invalid();
      var key = new Key(word(items.getFirst()), word(items.get(1)));
      if (!keys.isEmpty() && keys.getLast().compareTo(key) >= 0) throw SolveInputs.invalid();
      keys.add(key);
      if (items.get(2) != JsonNull.NULL) {
        PeerAreaIntersections.canonical((JsonArray) items.get(2));
      }
      var next = edges.computeIfAbsent(key.subject(), _ -> new ArrayList<>());
      PeerQueries.peers((JsonArray) items.getLast()).forEach(peer -> next.add(peer.name()));
    }
    follow(edges, views);
    return List.copyOf(keys);
  }

  private static String word(JsonValue value) {
    return new Name(((JsonString) value).value()).text();
  }

  /// Only direct views and their descendants can supply subjects. A membership name or a
  /// disconnected cycle grants no view.
  private static void follow(Map<String, List<String>> edges, Set<String> views) {
    var pending = new ArrayDeque<>(views);
    while (!pending.isEmpty()) {
      for (var next : edges.getOrDefault(pending.removeFirst(), List.of())) {
        if (views.add(next)) pending.addLast(next);
      }
    }
    if (!views.containsAll(edges.keySet())) throw SolveInputs.invalid();
  }
}
