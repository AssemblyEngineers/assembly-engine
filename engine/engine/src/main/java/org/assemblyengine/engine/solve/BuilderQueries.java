package org.assemblyengine.engine.solve;

import java.util.ArrayList;
import java.util.Collection;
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
import java.util.function.BiPredicate;
import java.util.function.Function;
import org.assemblyengine.canonical.json.CanonicalStream;
import org.assemblyengine.canonical.json.CanonicalStream.NotCanonical;
import org.assemblyengine.canonical.json.CanonicalStream.Token;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonBoolean;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.space.Position;
import org.jspecify.annotations.Nullable;

/// The cells a solve asked the builders of, with the element it was told about each, as a saved
/// solve depends on them. What an element wrote can only stop being its own when the block, the
/// element's name or the design changes. The blocks are recorded as state reads, so replay judges
/// the answers by the design alone and reads no receipt and no index.
///
/// One instance serves one solve, and is not safe for use from several threads.
public final class BuilderQueries {
  private static final int ENTRY = 2;
  private static final int COORDINATES = 3;

  private final Design design;
  private final Map<String, Answer> byElement = new LinkedHashMap<>();
  private final SortedSet<Position> asked = new TreeSet<>();
  private final Map<Position, Answer> answers = new LinkedHashMap<>();

  /// The element that built a block, and whether a run solves it after the target.
  public record Answer(String element, boolean followsTarget) {}

  /// Starts the queries of one solve of the target.
  public BuilderQueries(EditorResult.SolvedBinding binding, String target) {
    this.design = Design.of(binding, target);
  }

  /// The names an answer may give: every extension element of the design but the target.
  public Set<String> candidates() {
    var candidates = new TreeSet<String>(CodePointOrder.INSTANCE);
    candidates.addAll(design.elements());
    candidates.remove(design.target());
    return candidates;
  }

  /// Answers for each position, with no entry where no element built the block. `writers` is asked
  /// only about the positions that no earlier call asked about, so that a position keeps its
  /// answer.
  ///
  /// @param writers gives the candidate that wrote the block at each position, if one did
  public SortedMap<Position, Answer> observe(
      Collection<Position> positions,
      Function<Collection<Position>, Map<Position, String>> writers) {
    var unasked = new TreeSet<Position>();
    for (Position at : positions) {
      if (!asked.contains(at)) unasked.add(at);
    }
    if (!unasked.isEmpty()) {
      writers
          .apply(unasked)
          .forEach(
              (at, element) -> answers.put(at, byElement.computeIfAbsent(element, design::answer)));
      asked.addAll(unasked);
    }

    var found = new TreeMap<Position, Answer>();
    for (Position at : positions) {
      Answer answer = answers.get(at);
      if (answer != null) found.put(at, answer);
    }
    return found;
  }

  /// Every position asked about with its answer, or empty when the solve asked about none.
  public Optional<JsonArray> observation() {
    if (asked.isEmpty()) return Optional.empty();
    var rows = new ArrayList<JsonValue>(asked.size());
    for (Position at : asked) {
      rows.add(row(at, answers.get(at)));
    }
    return Optional.of(new JsonArray(rows));
  }

  /// One entry of the observation: the position, and the answer or null.
  private static JsonValue row(Position at, @Nullable Answer answer) {
    var position =
        new JsonArray(
            List.of(new JsonInteger(at.x()), new JsonInteger(at.y()), new JsonInteger(at.z())));
    JsonValue told =
        answer == null
            ? JsonNull.NULL
            : new JsonArray(
                List.of(
                    new JsonString(answer.element()),
                    answer.followsTarget() ? JsonBoolean.TRUE : JsonBoolean.FALSE));
    return new JsonArray(List.of(position, told));
  }

  /// Reads recorded answers after the caller has consumed the observation's opening array, and
  /// gives the comparison of them with a binding and a target. A position nothing was answered for
  /// depends on its block alone.
  public static BiPredicate<EditorResult.SolvedBinding, String> read(CanonicalStream input)
      throws NotCanonical {
    var expected = new LinkedHashSet<Answer>();
    @Nullable Position previous = null;
    for (Token row = input.next(); row != Token.END_ARRAY; row = input.next()) {
      if (row != Token.START_ARRAY) throw SolveInputs.invalid();
      var entry = items(input.value(), ENTRY);
      var at = position(entry.getFirst());
      if (previous != null && previous.compareTo(at) >= 0) throw SolveInputs.invalid();
      previous = at;
      if (entry.getLast() != JsonNull.NULL) expected.add(answer(entry.getLast()));
    }
    if (previous == null) throw SolveInputs.invalid();
    return (binding, target) -> {
      if (expected.isEmpty()) return true;
      var design = Design.of(binding, target);
      return expected.stream()
          .allMatch(answer ->
              design.elements().contains(answer.element())
                  && design.follows(answer.element()) == answer.followsTarget());
    };
  }

  /// The cell a recorded position names.
  private static Position position(JsonValue value) {
    var coordinates = items(value, COORDINATES);
    return new Position(
        coordinate(coordinates.get(0)),
        coordinate(coordinates.get(1)),
        coordinate(coordinates.getLast()));
  }

  /// A recorded cell is one of the snapshot, whose coordinates are in the `int` range.
  private static int coordinate(JsonValue value) {
    return Math.toIntExact(((JsonInteger) value).value());
  }

  /// A recorded answer that is not null: an element's name and a boolean.
  private static Answer answer(JsonValue value) {
    var fields = items(value, ENTRY);
    var element = new Name(((JsonString) fields.getFirst()).value());
    var follows = (JsonBoolean) fields.getLast();
    return new Answer(element.text(), follows == JsonBoolean.TRUE);
  }

  private static List<JsonValue> items(JsonValue value, int size) {
    var items = ((JsonArray) value).elements();
    if (items.size() != size) throw SolveInputs.invalid();
    return items;
  }

  /// The extension elements of a design and the references among them.
  private record Design(Set<String> elements, StaleOrder references, String target) {
    /// Elements of the kernel build no block that an answer names.
    private static Design of(EditorResult.SolvedBinding binding, String target) {
      var elements = new TreeSet<String>(CodePointOrder.INSTANCE);
      for (var element : binding.elements()) {
        if (!element.component().equals("kernel")) elements.add(element.name());
      }
      return new Design(elements, StaleOrder.of(binding.elements(), binding.metadata()), target);
    }

    private boolean follows(String element) {
      return references.reaches(element, target);
    }

    private Answer answer(String element) {
      return new Answer(element, follows(element));
    }
  }
}
