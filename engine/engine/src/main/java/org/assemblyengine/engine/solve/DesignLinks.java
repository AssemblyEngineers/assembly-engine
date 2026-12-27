package org.assemblyengine.engine.solve;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.TreeSet;
import org.assemblyengine.canonical.json.CanonicalStream;
import org.assemblyengine.canonical.json.CanonicalStream.NotCanonical;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.editor.DesignChange;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.editor.EditorResult.SolvedBinding;
import org.assemblyengine.engine.schema.Forms;
import org.assemblyengine.extension.api.Name;
import org.jspecify.annotations.Nullable;

/// Design questions for one solve. These read only bound members. A proposal checks each question
/// against the edited binding before it can contribute to a solved context.
public final class DesignLinks {
  private final SolvedBinding binding;
  private final String solver;
  private final String target;
  private final SortedMap<LinkQuestion, LinkQuestion.Answer> asked = new TreeMap<>();
  private final Set<LinkQuestion> conditions = new TreeSet<>();
  private final Map<LinkQuestion, List<String>> predictions = new LinkedHashMap<>();
  private final List<LinkEvidence.Assertion> assertions = new ArrayList<>();
  private final List<LinkEvidence.Selection> selections = new ArrayList<>();
  private final Map<String, CreationCondition> creations = new LinkedHashMap<>();
  private final Set<String> reserved = new TreeSet<>(CodePointOrder.INSTANCE);
  private @Nullable String selectionFailure;

  /// Starts one solve over a binding with the complete design namespace and component reach.
  public DesignLinks(SolvedBinding binding, String solver, String target) {
    this.binding = binding;
    this.solver = solver;
    this.target = target;
  }

  /// A row of one result. The effective reference includes defaults. The other values are exactly
  /// the members requested and written by the design.
  public record Row(
      String name, boolean defaulted, JsonValue effective, Map<String, JsonValue> written) {
    public Row {
      written = Map.copyOf(written);
    }
  }

  /// A single written integer or local name to distinguish a creation.
  public record Key(String member, JsonValue value) {
    /// Check the shape independently of the declaration that will take it.
    public Key {
      new Name(member);
      if (!(value instanceof JsonInteger || value instanceof JsonString)) {
        throw new IllegalArgumentException("a creation key needs an integer or a local name");
      }
    }
  }

  /// Builds the binding used to recheck a guarded proposal. The capture's actual declarations and
  /// requirements must agree with the retained registration before it can supply answers.
  public static SolvedBinding binding(EditorResult result) throws EngineIoException {
    var missing = "the guarded design cannot be bound";
    var bound = result.bound().orElseThrow(() -> new IllegalArgumentException(missing));
    var metadata = result.metadata().orElseThrow(() -> new IllegalArgumentException(missing));
    var load = bound.registeredLoad().orElseThrow(() -> new IllegalArgumentException(missing));
    var authoring = bound.authoring().orElseThrow(() -> new IllegalArgumentException(missing));
    var parts =
        Engine.capturedRegistration(load, metadata)
            .orElseThrow(() -> new IllegalArgumentException(missing));
    return new SolvedBinding(
        metadata,
        load.uses(),
        authoring.constraints().orElseThrow(() -> new IllegalArgumentException(missing)),
        bound.elements(),
        bound.settings(),
        name -> Objects.requireNonNull(authoring.own().get(name), name).bytes(),
        requirements(parts),
        Engine.blockNames(result.sources()),
        name -> Objects.requireNonNull(authoring.named().get(name), name).bytes());
  }

  /// The same component closure as the worker uses to judge a new element.
  public static Map<String, List<String>> requirements(List<LockedComponent> parts) {
    var requirements = new TreeMap<String, List<String>>(CodePointOrder.INSTANCE);
    parts.forEach(part -> requirements.put(part.id(), part.closure()));
    return Map.copyOf(requirements);
  }

  /// A worker-verified view. The target has no parent. A peer keeps the query that supplied it.
  public static final class View {
    private final EditorResult.Element element;
    private final @Nullable PeerOrigin origin;

    /// Use the original target view.
    public View(EditorResult.Element target) {
      this.element = target;
      this.origin = null;
    }

    /// Use a view returned by exactly this query.
    public View(EditorResult.Element peer, PeerOrigin origin) {
      this.element = peer;
      this.origin = Objects.requireNonNull(origin);
    }
  }

