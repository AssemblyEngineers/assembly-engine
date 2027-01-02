package org.assemblyengine.engine.solve;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import java.util.function.Supplier;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.layout.ElementScope;
import org.assemblyengine.engine.reference.BoundCalculations;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.ValueDeclarations;
import org.assemblyengine.extension.api.ValueKey;
import org.jspecify.annotations.Nullable;

/// Selection and value reads share their authority checks with replay.
public final class ValueQueries {
  private static final ScopedValue<Map<Question, Answer>> REVIEW = ScopedValue.newInstance();
  static final ScopedValue<Consumer<JsonArray>> REPLAYED = ScopedValue.newInstance();
  static final ScopedValue<Runnable> ORDERED = ScopedValue.newInstance();
  private static final ScopedValue<Membership> MEMBERSHIP = ScopedValue.newInstance();
  private static final int REVIEW_LIMIT = 4096;

  /// Retain one checked answer per question and reader within the current review.
  public static <T, X extends Throwable> T sharingReplay(ScopedValue.CallableOp<T, X> operation)
      throws X {
    return ScopedValue.where(REVIEW, new LinkedHashMap<Question, Answer>())
        .where(MEMBERSHIP, new Membership())
        .call(operation);
  }

  /// Group by the same component and kind as ordinary peer selection.
  private record Group(String component, String kind) {}

  /// Keep one index of the current binding. Preserve the sorted names of unchanged groups when
  /// another staged compile produces a new list of elements.
  private static final class Membership {
    private List<EditorResult.Element> elements = List.of();
    private Map<Group, List<String>> groups = Map.of();
    private final Map<Group, List<String>> ordered = new LinkedHashMap<>();

    /// Visit each element once per binding, regardless of how many readers ask about it.
    private void index(List<EditorResult.Element> next) {
      if (elements.equals(next)) return;
      var indexed = new LinkedHashMap<Group, List<String>>();
      for (var element : next) {
        var key = new Group(element.component(), element.kind());
        indexed.computeIfAbsent(key, _ -> new ArrayList<>()).add(element.name());
      }
      ordered.keySet().removeIf(key -> !Objects.equals(groups.get(key), indexed.get(key)));
      elements = next;
      groups = indexed;
    }

    /// Sort only a group that a reader actually asks about, before excluding that reader.
    private List<String> names(List<EditorResult.Element> next, Group key) {
      index(next);
      return ordered.computeIfAbsent(
          key,
          group -> {
            if (ORDERED.isBound()) ORDERED.get().run();
            return groups.getOrDefault(group, List.of()).stream()
                .sorted(CodePointOrder.INSTANCE)
                .toList();
          });
    }
  }

  /// Reader identity and declarations distinguish equal arguments in different problems.
  private record Question(
      String assembly,
      String solver,
      PeerSelections.Subject reader,
      EditorResult.Kind kind,
      List<String> requires,
      JsonArray arguments) {}

  /// Keep the inputs that justified this answer with the answer itself.
  private record Answer(Object proof, JsonValue value) {}

  /// A checked record belongs to one exact file, including its opaque payload.
  private record PublicationProof(JsonValue authority, ValueEvidence source) {}

  private final EditorResult.SolvedBinding binding;
  private final ElementScope scope;
  private final String target;
  private final String solver;
  private final ValueDeclarations declarations;
  private final BiFunction<String, String, Optional<ValueEvidence>> current;
  private final Map<JsonArray, JsonValue> observations = new LinkedHashMap<>();

  /// The lookup supplies only current files from this capture, using local element names.
  public ValueQueries(
      EditorResult.SolvedBinding binding,
      ElementScope scope,
      String target,
      String solver,
      BiFunction<String, String, Optional<ValueEvidence>> current) {
    this.binding = binding;
    this.scope = scope;
    this.target = target;
    this.solver = solver;
    this.current = current;
    declarations = kind(element(target)).values();
  }

  /// The declared kind is resolved again on each binding.
  private EditorResult.Kind kind(EditorResult.Element element) {
    return PeerSelections.declaration(binding, element.component(), element.kind());
  }

