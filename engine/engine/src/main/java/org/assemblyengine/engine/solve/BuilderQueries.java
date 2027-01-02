package org.assemblyengine.engine.solve;

import java.nio.file.Path;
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
import java.util.function.BiConsumer;
import java.util.function.Function;
import java.util.function.Supplier;
import org.assemblyengine.canonical.json.CanonicalStream;
import org.assemblyengine.canonical.json.CanonicalStream.NotCanonical;
import org.assemblyengine.canonical.json.CanonicalStream.Token;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonBoolean;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.layout.WorldView;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.space.Position;
import org.jspecify.annotations.Nullable;

/// The cells a solve asked who wrote, with what it was told about each, as a saved solve depends on
/// them. It asks which other element built a block, or which blocks its own target wrote, and both
/// questions rest on one judgment. A block that looks the same can stop being an element's own,
/// when its ownership ends and somebody puts it back, so a compile that has the store at hand asks
/// again about each cell whose answer said that an element wrote it.
///
/// One instance serves one solve, and is not safe for use from several threads.
public final class BuilderQueries {
  private static final int ENTRY = 2;
  private static final int COORDINATES = 3;

  private final Design design;
  private final Map<String, Answer> byElement = new LinkedHashMap<>();

  /// The cells the store has been asked about, so that a cell keeps its answer for either question.
  private final Set<Position> judged = new LinkedHashSet<>();

  private final Map<Position, String> wrote = new LinkedHashMap<>();
  private final Set<Position> unjudged = new LinkedHashSet<>();
  private final SortedSet<Position> askedBuilders = new TreeSet<>();
  private final SortedSet<Position> askedOwn = new TreeSet<>();

  /// The element that built a block, and whether a run solves it after the target.
  public record Answer(String element, boolean followsTarget) {}

