package org.assemblyengine.engine.solve;

import java.nio.ByteBuffer;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Predicate;
import org.assemblyengine.canonical.json.CanonicalStream;
import org.assemblyengine.canonical.json.CanonicalStream.NotCanonical;
import org.assemblyengine.canonical.json.CanonicalStream.Token;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.solve.CapturedSolverInputs.Cell;
import org.assemblyengine.engine.solve.CapturedSolverInputs.PhysicalCheck;
import org.assemblyengine.engine.solve.CapturedWorld.State;

/// The edits a solve checked and the results it saw, independent of unrelated snapshot cells.
public final class StrandedQueries {
  private static final Comparator<Cell> CELL_ORDER =
      Comparator.comparingLong(Cell::y).thenComparingLong(Cell::z).thenComparingLong(Cell::x);
  private static final int COORDINATES = 3;
  private static final int PAIR = 2;
  private final Map<JsonArray, Fingerprint> observed = new LinkedHashMap<>();

  /// Starts a set of observations scoped to one solve.
  public StrandedQueries() {}

  /// Coalesces duplicates and overlap so equivalent simultaneous edits have one observation.
  private record Query(List<Cell> clears, Map<Cell, State> replacements) {
    /// A replacement wins at an overlapping cell. An empty edit still runs because an absent
    /// snapshot can refuse it.
    private Query {
      var ordered = new TreeMap<Cell, State>(CELL_ORDER);
      // Map.copyOf probes linearly, and the hashes of neighboring cells run together, so copying a
      // large edit that way takes time that grows with the square of its size.
      replacements.forEach((cell, state) ->
          ordered.put(Objects.requireNonNull(cell), Objects.requireNonNull(state)));
      replacements = Collections.unmodifiableMap(ordered);
      var removed = new TreeSet<Cell>(CELL_ORDER);
      removed.addAll(List.copyOf(clears));
      removed.removeAll(ordered.keySet());
      clears = List.copyOf(removed);
    }

    /// Orders only edited cells, so the request can be reconstructed without the old capture.
    private JsonArray encode() {
      var removed =
          new JsonArray(clears.stream().<JsonValue>map(StrandedQueries::position).toList());
      var states =
          new JsonArray(
              replacements.entrySet().stream()
                  .<JsonValue>map(entry ->
                      new JsonArray(
                          List.of(position(entry.getKey()), SolveInputs.state(entry.getValue()))))
                  .toList());
      return new JsonArray(List.of(removed, states));
    }

    private List<Cell> run(PhysicalCheck check) {
      return check.stranded(clears, replacements);
    }
  }

  /// Keeps a refusal as well as a returned list, since a solver may use a caught refusal.
  public List<Cell> observe(PhysicalCheck check, List<Cell> clears, Map<Cell, State> replacements) {
    var query = new Query(clears, replacements);
    var encoded = query.encode();
    List<Cell> result;
    try {
      result = query.run(check);
    } catch (IllegalArgumentException | IllegalStateException refusal) {
      remember(encoded, refusalFingerprint(refusal));
      throw refusal;
    }
    remember(encoded, resultFingerprint(result));
    return result;
  }

  private synchronized void remember(JsonArray query, Fingerprint result) {
    observed.putIfAbsent(query, result);
  }

  /// The request contains only edited cells. A fixed-size digest covers the entire ordered result
  /// without retaining all affected cells in the solved file.
  public synchronized Optional<JsonArray> observation() {
    if (observed.isEmpty()) return Optional.empty();
    var ordered = new TreeMap<String, JsonValue>(CodePointOrder.INSTANCE);
    observed.forEach((query, result) ->
        ordered.put(
            Fingerprint.of(query).text(),
            new JsonArray(List.of(query, new JsonString(result.text())))));
    return Optional.of(new JsonArray(List.copyOf(ordered.values())));
  }

  /// Checks the complete observation before returning an operation that can access the snapshot.
  public static Predicate<PhysicalCheck> read(CanonicalStream input) throws NotCanonical {
    var expected = new ArrayList<Observation>();
    String previous = "";
    for (Token row = input.next(); row != Token.END_ARRAY; row = input.next()) {
      if (row != Token.START_ARRAY) throw SolveInputs.invalid();
      var entry = pair(input.value());
      var request = (JsonArray) entry.getFirst();
      String key = Fingerprint.of(request).text();
      if (CodePointOrder.INSTANCE.compare(previous, key) >= 0) throw SolveInputs.invalid();
      expected.add(new Observation(readQuery(request), new Fingerprint(text(entry.getLast()))));
      previous = key;
    }
    if (expected.isEmpty()) throw SolveInputs.invalid();
    return check -> expected.stream().allMatch(observation -> observation.matches(check));
  }