  /// Only elements of this assembly can participate.
  private EditorResult.Element element(String name) {
    return binding.elements().stream()
        .filter(e -> e.name().equals(name) && !e.component().equals("kernel"))
        .findFirst()
        .orElseThrow(ValueCodec::invalid);
  }

  /// A local name is bound to the selection that supplied it.
  public record Source(JsonArray origin, String name) {}

  /// Resolve the written reference in declaration order, without reading its file.
  public Source reference(Name member, int index) {
    var question =
        new JsonArray(
            List.of(
                new JsonString("reference"),
                new JsonString(member.text()),
                new JsonInteger(index)));
    return select(question).getFirst();
  }

  /// An empty result is still evidence about membership.
  public List<Source> members(Name kind) {
    return select(
        new JsonArray(
            List.of(
                new JsonString("members"), new JsonString(solver), new JsonString(kind.text()))));
  }

  /// Use the existing place rules, keeping the unexpanded question.
  public List<Source> near(Name kind, PeerAreaIntersections.Query boxes) {
    return select(
        new JsonArray(
            List.of(
                new JsonString("near"),
                new JsonString(solver),
                new JsonString(kind.text()),
                boxes.encodedSubjects())));
  }

  /// Recheck the exact origin before granting access to the source.
  private List<Source> select(JsonArray question) {
    if (REVIEW.isBound()) {
      if (tag(question).equals("members")) return membersInReview(question);
      var proof = selectionProof(question);
      if (proof.isPresent()) {
        var answer = replay(question, proof.orElseThrow(), () -> selection(question));
        observations.put(question, answer);
        if (answer instanceof JsonArray names) {
          return names.elements().stream()
              .map(name -> new Source(question, scope.local(ValueCodec.text(name))))
              .toList();
        }
        var name = scope.local(ValueCodec.text(answer));
        element(name);
        return List.of(new Source(question, name));
      }
    }
    return selectNow(question);
  }

  /// Exclusion belongs to the reader. All readers can use the same ordered candidate names.
  private List<Source> membersInReview(JsonArray question) {
    var kind = ValueCodec.text(question.elements().get(2));
    var declaration = PeerSelections.declaration(binding, solver, kind);
    var names = MEMBERSHIP.get().names(binding.elements(), new Group(solver, kind));
    var answer =
        (JsonArray)
            replay(
                question,
                List.of(declaration, names),
                () ->
                    new JsonArray(
                        names.stream()
                            .filter(name -> !name.equals(target))
                            .<JsonValue>map(name -> new JsonString(scope.qualify(name)))
                            .toList()));
    observations.put(question, answer);
    return answer.elements().stream()
        .map(name -> new Source(question, scope.local(ValueCodec.text(name))))
        .toList();
  }

  /// The reader key fixes the written references. Only their actual target must still exist. Nearby
  /// selections also depend on places, inherited settings and verified calculations.
  private Optional<?> selectionProof(JsonArray question) {
    var row = question.elements();
    if (tag(question).equals("reference")) {
      return Optional.ofNullable(element(target).members().get(ValueCodec.text(row.get(1))));
    }
    return BoundCalculations.registrations(binding.calculations())
        .map(registrations -> PeerSelections.Design.of(binding, registrations));
  }

  private JsonValue selection(JsonArray question) {
    selectNow(question);
    return Objects.requireNonNull(observations.get(question));
  }

  /// Reuse only when the question and its relevant binding both agree.
  private JsonValue replay(JsonArray question, Object proof, Supplier<JsonValue> compute) {
    if (!REVIEW.isBound()) return compute.get();
    var reader = element(target);
    var key =
        new Question(
            scope.assembly(),
            solver,
            PeerSelections.Subject.of(binding, reader),
            kind(reader),
            binding.requires().getOrDefault(solver, List.of()),
            question);
    var answers = REVIEW.get();
    var saved = answers.get(key);
    if (saved != null && saved.proof().equals(proof)) return saved.value();
    if (REPLAYED.isBound()) REPLAYED.get().accept(question);
    var value = compute.get();
    if (saved != null || answers.size() < REVIEW_LIMIT) {
      answers.put(key, new Answer(proof, value));
    }
    return value;
  }

