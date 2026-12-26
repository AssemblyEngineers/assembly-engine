package org.assemblyengine.engine.solve;

import java.util.ArrayList;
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

/// The cells a solve asked the builders of, with what it was told about each, as a saved solve
/// depends on them. A block that looks the same can stop being an element's own, when its ownership
/// ends and somebody puts it back, so a compile that has the store at hand asks again about each
/// cell that named an element.
///
/// One instance serves one solve, and is not safe for use from several threads.
public final class BuilderQueries {
  private static final int ENTRY = 2;
  private static final int COORDINATES = 3;

  private final Design design;
  private final Map<String, Answer> byElement = new LinkedHashMap<>();
  private final SortedSet<Position> asked = new TreeSet<>();
  private final Map<Position, Answer> answers = new LinkedHashMap<>();
  private final Set<Position> unjudged = new LinkedHashSet<>();

  /// The element that built a block, and whether a run solves it after the target.
  public record Answer(String element, boolean followsTarget) {}

  /// What a saved solve was told of the cells it asked about. A cell that is in neither was told
  /// that no element built its block.
  ///
  /// @param named the answer of each cell that named an element
  /// @param unjudged the cells asked while the store could not be judged
  public record Saved(SortedMap<Position, Answer> named, SortedSet<Position> unjudged) {
    /// Copies the cells.
    public Saved {
      named = Collections.unmodifiableSortedMap(new TreeMap<>(named));
      unjudged = Collections.unmodifiableSortedSet(new TreeSet<>(unjudged));
    }

    /// The cells whose answer depends on the store.
    public Set<Position> asked() {
      var cells = new TreeSet<Position>(unjudged);
      cells.addAll(named.keySet());
      return cells;
    }

    /// Whether each named element is still an extension element of the design, and follows the
    /// target or does not, as it did.
    public boolean designMatches(EditorResult.SolvedBinding binding, String target) {
      if (named.isEmpty()) return true;
      var design = Design.of(binding, target);
      return new LinkedHashSet<>(named.values())
          .stream()
              .allMatch(answer ->
                  design.elements().contains(answer.element())
                      && design.follows(answer.element()) == answer.followsTarget());
    }

    /// Whether the store still says what the solve was told. A solve that was told less than it
    /// might have been does not, once its cells can be judged, and a name that nothing can confirm
    /// does not either.
    ///
    /// @param writers gives the element that wrote the block at each position, or empty when the
    ///   store cannot be judged
    public boolean storeMatches(
        Function<Collection<Position>, Optional<Map<Position, String>>> writers) {
      if (!unjudged.isEmpty() && writers.apply(unjudged).isPresent()) return false;
      if (named.isEmpty()) return true;
      Optional<Map<Position, String>> now = writers.apply(named.keySet());
      return now.isPresent()
          && named.entrySet().stream()
              .allMatch(entry ->
                  entry.getValue().element().equals(now.orElseThrow().get(entry.getKey())));
    }
  }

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

  /// The extension elements of a design. Elements of the kernel build no block that an answer
  /// names.
  public static Set<String> extensionElements(EditorResult.SolvedBinding binding) {
    var elements = new TreeSet<String>(CodePointOrder.INSTANCE);
    for (var element : binding.elements()) {
      if (!element.component().equals("kernel")) elements.add(element.name());
    }
    return elements;
  }

  /// Answers for each position, with no entry where no element built the block. `writers` is asked
  /// only about the positions that no earlier call asked about, so that a position keeps its
  /// answer.
  ///
  /// @param writers gives the candidate that wrote the block at each position, if one did, or empty
  ///   when the store cannot be judged
  public SortedMap<Position, Answer> observe(
      Collection<Position> positions,
      Function<Collection<Position>, Optional<Map<Position, String>>> writers) {
    var unasked = new TreeSet<Position>();
    for (Position at : positions) {
      if (!asked.contains(at)) unasked.add(at);
    }
    if (!unasked.isEmpty()) {
      Optional<Map<Position, String>> written = writers.apply(unasked);
      if (written.isEmpty()) unjudged.addAll(unasked);
      written
          .orElse(Map.of())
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

  /// Every position asked about with what was said of it, or empty when the solve asked about none.
  public Optional<JsonArray> observation() {
    if (asked.isEmpty()) return Optional.empty();
    var rows = new ArrayList<JsonValue>(asked.size());
    for (Position at : asked) {
      rows.add(row(at, unjudged.contains(at) ? JsonBoolean.FALSE : told(answers.get(at))));
    }
    return Optional.of(new JsonArray(rows));
  }

  /// One entry of the observation: the position, and what was said of it.
  private static JsonValue row(Position at, JsonValue told) {
    var position =
        new JsonArray(
            List.of(new JsonInteger(at.x()), new JsonInteger(at.y()), new JsonInteger(at.z())));
    return new JsonArray(List.of(position, told));
  }

  /// The element's name and whether it follows, or null where no element built the block.
  private static JsonValue told(@Nullable Answer answer) {
    if (answer == null) return JsonNull.NULL;
    return new JsonArray(
        List.of(
            new JsonString(answer.element()),
            answer.followsTarget() ? JsonBoolean.TRUE : JsonBoolean.FALSE));
  }

  /// Reads recorded answers after the caller has consumed the observation's opening array.
  public static Saved read(CanonicalStream input) throws NotCanonical {
    var named = new TreeMap<Position, Answer>();
    var unjudged = new TreeSet<Position>();
    @Nullable Position previous = null;
    for (Token row = input.next(); row != Token.END_ARRAY; row = input.next()) {
      if (row != Token.START_ARRAY) throw SolveInputs.invalid();
      var entry = items(input.value(), ENTRY);
      var at = position(entry.getFirst());
      if (previous != null && previous.compareTo(at) >= 0) throw SolveInputs.invalid();
      previous = at;
      var told = entry.getLast();
      if (told == JsonBoolean.FALSE) {
        unjudged.add(at);
      } else if (told != JsonNull.NULL) {
        named.put(at, answer(told));
      }
    }
    if (previous == null) throw SolveInputs.invalid();
    return new Saved(named, unjudged);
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

  /// A recorded answer that names an element: its name and a boolean.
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
    private static Design of(EditorResult.SolvedBinding binding, String target) {
      var references = StaleOrder.of(binding.elements(), binding.metadata());
      return new Design(extensionElements(binding), references, target);
    }

    private boolean follows(String element) {
      return references.reaches(element, target);
    }

    private Answer answer(String element) {
      return new Answer(element, follows(element));
    }
  }
}