  /// What a saved solve was told of the cells it asked about. A cell that is in none of the three
  /// was told that no element it asked about wrote its block.
  ///
  /// @param named the answer of each cell that named another element
  /// @param own the cells whose block the target wrote
  /// @param unjudged the cells asked while the store could not be judged
  public record Saved(
      SortedMap<Position, Answer> named, SortedSet<Position> own, SortedSet<Position> unjudged) {
    /// Copies the cells.
    public Saved {
      named = Collections.unmodifiableSortedMap(new TreeMap<>(named));
      own = Collections.unmodifiableSortedSet(new TreeSet<>(own));
      unjudged = Collections.unmodifiableSortedSet(new TreeSet<>(unjudged));
    }

    /// What was told to the questions of both.
    public Saved and(Saved other) {
      var allNamed = new TreeMap<Position, Answer>(named);
      allNamed.putAll(other.named);
      var allOwn = new TreeSet<Position>(own);
      allOwn.addAll(other.own);
      var allUnjudged = new TreeSet<Position>(unjudged);
      allUnjudged.addAll(other.unjudged);
      return new Saved(allNamed, allOwn, allUnjudged);
    }

    /// The cells whose answer depends on the store.
    public Set<Position> asked() {
      var cells = new TreeSet<Position>(unjudged);
      cells.addAll(written());
      return cells;
    }

    /// The cells whose answer said that an element wrote the block.
    private Set<Position> written() {
      var cells = new TreeSet<Position>(own);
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
    /// might have been does not, once one of those cells can be judged, and neither does one whose
    /// answers nothing can confirm.
    ///
    /// @param target the element the solve is for
    /// @param writers gives the element that wrote the block at each position, or empty when the
    ///   store cannot be judged
    public boolean storeMatches(
        String target, Function<Collection<Position>, Optional<Map<Position, String>>> writers) {
      if (unjudged.stream().anyMatch(at -> writers.apply(List.of(at)).isPresent())) return false;
      Set<Position> written = written();
      if (written.isEmpty()) return true;
      Optional<Map<Position, String>> now = writers.apply(written);
      return now.isPresent()
          && own.stream().allMatch(at -> target.equals(now.orElseThrow().get(at)))
          && named.entrySet().stream()
              .allMatch(entry ->
                  entry.getValue().element().equals(now.orElseThrow().get(entry.getKey())));
    }
  }

  /// Starts the queries of one solve of the target.
  public BuilderQueries(EditorResult.SolvedBinding binding, String target) {
    this.design = Design.of(binding, target);
  }

  /// The extension elements of a design, which the store is asked about. Elements of the kernel
  /// build no block that an answer counts.
  public static Set<String> extensionElements(EditorResult.SolvedBinding binding) {
    var elements = new TreeSet<String>(CodePointOrder.INSTANCE);
    for (var element : binding.elements()) {
      if (!element.component().equals("kernel")) elements.add(element.name());
    }
    return elements;
  }

  /// Answers for each position, with no entry where no element but the target built the block.
  ///
  /// @param writers gives the extension element that wrote the block at each position, if one did,
  ///   or empty when the store cannot be judged. It is asked only about the positions that no
  ///   earlier question asked about.
  public SortedMap<Position, Answer> observe(
      Collection<Position> positions,
      Function<Collection<Position>, Optional<Map<Position, String>>> writers) {
    judge(positions, writers, judged, wrote, unjudged);
    askedBuilders.addAll(positions);

    var found = new TreeMap<Position, Answer>();
    for (Position at : positions) {
      Answer answer = otherBuilder(at);
      if (answer != null) found.put(at, answer);
    }
    return found;
  }

  /// The positions whose block the target wrote, judged as [#observe] judges another element's.
  ///
  /// @param writers as for [#observe]
  public SortedSet<Position> observeOwn(
      Collection<Position> positions,
      Function<Collection<Position>, Optional<Map<Position, String>>> writers) {
    judge(positions, writers, judged, wrote, unjudged);
    askedOwn.addAll(positions);

    var found = new TreeSet<Position>();
    for (Position at : positions) {
      if (ownWrite(at)) found.add(at);
    }
    return found;
  }

  /// Asks the store about the positions that no earlier question asked about, keeping what it says
  /// of them in `told` and those it cannot judge in `unjudged`.
  static <T> void judge(
      Collection<Position> positions,
      Function<Collection<Position>, Optional<Map<Position, T>>> store,
      Set<Position> judged,
      Map<Position, T> told,
      Set<Position> unjudged) {
    var unasked = new TreeSet<Position>();
    for (Position at : positions) {
      if (!judged.contains(at)) unasked.add(at);
    }
    if (unasked.isEmpty()) return;

    Optional<Map<Position, T>> together = store.apply(unasked);
    if (together.isPresent()) {
      told.putAll(together.orElseThrow());
    } else {
      // A file of one cell's history that cannot be read fails the question about every cell asked
      // with it, so each is asked by itself.
      for (Position at : unasked) {
        store.apply(List.of(at)).ifPresentOrElse(told::putAll, () -> unjudged.add(at));
      }
    }
    judged.addAll(unasked);
  }

  private @Nullable Answer otherBuilder(Position at) {
    String element = wrote.get(at);
    if (element == null || element.equals(design.target())) return null;
    return byElement.computeIfAbsent(element, design::answer);
  }

  private boolean ownWrite(Position at) {
    return design.target().equals(wrote.get(at));
  }

  /// Every position asked about which other element built its block, with what was said of it, or
  /// empty when the solve asked about none.
  public Optional<JsonArray> observation() {
    return observation(askedBuilders, unjudged, at -> told(otherBuilder(at)));
  }

  /// The same for the positions asked about the target's own blocks.
  public Optional<JsonArray> ownObservation() {
    return observation(askedOwn, unjudged, at -> ownWrite(at) ? JsonBoolean.TRUE : JsonNull.NULL);
  }

  /// Both kinds of question, including cells that returned no owner. A saved solution need not
  /// depend on the absence of a writer, but a guarded offer must still have the original answers.
  public JsonObject review() {
    var answers = new LinkedHashMap<String, JsonValue>();
    observation().ifPresent(value -> answers.put("builders", value));
    ownObservation().ifPresent(value -> answers.put("ownBlocks", value));
    return new JsonObject(answers);
  }

  /// Replay the ownership questions immediately before the edit. As during the solve, the two
  /// writer questions share one judgment, and the first-block question uses the same store.
  ///
  /// @param site the current site's receipts and ownership index
  /// @param binding the pre-edit design, including all earlier proposals
  /// @param target the element the job solved
  /// @param evidence the recorded questions and answers
  /// @throws IllegalArgumentException if any answer changed
  public static void verify(
      Path site,
      CapturedWorld world,
      EditorResult.SolvedBinding binding,
      String target,
      JsonObject evidence,
      Supplier<String> dimension) {
    var cells =
        world
            .builtCells(site, extensionElements(binding))
            .orElseGet(CapturedWorld.BuiltCells::none);
    verify(
        cells,
        binding,
        target,
        target,
        evidence,
        () -> world.originalHistory(site, dimension.get()));
  }

  /// Replay against the original history and index selected by this world.
  public static void verify(
      WorldView layout,
      CapturedWorld world,
      EditorResult.SolvedBinding binding,
      String target,
      JsonObject evidence,
      Supplier<String> dimension) {
    var cells =
        world
            .builtCells(layout, extensionElements(binding))
            .orElseGet(CapturedWorld.BuiltCells::none);
    verify(
        cells,
        binding,
        target,
        layout.scope().qualify(target),
        evidence,
        () -> world.originalHistory(layout, dimension.get()));
  }

  /// The original history is read only when the captured solver asked about it.
  private static void verify(
      CapturedWorld.BuiltCells cells,
      EditorResult.SolvedBinding binding,
      String target,
      String identity,
      JsonObject evidence,
      Supplier<OriginalBlocks.History> history) {
    var current = new BuilderQueries(binding, target);
    current.observe(positions(evidence, "builders"), cells::writers);
    current.observeOwn(positions(evidence, "ownBlocks"), cells::writers);
    var first = new FirstBlockQueries();
    first.observe(positions(evidence, "firstBlocks"), cells::firstBlocks);
    var replay = first.review(current.review());
    if (evidence.members().containsKey(WholeOwnership.KEY)) {
      var answers = new LinkedHashMap<>(replay.members());
      answers.put(WholeOwnership.KEY, cells.whole(target, identity).saved().json());
      replay = new JsonObject(answers);
    }
    if (evidence.members().get("originalBlocks") instanceof JsonObject original) {
      var answers = new LinkedHashMap<>(replay.members());
      answers.put("originalBlocks", OriginalBlocks.review(original, history.get()));
      replay = new JsonObject(answers);
    }
    if (!replay.equals(evidence)) {
      throw new IllegalArgumentException(
          "a builder, own-block, first-block, original-block or whole-ownership answer changed");
    }
  }

  /// The exact cells in one question, including rows with a null answer.
  private static List<Position> positions(JsonObject review, String question) {
    var rows = review.members().get(question);
    if (rows == null) return List.of();
    return ((JsonArray) rows)
        .elements().stream().map(row -> position(items(row, ENTRY).getFirst())).toList();
  }

  /// The rows of one query, where a cell the store could not judge says so whatever was asked.
  static Optional<JsonArray> observation(
      SortedSet<Position> asked, Set<Position> unjudged, Function<Position, JsonValue> told) {
    if (asked.isEmpty()) return Optional.empty();
    var rows = new ArrayList<JsonValue>(asked.size());
    for (Position at : asked) {
      rows.add(row(at, unjudged.contains(at) ? JsonBoolean.FALSE : told.apply(at)));
    }
    return Optional.of(new JsonArray(rows));
  }

  /// One entry of an observation: the position, and what was said of it.
  private static JsonValue row(Position at, JsonValue told) {
    var position =
        new JsonArray(
            List.of(new JsonInteger(at.x()), new JsonInteger(at.y()), new JsonInteger(at.z())));
    return new JsonArray(List.of(position, told));
  }

  /// The element's name and whether it follows, or null where no other element built the block.
  private static JsonValue told(@Nullable Answer answer) {
    if (answer == null) return JsonNull.NULL;
    return new JsonArray(
        List.of(
            new JsonString(answer.element()),
            answer.followsTarget() ? JsonBoolean.TRUE : JsonBoolean.FALSE));
  }

  /// Reads recorded builders after the caller has consumed the observation's opening array.
  public static Saved read(CanonicalStream input) throws NotCanonical {
    var named = new TreeMap<Position, Answer>();
    var unjudged = new TreeSet<Position>();
    rows(
        input,
        (at, told) -> {
          if (told == JsonBoolean.FALSE) {
            unjudged.add(at);
          } else if (told != JsonNull.NULL) {
            named.put(at, answer(told));
          }
        });
    return new Saved(named, new TreeSet<>(), unjudged);
  }

  /// Reads recorded own blocks after the caller has consumed the observation's opening array.
  public static Saved readOwn(CanonicalStream input) throws NotCanonical {
    var own = new TreeSet<Position>();
    var unjudged = new TreeSet<Position>();
    rows(
        input,
        (at, told) -> {
          if (told == JsonBoolean.FALSE) {
            unjudged.add(at);
          } else if (told == JsonBoolean.TRUE) {
            own.add(at);
          } else if (told != JsonNull.NULL) {
            throw SolveInputs.invalid();
          }
        });
    return new Saved(new TreeMap<>(), own, unjudged);
  }

  /// The rows of an observation, which names each position once, in order, and at least one.
  static void rows(CanonicalStream input, BiConsumer<Position, JsonValue> read)
      throws NotCanonical {
    @Nullable Position previous = null;
    for (Token row = input.next(); row != Token.END_ARRAY; row = input.next()) {
      if (row != Token.START_ARRAY) throw SolveInputs.invalid();
      var entry = items(input.value(), ENTRY);
      var at = position(entry.getFirst());
      if (previous != null && previous.compareTo(at) >= 0) throw SolveInputs.invalid();
      previous = at;
      read.accept(at, entry.getLast());
    }
    if (previous == null) throw SolveInputs.invalid();
  }

  /// The cell a recorded position names.
  static Position position(JsonValue value) {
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

  static List<JsonValue> items(JsonValue value, int size) {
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
