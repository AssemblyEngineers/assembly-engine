package org.assemblyengine.engine.solve;

import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.SortedMap;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Function;
import org.assemblyengine.canonical.json.CanonicalStream;
import org.assemblyengine.canonical.json.CanonicalStream.NotCanonical;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonBoolean;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.sync.protocol.Content.Plain;
import org.jspecify.annotations.Nullable;

/// The cells a solve asked the first block of, with what it was told about each, as a saved solve
/// depends on them. A block can leave its run while it looks the same, when a rollback or an
/// accepted drift removes the records, so a compile that has the store at hand asks again about
/// each cell that had an answer.
///
/// One instance serves one solve, and is not safe for use from several threads.
public final class FirstBlockQueries {
  private static final int STATE = 2;

  private final Set<Position> judged = new LinkedHashSet<>();
  private final Map<Position, BlockState> first = new LinkedHashMap<>();
  private final Set<Position> unjudged = new LinkedHashSet<>();
  private final SortedSet<Position> asked = new TreeSet<>();

  /// What a saved solve was told of the cells it asked about. A cell that is in neither was told of
  /// no first block.
  ///
  /// @param first the answer of each cell that had one
  /// @param unjudged the cells asked while the store could not be judged
  public record Saved(SortedMap<Position, BlockState> first, SortedSet<Position> unjudged) {
    /// Copies the cells.
    public Saved {
      first = Collections.unmodifiableSortedMap(new TreeMap<>(first));
      unjudged = Collections.unmodifiableSortedSet(new TreeSet<>(unjudged));
    }

    /// The cells whose answer depends on the store.
    public Set<Position> asked() {
      var cells = new TreeSet<Position>(unjudged);
      cells.addAll(first.keySet());
      return cells;
    }

    /// Whether the store still says what the solve was told. A solve that was told less than it
    /// might have been does not, once one of those cells can be judged, and neither does one whose
    /// answers nothing can confirm.
    ///
    /// @param judge gives the first block of each position, or empty when the store cannot be
    ///   judged
    /// @param still says whether each cell still has the block it was said to have, or empty when
    ///   the store cannot be judged
    public boolean storeMatches(
        Function<Collection<Position>, Optional<Map<Position, BlockState>>> judge,
        Function<Map<Position, BlockState>, Optional<Boolean>> still) {
      if (unjudged.stream().anyMatch(at -> judge.apply(List.of(at)).isPresent())) return false;
      return first.isEmpty() || still.apply(first).orElse(false);
    }
  }

  /// Starts the queries of one solve.
  public FirstBlockQueries() {}

  /// The first block of each position that has one.
  ///
  /// @param store gives the first block of each position, or empty when the store cannot be judged.
  ///   It is asked only about the positions that no earlier question asked about.
  public SortedMap<Position, BlockState> observe(
      Collection<Position> positions,
      Function<Collection<Position>, Optional<Map<Position, BlockState>>> store) {
    BuilderQueries.judge(positions, store, judged, first, unjudged);
    asked.addAll(positions);

    var found = new TreeMap<Position, BlockState>();
    for (Position at : positions) {
      BlockState state = first.get(at);
      if (state != null) found.put(at, state);
    }
    return found;
  }

  /// Every position asked about, with what was said of it, or empty when the solve asked about
  /// none.
  public Optional<JsonArray> observation() {
    return BuilderQueries.observation(asked, unjudged, at -> told(first.get(at)));
  }

  /// Include even the empty answers that ordinary replay can leave out of its store check.
  ///
  /// @param writers the answers to the writer questions, if any
  public JsonObject review(JsonObject writers) {
    var answers = new LinkedHashMap<>(writers.members());
    observation().ifPresent(value -> answers.put("firstBlocks", value));
    return new JsonObject(answers);
  }

  private static JsonValue told(@Nullable BlockState state) {
    return state == null
        ? JsonNull.NULL
        : SolveInputs.state(new CapturedWorld.State(state.block(), state.properties()));
  }

  /// Reads recorded first blocks after the caller has consumed the observation's opening array.
  public static Saved read(CanonicalStream input) throws NotCanonical {
    var first = new TreeMap<Position, BlockState>();
    var unjudged = new TreeSet<Position>();
    BuilderQueries.rows(
        input,
        (at, told) -> {
          if (told == JsonBoolean.FALSE) {
            unjudged.add(at);
          } else if (told != JsonNull.NULL) {
            first.put(at, state(told));
          }
        });
    return new Saved(first, unjudged);
  }

  /// A recorded block state: its block and its properties, checked as the protocol checks them.
  private static BlockState state(JsonValue value) {
    var fields = BuilderQueries.items(value, STATE);
    var properties = new LinkedHashMap<String, String>();
    ((JsonObject) fields.getLast())
        .members()
        .forEach((name, set) -> properties.put(name, ((JsonString) set).value()));
    var checked = new Plain(((JsonString) fields.getFirst()).value(), properties);
    return new BlockState(checked.block(), checked.properties());
  }
}