  /// The original entry points accept only ordinary peers and the target.
  private View ordinary(EditorResult.Element element) {
    return element.name().equals(target)
        ? new View(element)
        : new View(
            element,
            new PeerOrigin(
                "peers", element.kind(), org.assemblyengine.canonical.json.JsonNull.NULL));
  }

  /// Records even an empty answer to an ordinary peer or target question.
  public List<Row> incoming(
      EditorResult.Element subject,
      String component,
      String kind,
      String reference,
      List<String> members) {
    return incoming(ordinary(subject), component, kind, reference, members);
  }

  /// Keep the query that supplied this particular subject.
  public List<Row> incoming(
      View subject, String component, String kind, String reference, List<String> members) {
    var question =
        question(LinkQuestion.Direction.INCOMING, subject, component, kind, reference, members);
    var answer = asked.computeIfAbsent(question, q -> q.answer(binding, solver, target));
    conditions.add(question);
    return answer.rows();
  }

  /// A forward read continues in the solved file even when it needs no offer guard.
  public List<Row> outgoing(
      View subject, String component, String kind, String reference, List<String> members) {
    var question =
        question(LinkQuestion.Direction.OUTGOING, subject, component, kind, reference, members);
    return asked.computeIfAbsent(question, q -> q.answer(binding, solver, target)).rows();
  }

  /// Only the exact outgoing answer already supplied to this solver can be required.
  public void requireOutgoing(
      View subject, String component, String kind, String reference, List<String> members) {
    var question =
        question(LinkQuestion.Direction.OUTGOING, subject, component, kind, reference, members);
    if (!asked.containsKey(question))
      throw new IllegalArgumentException("no outgoing answer for " + reference);
    conditions.add(question);
  }

  /// Different projections over the same reference are independent questions.
  private LinkQuestion question(
      LinkQuestion.Direction direction,
      View subject,
      String component,
      String kind,
      String reference,
      List<String> members) {
    var element = subject.element;
    var identity =
        new LinkQuestion.Subject(
            element.name(), element.component(), element.kind(), subject.origin);
    return new LinkQuestion(direction, identity, component, kind, reference, distinct(members));
  }

  private static List<String> distinct(List<String> names) {
    if (Set.copyOf(names).size() != names.size())
      throw new IllegalArgumentException("a design question gives a name twice");
    return names.stream().sorted(CodePointOrder.INSTANCE).toList();
  }

  /// A prediction can refer only to the answer this solver actually saw.
  public void predict(
      EditorResult.Element subject,
      String component,
      String kind,
      String reference,
      List<String> members,
      List<String> additions) {
    predict(ordinary(subject), component, kind, reference, members, additions);
  }

  /// Predictions belong to the same view as the captured answer.
  public void predict(
      View subject,
      String component,
      String kind,
      String reference,
      List<String> members,
      List<String> additions) {
    var question =
        question(LinkQuestion.Direction.INCOMING, subject, component, kind, reference, members);
    if (!asked.containsKey(question)
        || predictions.putIfAbsent(question, distinct(additions)) != null) {
      throw new IllegalArgumentException(
          "expected one prediction for an asked question about " + kind);
    }
  }

  /// A creation assertion observes no design values on behalf of the solver. Its key is checked as
  /// a written value, even if the declaration has a fallback.
  public void requireUnlinked(
      EditorResult.Element subject,
      String component,
      String kind,
      String reference,
      List<String> additions) {
    requireUnlinked(ordinary(subject), component, kind, reference, additions);
  }

  /// Check absence for a subject with its own recorded parent.
  public void requireUnlinked(
      View subject, String component, String kind, String reference, List<String> additions) {
    require(subject, component, kind, reference, null, additions);
  }

  /// Limits the absence assertion to one written key and its one expected addition.
  public void requireUnlinked(
      EditorResult.Element subject,
      String component,
      String kind,
      String reference,
      Key key,
      String addition) {
    requireUnlinked(ordinary(subject), component, kind, reference, key, addition);
  }

  /// Restrict absence to one key on a subject with its own recorded parent.
  public void requireUnlinked(
      View subject, String component, String kind, String reference, Key key, String addition) {
    require(subject, component, kind, reference, Objects.requireNonNull(key), List.of(addition));
  }

