package org.assemblyengine.engine.solve;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonBoolean;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.command.ResourceLocation;
import org.assemblyengine.engine.schema.PositionJson;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Position;
import org.jspecify.annotations.Nullable;

/// The original states one solve observed. The prefix binds the review to the exact store, while
/// planning can accept a longer history if it still establishes the same origins.
public final class OriginalBlocks {
  private static final Pattern ID = Pattern.compile("r-[0-9]{12}");
  private final History history;
  private final Map<Position, Answer> rows = new TreeMap<>();

  /// The visible receipt and acceptance boundaries and their joint fingerprint.
  public record Prefix(int receipts, int acceptances, Fingerprint fingerprint) {
    /// The saved boundary counts precede the fingerprint.
    private JsonArray json() {
      return new JsonArray(
          List.of(
              new JsonInteger(receipts),
              new JsonInteger(acceptances),
              new JsonString(fingerprint.text())));
    }

    /// Counts must be representable by the checked store's lists.
    private static Prefix read(JsonValue value) {
      var fields = BuilderQueries.items(value, 3);
      int receipts = Math.toIntExact(((JsonInteger) fields.getFirst()).value());
      int acceptances = Math.toIntExact(((JsonInteger) fields.get(1)).value());
      if (receipts < 0 || acceptances < 0) throw SolveInputs.invalid();
      var fingerprint =
          Fingerprint.parse(((JsonString) fields.getLast()).value())
              .orElseThrow(SolveInputs::invalid);
      return new Prefix(receipts, acceptances, fingerprint);
    }
  }

  /// A known origin or an explicit unknown.
  public sealed interface Answer permits Origin, Unknown {}

  /// No plain original could be proved.
  public enum Unknown implements Answer {
    INSTANCE
  }

  /// A plain state with its first surviving write, or with no receipt for an untouched cell.
  public record Origin(Optional<String> receipt, BlockState state) implements Answer {
    private JsonArray row(Position at) {
      JsonValue source = receipt.<JsonValue>map(JsonString::new).orElse(JsonNull.NULL);
      var plain = new CapturedWorld.State(state.block(), state.properties());
      return new JsonArray(List.of(PositionJson.write(at), source, SolveInputs.state(plain)));
    }
  }

  /// One checked projection shared by all questions of a capture.
  public interface History {
    /// Dimension of the site.
    String dimension();

    /// Current evidence, empty when coverage cannot be established.
    Optional<Prefix> prefix();

    /// Whether the given receipt and acceptance prefixes are still visible.
    boolean contains(Prefix prefix);

    /// The effective state now, if known.
    Answer answer(Position at);

    /// Whether the claimed origin was established at the saved receipt boundary.
    boolean established(int receipts, Position at, Origin saved);
  }

  /// Begins recording a solve's questions.
  public OriginalBlocks(History history) {
    this.history = history;
  }

  /// Returns the distinct known answers, retaining unknowns for review and replay.
  public Map<Position, BlockState> observe(List<Position> positions) {
    var found = new TreeMap<Position, BlockState>();
    for (Position at : positions) {
      if (rows.computeIfAbsent(at, history::answer) instanceof Origin origin) {
        found.put(at, origin.state());
      }
    }
    return Collections.unmodifiableMap(found);
  }

  /// The exact member recorded in both the proposal and its solved context.
  public JsonObject observation() {
    var recorded = new ArrayList<JsonValue>(rows.size());
    rows.forEach((at, answer) ->
        recorded.add(
            answer instanceof Origin origin
                ? origin.row(at)
                : new JsonArray(List.of(PositionJson.write(at), JsonBoolean.FALSE))));
    return new JsonObject(
        Map.of(
            "dimension", new JsonString(history.dimension()),
            "prefix", history.prefix().<JsonValue>map(Prefix::json).orElse(JsonNull.NULL),
            "rows", new JsonArray(recorded)));
  }

  /// The original states a solved member depends on.
  public record Saved(String dimension, Optional<Prefix> prefix, Map<Position, Answer> rows) {
    /// Keeps the answers independent of the decoded input.
    public Saved {
      rows = Map.copyOf(rows);
    }

    /// Replay the original alone. A clean undo can restore a baseline, but a different surviving
    /// first write cannot stand in for the one we recorded.
    public boolean matches(History history) {
      if (!dimension.equals(history.dimension())) return false;
      boolean checked = prefix.filter(history::contains).isPresent();
      for (var row : rows.entrySet()) {
        var current = history.answer(row.getKey());
        if (!(row.getValue() instanceof Origin origin)) {
          if (current != Unknown.INSTANCE) return false;
          continue;
        }
        if (!checked
            || !history.established(prefix.orElseThrow().receipts(), row.getKey(), origin)
            || !(current instanceof Origin now)
            || !origin.state().equals(now.state())) return false;
        if (origin.receipt().isPresent()
            && now.receipt().isPresent()
            && !origin.receipt().equals(now.receipt())) return false;
      }
      return true;
    }
  }

  /// Rejects incomplete, unordered and inconsistent evidence before a store can be consulted.
  public static Saved read(JsonObject value) {
    var fields = value.members();
    if (!fields.keySet().equals(Set.of("dimension", "prefix", "rows"))) throw SolveInputs.invalid();
    String dimension = ((JsonString) Objects.requireNonNull(fields.get("dimension"))).value();
    if (!ResourceLocation.isValid(dimension)) throw SolveInputs.invalid();
    var raw = Objects.requireNonNull(fields.get("prefix"));
    var prefix = raw == JsonNull.NULL ? Optional.<Prefix>empty() : Optional.of(Prefix.read(raw));
    var rows = new TreeMap<Position, Answer>();
    for (JsonValue row : ((JsonArray) Objects.requireNonNull(fields.get("rows"))).elements()) {
      var items = ((JsonArray) row).elements();
      var at = BuilderQueries.position(items.getFirst());
      if (!rows.isEmpty() && rows.lastKey().compareTo(at) >= 0) throw SolveInputs.invalid();
      rows.put(at, readOrigin(items, prefix.orElse(null)));
    }
    if (rows.isEmpty()) throw SolveInputs.invalid();
    return new Saved(dimension, prefix, rows);
  }

  /// A historical row must name a positive receipt within the recorded prefix.
  private static Answer readOrigin(List<JsonValue> items, @Nullable Prefix prefix) {
    if (items.size() == 2 && items.getLast() == JsonBoolean.FALSE) return Unknown.INSTANCE;
    if (items.size() != 3 || prefix == null) throw SolveInputs.invalid();
    var source = items.get(1);
    Optional<String> id = Optional.empty();
    if (source != JsonNull.NULL) {
      String receipt = ((JsonString) source).value();
      if (!ID.matcher(receipt).matches()) throw SolveInputs.invalid();
      long number = Long.parseLong(receipt.substring(2));
      if (number == 0 || number > prefix.receipts()) throw SolveInputs.invalid();
      id = Optional.of(receipt);
    }
    return new Origin(id, FirstBlockQueries.state(items.getLast()));
  }

  /// Recompute the full member before accepting an edit, including its boundary and unknowns.
  static JsonObject review(JsonObject evidence, History history) {
    var saved = read(evidence);
    var current = new OriginalBlocks(history);
    current.observe(List.copyOf(saved.rows().keySet()));
    return current.observation();
  }
}