  /// Resolve and record the selection from this binding on a fresh question.
  private List<Source> selectNow(JsonArray question) {
    var row = question.elements();
    var tag = ValueCodec.text(row.getFirst());
    if (tag.equals("reference")) {
      var member = ValueCodec.text(row.get(1));
      var reader = element(target);
      var kind = kind(reader);
      if (!Set.of("ELEMENT", "ELEMENTS").contains(kind.members().getOrDefault(member, ""))) {
        throw ValueCodec.invalid();
      }
      var written = reader.members().get(member);
      if (written == null) throw ValueCodec.invalid();
      var value = written.value();
      var names = value instanceof JsonArray array ? array.elements() : List.of(value);
      int index = ValueCodec.number(row.getLast());
      if (index < 0 || index >= names.size()) throw ValueCodec.invalid();
      var name = ValueCodec.text(names.get(index));
      if (name.equals(target)) throw ValueCodec.invalid();
      element(name);
      observations.put(question, new JsonString(scope.qualify(name)));
      return List.of(new Source(question, name));
    }
    var peers = new PeerSelections(binding, solver, target);
    String kind = ValueCodec.text(row.get(2));
    var names =
        tag.equals("members")
            ? peers.names(kind)
            : peers.near(kind, PeerAreaIntersections.canonical((JsonArray) row.getLast())).stream()
                .map(EditorResult.Element::name)
                .toList();
    observations.put(
        question,
        new JsonArray(
            names.stream().<JsonValue>map(name -> new JsonString(scope.qualify(name))).toList()));
    return names.stream().map(name -> new Source(question, name)).toList();
  }

  /// The required and optional questions have distinct evidence.
  public enum Mode {
    REQUIRED,
    OPTIONAL
  }

  /// A stale prerequisite has no usable projection and must stop the attempt.
  public static final class Wait extends IllegalStateException {
    private static final long serialVersionUID = 1L;
    private final String producer;
    private final transient JsonArray evidence;

    /// Include the actual producer in the diagnostic and the wait graph.
    private Wait(String producer, String message, JsonArray evidence) {
      super(message);
      this.producer = producer;
      this.evidence = evidence;
    }

    /// The exact selection and blocked question, for the run alone.
    public JsonArray evidence() {
      return evidence;
    }

    /// The element whose current solution is needed.
    public String producer() {
      return producer;
    }
  }

  /// Resolve from the defining component, then check the specific owning slot.
  public Optional<PublishedValue> ask(Source source, ValueKey key, Mode mode) {
    var full = scope.qualify(source.name());
    var question = question(source, full, key, mode);
    if (!declarations.reads().contains(key)
        || !canUse(key)
        || !includes(observations.get(source.origin()), full)) throw ValueCodec.invalid();
    var producer = kind(element(source.name()));
    var publication =
        producer.values().publications().stream().filter(p -> p.key().sameName(key)).findFirst();
    var subject =
        scope.qualify(target) + " reads " + full + " " + key.component() + ":" + key.name().text();
    if (publication.isEmpty()) {
      if (mode == Mode.REQUIRED) throw new IllegalArgumentException(subject + " is absent");
      observations.put(
          question,
          replay(question, producer, () -> new JsonArray(List.of(new JsonString("absent")))));
      return Optional.empty();
    }
    var declared = publication.orElseThrow();
    if (!declared.key().equals(key)) {
      throw new IllegalArgumentException(
          subject
              + " expected "
              + key.type()
              + " version "
              + key.version()
              + ", producer has "
              + declared.key().type()
              + " version "
              + declared.key().version());
    }
    String member = declared.member().text();
    var record =
        current
            .apply(source.name(), member)
            .orElseThrow(() -> waitFor(source, question, full, member, subject));
    var value = record.publication(key);
    var pair = ValueEvidence.pair(full, member);
    var proof =
        new PublicationProof(Objects.requireNonNull(observations.get(source.origin())), record);
    if (value.unavailable()) {
      if (mode == Mode.REQUIRED) {
        throw new IllegalArgumentException(
            subject + " needs " + value.size() + " bytes, limit " + declared.limit());
      }
      observations.put(
          question,
          replay(
              question,
              proof,
              () ->
                  new JsonArray(
                      List.of(
                          new JsonString("unavailable"),
                          pair,
                          new JsonInteger(value.size()),
                          new JsonInteger(declared.limit())))));
    } else {
      observations.put(
          question,
          replay(
              question,
              proof,
              () ->
                  new JsonArray(
                      List.of(
                          new JsonString("known"),
                          pair,
                          new JsonString(value.fingerprint().text())))));
    }
    return Optional.of(value);
  }