  /// The solver sees no answer. A key narrows just the set of elements that would conflict.
  private void require(
      View subject,
      String component,
      String kind,
      String reference,
      @Nullable Key key,
      List<String> additions) {
    var members = key == null ? List.<String>of() : List.of(key.member());
    var question =
        question(LinkQuestion.Direction.INCOMING, subject, component, kind, reference, members);
    var before = question.answer(binding, solver, target);
    var assertion = new LinkEvidence.Assertion(before, key, distinct(additions));
    assertions.add(assertion);
  }

  /// Review the captured design without recording an observation or returning a row to the solver.
  public String reportPrevious(
      View subject, String component, String kind, String reference, String oldName) {
    return report(subject, component, kind, reference, oldName, null);
  }

  /// Include a written key so a unique replacement or detachment can be distinguished.
  public String reportPrevious(
      View subject, String component, String kind, String reference, String oldName, Key key) {
    return report(subject, component, kind, reference, oldName, Objects.requireNonNull(key));
  }

  /// Name reuse and ambiguous matches take precedence over a claim of presence or detachment.
  private String report(
      View subject,
      String component,
      String kind,
      String reference,
      String oldName,
      @Nullable Key key) {
    var members = key == null ? List.<String>of() : List.of(key.member());
    var question =
        question(LinkQuestion.Direction.INCOMING, subject, component, kind, reference, members);
    var answer = question.answer(binding, solver, target);
    if (key != null) answer.validateKey(key);
    var matches = key == null ? answer.names() : answer.matching(key);
    if (!binding.names().contains(oldName)) {
      if (matches.isEmpty()) return oldName + " missing";
      if (key != null && matches.size() == 1) return oldName + " renamed to " + matches.getFirst();
    } else if (matches.equals(List.of(oldName))) {
      return oldName + " present";
    } else if (matches.isEmpty() && key != null && detached(question, oldName, key)) {
      return oldName + " detached";
    }
    return oldName + " unverified";
  }

  /// An omitted reference with a default still names someone. An omitted key proves nothing.
  private boolean detached(LinkQuestion question, String oldName, Key key) {
    var declared = question.declaration(binding, solver);
    return binding.elements().stream()
        .filter(element -> element.name().equals(oldName))
        .filter(element -> element.component().equals(question.component()))
        .filter(element -> element.kind().equals(question.kind()))
        .filter(element -> !element.name().equals(question.subject().name()))
        .filter(element -> declared.named(element, question.reference()).isEmpty())
        .flatMap(element -> Optional.ofNullable(element.members().get(key.member())).stream())
        .anyMatch(value -> key.value().equals(value.value()));
  }

  /// What a proposed addition requires of the name in the captured site.
  public enum CreationCondition {
    UNUSED,
    UNUSED_OR_EXACT
  }

  /// Require a matching NewElement even if a solver returns an otherwise empty proposal.
  public void requireName(String name, CreationCondition condition) {
    if (creations.putIfAbsent(name, Objects.requireNonNull(condition)) != null)
      throw new IllegalArgumentException(target + " gives two conditions for " + name);
  }

  /// Reserves a name against the entire captured namespace and this job's earlier selections.
  public String firstUnused(List<String> candidates) {
    LinkEvidence.Selection choice;
    try {
      choice = LinkEvidence.Selection.choose(candidates, binding.names(), reserved, target);
    } catch (IllegalArgumentException refused) {
      selectionFailure = refused.getMessage();
      throw refused;
    }
    selections.add(choice);
    reserved.add(choice.selected());
    return choice.selected();
  }

  /// Freezes the claims and the identities of the actual proposed additions. The values of
  /// additions come from binding the printed design, where the same rules judge every edit.
  public Optional<Proposal> proposal(List<DesignChange.NewElement> additions) {
    if (selectionFailure != null) throw new IllegalArgumentException(selectionFailure);
    if (asked.isEmpty() && selections.isEmpty() && assertions.isEmpty() && creations.isEmpty())
      return Optional.empty();
    var claims =
        asked.values().stream()
            .map(answer ->
                new LinkEvidence.Claim(
                    answer, predictions.getOrDefault(answer.question(), List.of())))
            .toList();
    var proposed =
        additions.stream().map(edit -> LinkEvidence.Addition.of(edit, creations)).toList();
    for (var name : creations.keySet()) {
      if (proposed.stream().noneMatch(added -> added.name().equals(name)))
        throw new IllegalArgumentException(target + " needs a new element named " + name);
    }
    var evidence = new LinkEvidence(solver, target, claims, assertions, selections, proposed);
    if (!creations.isEmpty()) evidence.checkNames(binding);
    return Optional.of(new Proposal(evidence, Set.copyOf(conditions)));
  }

