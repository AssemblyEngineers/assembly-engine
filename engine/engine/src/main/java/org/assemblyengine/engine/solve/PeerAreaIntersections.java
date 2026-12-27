package org.assemblyengine.engine.solve;

import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.assemblyengine.canonical.json.CanonicalStream;
import org.assemblyengine.canonical.json.CanonicalStream.NotCanonical;
import org.assemblyengine.canonical.json.CanonicalStream.Token;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.editor.EditorResult.Box;
import org.assemblyengine.engine.solve.SolveInputs.Area;
import org.assemblyengine.engine.space.Boxes;
import org.jspecify.annotations.Nullable;

/// The scoped queries and results that a saved solve depends on, including empty results.
public final class PeerAreaIntersections {
  private static final Comparator<Box> BOX_ORDER =
      Comparator.comparingLong(Box::minY)
          .thenComparingLong(Box::minZ)
          .thenComparingLong(Box::minX)
          .thenComparingLong(Box::maxY)
          .thenComparingLong(Box::maxZ)
          .thenComparingLong(Box::maxX);
  private final List<String> kinds;
  private final Map<Query, List<Area>> queries;

  private PeerAreaIntersections(List<String> kinds, Map<Query, List<Area>> queries) {
    this.kinds = kinds;
    this.queries = Collections.unmodifiableMap(queries);
  }

  /// The union of inclusive subject boxes. Sorting and removing equal boxes makes input order and
  /// repetitions immaterial to the recorded query.
  public record Query(List<Box> subjects) implements Comparable<Query> {
    /// Rejects reversed corners because they do not describe cells on the authoring grid.
    public Query {
      subjects = List.copyOf(subjects).stream().distinct().sorted(BOX_ORDER).toList();
      subjects.forEach(SolveInputs::requireBox);
    }

    /// Keeps the order and identities of the authorized peer projection.
    public List<Area> select(List<Area> peers) {
      if (subjects.isEmpty()) return List.of();
      var boxes = subjects.stream().map(SolveInputs::spatialBox).toList();
      return peers.stream()
          .filter(peer -> {
            var box = SolveInputs.spatialBox(peer.box());
            return boxes.stream().anyMatch(subject -> Boxes.overlaps(subject, box));
          })
          .toList();
    }

    /// Orders distinct queries by their canonical subject lists.
    @Override
    public int compareTo(Query other) {
      int common = Math.min(subjects.size(), other.subjects.size());
      for (int i = 0; i < common; i++) {
        int order = BOX_ORDER.compare(subjects.get(i), other.subjects.get(i));
        if (order != 0) return order;
      }
      return Integer.compare(subjects.size(), other.subjects.size());
    }

    /// The canonical boxes identify the parent of a view returned by a nearby question.
    public JsonArray encodedSubjects() {
      return new JsonArray(subjects.stream().<JsonValue>map(SolveInputs::encodeBox).toList());
    }
  }

  /// Rebuilds the full candidate set from the current binding so a peer absent from an earlier
  /// result can enter it.
  public boolean matches(EditorResult.SolvedBinding binding, String target) {
    var peers = SolveInputs.areas(binding, target, kinds);
    return queries.entrySet().stream()
        .allMatch(entry -> entry.getValue().equals(entry.getKey().select(peers)));
  }

  /// Writes the scope once and keeps distinct queries in canonical order.
  public static JsonArray encode(List<String> kinds, Map<Query, List<Area>> results) {
    var rows =
        results.entrySet().stream()
            .sorted(Map.Entry.comparingByKey())
            .<JsonValue>map(entry ->
                new JsonArray(
                    List.of(
                        entry.getKey().encodedSubjects(),
                        SolveInputs.encodeAreas(entry.getValue()))))
            .toList();
    return new JsonArray(List.of(SolveInputs.encodeKinds(kinds), new JsonArray(rows)));
  }

  /// Reads the scope and queries after the caller has consumed the observation's opening array.
  public static PeerAreaIntersections read(CanonicalStream input) throws NotCanonical {
    var kinds = SolveInputs.readKinds(input);
    var queries = new LinkedHashMap<Query, List<Area>>();
    SolveInputs.require(input, Token.START_ARRAY);
    @Nullable Query previous = null;
    for (Token row = input.next(); row != Token.END_ARRAY; row = input.next()) {
      if (row != Token.START_ARRAY) throw SolveInputs.invalid();
      var query = readQuery(input);
      if (previous != null && previous.compareTo(query) >= 0) throw SolveInputs.invalid();
      var matches = SolveInputs.readAreaRows(input, kinds);
      if (!query.select(matches).equals(matches)) throw SolveInputs.invalid();
      queries.put(query, matches);
      previous = query;
      SolveInputs.require(input, Token.END_ARRAY);
    }
    if (queries.isEmpty()) throw SolveInputs.invalid();
    SolveInputs.require(input, Token.END_ARRAY);
    return new PeerAreaIntersections(List.copyOf(kinds), queries);
  }

  /// A writer must have removed duplicates and sorted the subject before storing the query.
  private static Query readQuery(CanonicalStream input) throws NotCanonical {
    SolveInputs.require(input, Token.START_ARRAY);
    return canonical((JsonArray) input.value());
  }

  /// Saved boxes must already be sorted, distinct and in ascending corner order.
  static Query canonical(JsonArray raw) {
    var subjects = raw.elements().stream().map(SolveInputs::readBox).toList();
    var query = new Query(subjects);
    if (!subjects.equals(query.subjects())) throw SolveInputs.invalid();
    return query;
  }
}