  /// A blocked question is retained for diagnosis only, outside accepted observations.
  private Wait waitFor(
      Source source, JsonArray question, String full, String member, String subject) {
    var producer = element(source.name());
    var state = producer.solved().get(member);
    String reason =
        state == EditorResult.SolveState.ABSENT
                || (state == null && !producer.members().containsKey(member))
            ? "missing"
            : "out_of_date";
    var origin = source.origin();
    var selection =
        new JsonArray(List.of(origin, Objects.requireNonNull(observations.get(origin))));
    var stale = new JsonArray(List.of(new JsonString("stale"), new JsonString(reason)));
    var read = new JsonArray(List.of(question, stale));
    return new Wait(
        full,
        subject + " is stale (" + reason + "). Solve " + full + " first.",
        new JsonArray(List.of(selection, read)));
  }

  /// The selected solver must itself have access to the defining component.
  public boolean canUse(ValueKey key) {
    return solver.equals(key.component())
        || binding.requires().getOrDefault(solver, List.of()).contains(key.component());
  }

  /// Keep the producer kind out of the reader's identity.
  private static JsonArray question(Source source, String full, ValueKey key, Mode mode) {
    var identity = ValueCodec.key(key).elements();
    return new JsonArray(
        List.of(
            new JsonString("value"),
            source.origin(),
            new JsonString(full),
            identity.getFirst(),
            identity.get(1),
            identity.get(2),
            identity.getLast(),
            new JsonString(mode == Mode.REQUIRED ? "required" : "optional")));
  }

  private static boolean includes(@Nullable JsonValue answer, String full) {
    var name = new JsonString(full);
    return name.equals(answer)
        || (answer instanceof JsonArray names && names.elements().contains(name));
  }

  /// A snapshot is attached to every returned member.
  public Map<JsonArray, JsonValue> observations() {
    return Map.copyOf(observations);
  }

  /// Only a still-authorized source supplies an ordering edge. Absence supplies no edge.
  public Set<String> dependencies(ValueEvidence evidence) {
    var result = new TreeSet<String>(CodePointOrder.INSTANCE);
    for (var entry : evidence.observations().entrySet()) {
      var question = entry.getKey();
      if (!tag(question).equals("value")) continue;
      if (tag((JsonArray) entry.getValue()).equals("absent")) continue;
      var row = question.elements();
      var origin = (JsonArray) row.get(1);
      var full = ValueCodec.text(row.get(2));
      if (stillSelected(origin, full, evidence)) result.add(full);
    }
    return Set.copyOf(result);
  }

  /// A changed selection invalidates the previous authority before scheduling.
  private boolean stillSelected(JsonArray origin, String full, ValueEvidence evidence) {
    try {
      select(origin);
      return Objects.requireNonNull(evidence.observations().get(origin))
              .equals(observations.get(origin))
          && includes(observations.get(origin), full);
    } catch (IllegalArgumentException _) {
      observations.remove(origin);
      return false;
    }
  }

  /// Resolve all authority before following any producer, even for saved negative lookups.
  public Optional<String> mismatch(ValueEvidence evidence) {
    try {
      for (var entry : evidence.observations().entrySet()) {
        var question = entry.getKey();
        if (tag(question).equals("value")) continue;
        select(question);
        if (!entry.getValue().equals(observations.get(question))) {
          return Optional.of("Published value selection changed");
        }
      }
      for (var question : evidence.observations().keySet()) {
        if (!tag(question).equals("value")) continue;
        var row = question.elements();
        var source = new Source((JsonArray) row.get(1), scope.local(ValueCodec.text(row.get(2))));
        ask(source, key(row), mode(row));
      }
      return observations.equals(evidence.observations())
          ? Optional.empty()
          : Optional.of("Published value answer changed");
    } catch (IllegalArgumentException | Wait failure) {
      return Optional.of(Objects.toString(failure.getMessage(), "Published value unavailable"));
    }
  }