  /// A frozen set of claims that can be checked only against bound designs.
  public static final class Proposal {
    private final LinkEvidence evidence;
    private final Set<LinkQuestion> conditions;

    private Proposal(LinkEvidence evidence, Set<LinkQuestion> conditions) {
      this.evidence = evidence;
      this.conditions = conditions;
    }

    /// A plain outgoing read alone contributes only a continuing observation.
    public boolean guarded() {
      return !conditions.isEmpty()
          || evidence.additions().stream().anyMatch(added -> added.creation().isPresent())
          || !evidence.selections().isEmpty()
          || !evidence.assertions().isEmpty();
    }

    /// Only these same-kind no-ops need the printer to validate the proposed written values.
    public boolean requiresExact(String name) {
      return evidence.additions().stream()
          .anyMatch(added -> added.name().equals(name) && added.allowExact());
    }

    /// Compares the captured and edited answers, deriving new rows only for real additions.
    public Checked check(SolvedBinding before, SolvedBinding after) {
      return evidence.check(before, after);
    }
  }

  /// What a successful check contributes to the offer and to each solved member.
  public record Checked(JsonObject evidence, Optional<JsonArray> observation) {}

  /// Checks names and original answers before trying to bind the edited design. This catches a
  /// collision even when the proposed file would give a duplicate name and fail to bind.
  public static void checkBefore(JsonObject evidence, SolvedBinding before) {
    LinkEvidence.read(evidence).checkBefore(before);
  }

  /// Rechecks the retained conditions before and after this job's edits. No change is applied.
  public static void check(JsonObject evidence, SolvedBinding before, SolvedBinding after) {
    var checked = LinkEvidence.read(evidence).check(before, after);
    if (!checked.evidence().equals(evidence))
      throw new IllegalArgumentException(
          "the guarded design answers changed for " + LinkEvidence.target(evidence));
  }

  /// Only an absence assertion also constrains the whole batch. Later jobs can legitimately make an
  /// earlier continuing observation stale.
  public static void checkFinal(JsonObject evidence, SolvedBinding finalBinding) {
    LinkEvidence.read(evidence).checkFinal(finalBinding);
  }

  /// The continuing questions in a solved file, in their canonical order.
  public static final class Saved {
    private final String solver;
    private final List<LinkQuestion.Answer> answers;

    private Saved(String solver, List<LinkQuestion.Answer> answers) {
      this.solver = solver;
      this.answers = List.copyOf(answers);
    }

    /// A peer must have been returned by the exact parent query saved beside this one.
    public void validateOrigins(PeerOrigin.Parents parents) {
      for (var answer : answers) {
        var subject = answer.question().subject();
        if (subject.parent() != null
            && !parents.supplied(solver, subject.parent(), subject.name())) {
          throw SolveInputs.invalid();
        }
      }
    }

    /// Called after parent peer queries have replayed. A removed declaration or a lost component
    /// requirement makes an otherwise readable observation stale.
    public boolean matches(SolvedBinding binding, String target) {
      return answers.stream()
          .allMatch(answer ->
              answer.question().replay(binding, solver, target).filter(answer::equals).isPresent());
    }
  }

  /// Reads a links observation after its opening array has been consumed.
  public static Saved read(CanonicalStream input) throws NotCanonical {
    var pair = LinkDeclaration.exact(input.value(), 2);
    String solver = LinkDeclaration.text(pair.getFirst());
    if (!Forms.COMPONENT_ID.matcher(solver).matches()) throw SolveInputs.invalid();
    var answers = new ArrayList<LinkQuestion.Answer>();
    for (var value : LinkDeclaration.array(pair.getLast())) {
      var answer = LinkQuestion.read(value, solver);
      if (!answers.isEmpty() && answers.getLast().question().compareTo(answer.question()) >= 0)
        throw SolveInputs.invalid();
      answers.add(answer);
    }
    if (answers.isEmpty()) throw SolveInputs.invalid();
    return new Saved(solver, answers);
  }

  /// Only continuing questions reach a solved member.
  static JsonArray observation(String solver, List<LinkQuestion.Answer> answers) {
    return new JsonArray(
        List.of(
            new JsonString(solver),
            new JsonArray(answers.stream().<JsonValue>map(LinkQuestion.Answer::wire).toList())));
  }
}