  /// The query and the expected result or refusal in a validated solved context.
  private record Observation(Query query, Fingerprint result) {
    /// Replays against the current physical inputs only after the context has been checked.
    private boolean matches(PhysicalCheck check) {
      try {
        return result.equals(resultFingerprint(query.run(check)));
      } catch (IllegalArgumentException | IllegalStateException refusal) {
        return result.equals(refusalFingerprint(refusal));
      }
    }
  }

  /// Rejects duplicate or overlapping edits even though the API accepts equivalent spellings.
  private static Query readQuery(JsonArray value) {
    var fields = pair(value);
    var removed =
        ((JsonArray) fields.getFirst()).elements().stream().map(StrandedQueries::cell).toList();
    var replacements = new LinkedHashMap<Cell, State>();
    for (var row : ((JsonArray) fields.getLast()).elements()) {
      var replacement = pair(row);
      if (replacements.putIfAbsent(cell(replacement.getFirst()), state(replacement.getLast()))
          != null) throw SolveInputs.invalid();
    }
    var query = new Query(removed, replacements);
    if (!removed.equals(query.clears())
        || !List.copyOf(replacements.keySet()).equals(List.copyOf(query.replacements().keySet()))) {
      throw SolveInputs.invalid();
    }
    return query;
  }

  /// Leaves registry validation to replay since the stored values came from a different capture.
  private static State state(JsonValue value) {
    var fields = pair(value);
    var properties = new LinkedHashMap<String, String>();
    ((JsonObject) fields.getLast())
        .members()
        .forEach((key, property) -> properties.put(key, text(property)));
    return new State(text(fields.getFirst()), properties);
  }

  private static JsonArray position(Cell cell) {
    return new JsonArray(
        List.of(new JsonInteger(cell.x()), new JsonInteger(cell.y()), new JsonInteger(cell.z())));
  }

  /// Keeps long coordinates, including positions outside a capture that produced a refusal.
  private static Cell cell(JsonValue value) {
    var coordinates = ((JsonArray) value).elements();
    if (coordinates.size() != COORDINATES) throw SolveInputs.invalid();
    return new Cell(
        axis(coordinates.get(0)), axis(coordinates.get(1)), axis(coordinates.getLast()));
  }

  private static long axis(JsonValue value) {
    return ((JsonInteger) value).value();
  }

  private static String text(JsonValue value) {
    return ((JsonString) value).value();
  }

  private static List<JsonValue> pair(JsonValue value) {
    var fields = ((JsonArray) value).elements();
    if (fields.size() != PAIR) throw SolveInputs.invalid();
    return fields;
  }

  /// Fixed-width coordinates keep hashing linear and avoid building a second list of result cells.
  private static Fingerprint resultFingerprint(List<Cell> result) {
    var hash = sha256();
    hash.update((byte) 0);
    var bytes = ByteBuffer.allocate(COORDINATES * Long.BYTES);
    for (Cell cell : result) {
      bytes.clear();
      bytes.putLong(cell.x()).putLong(cell.y()).putLong(cell.z());
      hash.update(bytes.array());
    }
    return new Fingerprint("sha256:" + HexFormat.of().formatHex(hash.digest()));
  }

  /// Obtains the standard digest without allocating an intermediate byte stream.
  private static MessageDigest sha256() {
    try {
      return MessageDigest.getInstance("SHA-256");
    } catch (NoSuchAlgorithmException missing) {
      throw new IllegalStateException("every Java platform provides SHA-256", missing);
    }
  }

  /// Only the check's public argument or state refusals are outcomes. Kernel faults propagate.
  private static Fingerprint refusalFingerprint(RuntimeException refusal) {
    Class<?> type = refusal.getClass();
    if (type != IllegalArgumentException.class && type != IllegalStateException.class)
      throw refusal;
    return Fingerprint.of(
        new JsonArray(
            List.of(
                new JsonString(type.getName()),
                new JsonString(Objects.toString(refusal.getMessage(), "")))));
  }
}