  private static String tag(JsonArray question) {
    return ValueCodec.text(question.elements().getFirst());
  }

  private static ValueKey key(List<JsonValue> row) {
    return ValueCodec.readKey(new JsonArray(row.subList(3, 7)));
  }

  /// The mode is part of the question and must be exact.
  private static Mode mode(List<JsonValue> row) {
    return switch (ValueCodec.text(row.getLast())) {
      case "required" -> Mode.REQUIRED;
      case "optional" -> Mode.OPTIONAL;
      default -> throw ValueCodec.invalid();
    };
  }

  /// A stored origin must be present and must grant this exact source.
  static void validate(
      String element,
      String solver,
      ValueDeclarations declarations,
      Map<JsonArray, JsonValue> observations) {
    var scope = ElementScope.of(element.substring(0, element.indexOf('.')));
    for (var entry : observations.entrySet()) {
      var question = entry.getKey();
      var row = question.elements();
      var answer = entry.getValue();
      switch (tag(question)) {
        case "reference" -> {
          if (row.size() != 3 || ValueCodec.number(row.getLast()) < 0) throw ValueCodec.invalid();
          new Name(ValueCodec.text(row.get(1)));
          scope.requireFull(ValueCodec.text(answer));
        }
        case "near", "members" -> {
          boolean near = tag(question).equals("near");
          if (row.size() != (near ? 4 : 3) || !solver.equals(ValueCodec.text(row.get(1)))) {
            throw ValueCodec.invalid();
          }
          new Name(ValueCodec.text(row.get(2)));
          if (near) PeerAreaIntersections.canonical((JsonArray) row.getLast());
          String previous = "";
          for (var item : ValueCodec.array(answer)) {
            String name = scope.requireFull(ValueCodec.text(item));
            if (name.equals(element) || CodePointOrder.INSTANCE.compare(name, previous) <= 0) {
              throw ValueCodec.invalid();
            }
            previous = name;
          }
        }
        case "value" -> validateValue(row, answer, element, declarations, observations);
        default -> throw ValueCodec.invalid();
      }
    }
  }

  /// Do not admit a stale wait or a fabricated selection into an accepted record.
  private static void validateValue(
      List<JsonValue> row,
      JsonValue answer,
      String element,
      ValueDeclarations declarations,
      Map<JsonArray, JsonValue> observations) {
    if (row.size() != 8 || !declarations.reads().contains(key(row))) throw ValueCodec.invalid();
    var origin = (JsonArray) row.get(1);
    var full = ValueCodec.text(row.get(2));
    if (full.equals(element)
        || tag(origin).equals("value")
        || !includes(observations.get(origin), full)) throw ValueCodec.invalid();
    validateAnswer(full, mode(row), answer);
  }

  /// Only an optional question can retain absence or the exact oversized answer.
  private static void validateAnswer(String full, Mode mode, JsonValue answer) {
    var parts = ValueCodec.array(answer);
    if (parts.isEmpty() || parts.size() > 4) throw ValueCodec.invalid();
    var state = ValueCodec.text(parts.getFirst());
    if (state.equals("absent") && parts.size() == 1 && mode == Mode.OPTIONAL) return;
    if (parts.size() < 2) throw ValueCodec.invalid();
    var pair = ValueCodec.array(parts.get(1));
    if (pair.size() != 2 || !full.equals(ValueCodec.text(pair.getFirst())))
      throw ValueCodec.invalid();
    new Name(ValueCodec.text(pair.getLast()));
    if (state.equals("known")
        && parts.size() == 3
        && Fingerprint.parse(ValueCodec.text(parts.getLast())).isPresent()) return;
    if (state.equals("unavailable") && mode == Mode.OPTIONAL && oversized(parts)) return;
    throw ValueCodec.invalid();
  }

  private static boolean oversized(List<JsonValue> parts) {
    return parts.size() == 4
        && ValueCodec.number(parts.getLast()) > 0
        && ((JsonInteger) parts.get(2)).value() > ValueCodec.number(parts.getLast());
  }
}
