package org.assemblyengine.engine.solve;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.editor.DesignChange;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.editor.EditorResult.SolvedBinding;
import org.assemblyengine.engine.schema.Forms;
import org.assemblyengine.engine.solve.DesignLinks.CreationCondition;
import org.jspecify.annotations.Nullable;

/// Conditions for one guarded job. The evidence keeps the answers the solver used and the additions
/// it predicted. Only the checked answers belong in the solved file.
record LinkEvidence(
    String solver,
    String target,
    List<Claim> claims,
    List<Assertion> assertions,
    List<Selection> selections,
    List<Addition> additions) {
  /// Freeze the complete set before printing, including the order of the name selections.
  LinkEvidence {
    claims = List.copyOf(claims);
    assertions = List.copyOf(assertions);
    selections = List.copyOf(selections);
    additions = List.copyOf(additions);
  }

  /// The printer verifies an existing match against the proposed members. Retain the bound written
  /// values for acceptance, where only the exact edits and the two bindings are available.
  record Creation(CreationCondition condition, Optional<JsonObject> expected) {}

  /// The proposed element's identity and any creation condition attached to it.
  record Addition(String component, String kind, String name, Optional<Creation> creation) {
    /// Match the solver's conditions to the actual additions in its solution.
    static Addition of(DesignChange.NewElement edit, Map<String, CreationCondition> conditions) {
      var condition =
          Optional.ofNullable(conditions.get(edit.name()))
              .map(exact -> new Creation(exact, Optional.empty()));
      return new Addition(edit.component(), edit.kind(), edit.name(), condition);
    }

    boolean allowExact() {
      return creation.map(Creation::condition).orElse(null) == CreationCondition.UNUSED_OR_EXACT;
    }

    /// A kernel block or an element of another component cannot match by name alone.
    Optional<JsonObject> written(SolvedBinding binding) {
      return binding.elements().stream()
          .filter(element -> element.name().equals(name))
          .filter(element -> element.component().equals(component) && element.kind().equals(kind))
          .map(Addition::members)
          .findFirst();
    }

    private static JsonObject members(EditorResult.Element element) {
      var values = new LinkedHashMap<String, JsonValue>();
      element.members().forEach((member, value) -> values.put(member, value.value()));
      return new JsonObject(values);
    }

    /// Retain written values only for a guarded name. A replay must reproduce them exactly.
    JsonArray wire(SolvedBinding after) {
      if (creation.isEmpty()) return SolveInputs.encodeKinds(List.of(component, kind, name));
      var values =
          written(after)
              .orElseThrow(() -> new IllegalArgumentException("missing proposed element " + name));
      if (creation
          .orElseThrow()
          .expected()
          .filter(expected -> !expected.equals(values))
          .isPresent()) throw new IllegalArgumentException("changed proposed element " + name);
      return new JsonArray(
          List.of(
              new JsonString(component),
              new JsonString(kind),
              new JsonString(name),
              new JsonString(allowExact() ? "unused or exact" : "unused"),
              values));
    }

    /// The same name can be a different kind in another component.
    static Addition read(JsonValue value) {
      var parts = LinkDeclaration.array(value);
      if (parts.size() != 3 && parts.size() != 5) throw SolveInputs.invalid();
      String component = LinkDeclaration.text(parts.getFirst());
      if (!Forms.COMPONENT_ID.matcher(component).matches()) throw SolveInputs.invalid();
      Optional<Creation> condition = Optional.empty();
      if (parts.size() == 5) {
        var mode =
            switch (LinkDeclaration.text(parts.get(3))) {
              case "unused" -> CreationCondition.UNUSED;
              case "unused or exact" -> CreationCondition.UNUSED_OR_EXACT;
              default -> throw SolveInputs.invalid();
            };
        condition = Optional.of(new Creation(mode, Optional.of((JsonObject) parts.getLast())));
      }
      return new Addition(
          component,
          LinkDeclaration.word(parts.get(1)),
          LinkDeclaration.word(parts.get(2)),
          condition);
    }
  }

  /// The previous answer must be preserved exactly, even when the new answer has more rows.
  record Claim(LinkQuestion.Answer before, List<String> additions) {
    Claim {
      additions = List.copyOf(additions);
    }

    JsonArray wire(LinkQuestion.Answer after) {
      return new JsonArray(
          List.of(before.wire(), SolveInputs.encodeKinds(additions), after.wire()));
    }

    /// Both sides of a prediction must agree except for the listed additions.
    static Claim read(JsonValue value, String solver) {
      var parts = LinkDeclaration.exact(value, 3);
      var original = LinkQuestion.read(parts.getFirst(), solver);
      var added = sortedNames(parts.get(1));
      var after = LinkQuestion.read(parts.getLast(), solver);
      if (!after.extendsBy(original, added)) throw SolveInputs.invalid();
      return new Claim(original, added);
    }
  }

  /// An absence assertion retains its declaration and the expected additions. Other rows, such as
  /// matches for a different key, are outside its scope.
  record Assertion(
      LinkQuestion.Answer question, DesignLinks.@Nullable Key key, List<String> additions) {
    /// A written key must have one corresponding addition and a matching declaration.
    Assertion {
      additions = List.copyOf(additions);
      if (key != null) {
        if (additions.size() != 1 || !question.question().members().equals(List.of(key.member()))) {
          throw new IllegalArgumentException("a keyed condition needs one key and one addition");
        }
        question.validateKey(key);
      } else if (!question.question().members().isEmpty() || additions.isEmpty()) {
        throw new IllegalArgumentException(
            "an absence condition needs additions and no projection");
      }
    }

    private List<String> matching(LinkQuestion.Answer answer) {
      return key == null ? answer.names() : answer.matching(key);
    }

    /// Compare precisely the names for this key, including the empty answer before editing.
    void check(String target, LinkQuestion.Answer answer, List<String> expected) {
      var actual = matching(answer);
      if (!answer.declarations().equals(question.declarations()) || !actual.equals(expected)) {
        throw refusal(target, "expected " + expected + " but found " + actual);
      }
    }

    /// Give the reviewer the particular condition that failed.
    private IllegalArgumentException refusal(String target, String reason) {
      var link = question.question();
      var selected = key;
      String slot = selected == null ? "" : " for " + selected.member() + " " + selected.value();
      return new IllegalArgumentException(
          target
              + " cannot add "
              + link.kind()
              + " through "
              + link.reference()
              + slot
              + ", "
              + reason);
    }

    /// Preserve the declaration and expected names without exposing unrelated matches.
    JsonArray wire() {
      var empty =
          new LinkQuestion.Answer(
              question.question(), question.declarations(), List.of(), JsonNull.NULL);
      var selected = key;
      JsonValue typed =
          selected == null
              ? JsonNull.NULL
              : new JsonArray(List.of(new JsonString(selected.member()), selected.value()));
      return new JsonArray(List.of(empty.wire(), typed, SolveInputs.encodeKinds(additions)));
    }

    /// An assertion's captured answer is necessarily empty.
    static Assertion read(JsonValue value, String solver) {
      var parts = LinkDeclaration.exact(value, 3);
      var question = LinkQuestion.read(parts.getFirst(), solver);
      if (question.question().direction() != LinkQuestion.Direction.INCOMING
          || !question.rows().isEmpty()) throw SolveInputs.invalid();
      var key = parts.get(1);
      if (key == JsonNull.NULL) return new Assertion(question, null, sortedNames(parts.getLast()));
      var pair = PeerQueries.items(key);
      return new Assertion(
          question,
          new DesignLinks.Key(LinkDeclaration.word(pair.getFirst()), pair.getLast()),
          sortedNames(parts.getLast()));
    }
  }

  /// A choice records the whole ordered list. A newly available earlier name changes the answer.
  record Selection(List<String> candidates, String selected) {
    /// A repeated candidate would give more than one position to the same name.
    Selection {
      candidates = List.copyOf(candidates);
      if (Set.copyOf(candidates).size() != candidates.size() || !candidates.contains(selected))
        throw new IllegalArgumentException(
            "a name selection needs distinct candidates and one choice");
    }

    /// Check the namespace and earlier choices without skipping newly free names.
    static Selection choose(
        List<String> candidates, Set<String> occupied, Set<String> reserved, String target) {
      String selected =
          candidates.stream()
              .filter(name -> !occupied.contains(name) && !reserved.contains(name))
              .findFirst()
              .orElseThrow(() ->
                  new IllegalArgumentException(target + " has no unused name among " + candidates));
      return new Selection(candidates, selected);
    }

    JsonArray wire() {
      return new JsonArray(List.of(SolveInputs.encodeKinds(candidates), new JsonString(selected)));
    }

    static Selection read(JsonValue value) {
      var pair = PeerQueries.items(value);
      return new Selection(
          LinkDeclaration.words(pair.getFirst()), LinkDeclaration.word(pair.getLast()));
    }
  }

  /// Replays before and after the job, with exactly the preceding jobs staged in both bindings.
  DesignLinks.Checked check(SolvedBinding before, SolvedBinding after) {
    var fresh = checkBefore(before);
    requireComplete(after);
    for (var added : additions) {
      if (!fresh.contains(added.name())) continue;
      if (!after.names().contains(added.name())
          || after.elements().stream()
              .noneMatch(element ->
                  element.name().equals(added.name())
                      && element.component().equals(added.component())
                      && element.kind().equals(added.kind()))) {
        throw new IllegalArgumentException(target + " did not add " + added.name());
      }
    }
    var checked = new ArrayList<LinkQuestion.Answer>();
    var parents = new PeerOrigin.Replay(after, solver, target);
    for (var claim : claims) {
      var question = claim.before().question();
      question.subject().checkParent(parents);
      var next = question.answer(after, solver, target);
      if (!next.extendsBy(claim.before(), claim.additions())) throw changed(question);
      checked.add(next);
    }
    checkFinal(after);
    var observation =
        checked.isEmpty()
            ? Optional.<JsonArray>empty()
            : Optional.of(DesignLinks.observation(solver, checked));
    return new DesignLinks.Checked(wire(checked, after), observation);
  }

  /// Refuse a lost precondition even if a taken name prevents the edited design from binding.
  Set<String> checkBefore(SolvedBinding before) {
    requireComplete(before);
    var newNames = checkNames(before);
    var parents = new PeerOrigin.Replay(before, solver, target);
    for (var claim : claims) {
      var question = claim.before().question();
      question.subject().checkParent(parents);
      if (!question.answer(before, solver, target).equals(claim.before())) throw changed(question);
      requireFresh(newNames, claim.additions());
    }
    for (var assertion : assertions) {
      assertion.check(
          target, assertion.question().question().answer(before, solver, target), List.of());
      requireFresh(newNames, assertion.additions());
    }
    return newNames;
  }

  /// A same-kind no-op never satisfies a predicted addition.
  private void requireFresh(Set<String> fresh, List<String> predicted) {
    for (var name : predicted) {
      if (!fresh.contains(name))
        throw new IllegalArgumentException(target + " needs a fresh addition named " + name);
    }
  }

  /// Name the subject as well as the target when the solver asked about a peer.
  private IllegalArgumentException changed(LinkQuestion question) {
    return new IllegalArgumentException(
        target
            + " has a changed "
            + question.kind()
            + " answer for "
            + question.subject().name()
            + " through "
            + question.reference());
  }

  /// A partial binding cannot prove absence or a free name.
  private void requireComplete(SolvedBinding binding) {
    if (!binding.uses().contains(solver)
        || !binding.requires().containsKey(solver)
        || !binding.names().contains(target)
        || binding.elements().stream().noneMatch(element -> element.name().equals(target))) {
      throw new IllegalArgumentException("cannot check the guarded design for " + target);
    }
  }

  /// Check every selection in order. When there are reservations, even an unreserved addition must
  /// be new. Otherwise the ordinary same-kind no-op remains available outside predictions.
  Set<String> checkNames(SolvedBinding before) {
    var reserved = new TreeSet<String>(CodePointOrder.INSTANCE);
    for (var choice : selections) {
      var current = Selection.choose(choice.candidates(), before.names(), reserved, target);
      if (!current.equals(choice)) {
        throw new IllegalArgumentException(
            target
                + " expected the first unused name "
                + choice.selected()
                + " but found "
                + current.selected());
      }
      reserved.add(choice.selected());
    }
    var fresh = new LinkedHashSet<String>();
    var names = new LinkedHashSet<String>();
    for (var added : additions) {
      if (!names.add(added.name()))
        throw new IllegalArgumentException(target + " adds " + added.name() + " twice");
      if (before.names().contains(added.name())) {
        if (!selections.isEmpty()) {
          throw new IllegalArgumentException(
              target + " cannot add " + added.name() + " because the name is taken");
        }
        if (added.creation().isPresent()) {
          var held = added.written(before);
          var expected = added.creation().orElseThrow().expected();
          if (!added.allowExact()
              || held.isEmpty()
              || (expected.isPresent() && !held.equals(expected)))
            throw new IllegalArgumentException(
                target + " cannot add " + added.name() + ", " + added.name() + " occupied");
        }
        continue;
      }
      fresh.add(added.name());
    }
    if (!fresh.containsAll(reserved)) {
      reserved.removeAll(fresh);
      throw new IllegalArgumentException(
          target + " did not add the reserved name " + reserved.first());
    }
    return fresh;
  }

  /// Other jobs may change what a solver observed. Only the creation assertions additionally
  /// require the projected final membership to agree.
  void checkFinal(SolvedBinding binding) {
    for (var assertion : assertions) {
      assertion.check(
          target,
          assertion.question().question().answer(binding, solver, target),
          assertion.additions());
    }
  }

  /// Keep the original and checked answers together in the retained proposal.
  private JsonObject wire(List<LinkQuestion.Answer> checked, SolvedBinding after) {
    var answers = new ArrayList<JsonValue>();
    for (int i = 0; i < claims.size(); i++) answers.add(claims.get(i).wire(checked.get(i)));
    return new JsonObject(
        Map.of(
            "solver", new JsonString(solver),
            "target", new JsonString(target),
            "questions", new JsonArray(answers),
            "assertions",
                new JsonArray(assertions.stream().<JsonValue>map(Assertion::wire).toList()),
            "selections",
                new JsonArray(selections.stream().<JsonValue>map(Selection::wire).toList()),
            "additions",
                new JsonArray(
                    additions.stream().<JsonValue>map(added -> added.wire(after)).toList())));
  }

  static String target(JsonObject evidence) {
    return LinkDeclaration.word(Objects.requireNonNull(evidence.members().get("target")));
  }

  /// Malformed retained data is a refusal, never a partial set of conditions.
  static LinkEvidence read(JsonObject evidence) {
    try {
      return parse(evidence.members());
    } catch (ClassCastException | NullPointerException | IndexOutOfBoundsException invalid) {
      throw new IllegalArgumentException("malformed design conditions", invalid);
    }
  }

  /// Require the complete evidence, even when one of its lists is empty.
  private static LinkEvidence parse(Map<String, JsonValue> fields) {
    if (!fields
        .keySet()
        .equals(Set.of("solver", "target", "questions", "assertions", "selections", "additions")))
      throw SolveInputs.invalid();
    String solver = LinkDeclaration.text(Objects.requireNonNull(fields.get("solver")));
    if (!Forms.COMPONENT_ID.matcher(solver).matches()) throw SolveInputs.invalid();
    var target = LinkDeclaration.word(Objects.requireNonNull(fields.get("target")));
    var claims =
        LinkDeclaration.array(Objects.requireNonNull(fields.get("questions"))).stream()
            .map(v -> Claim.read(v, solver))
            .toList();
    for (int index = 1; index < claims.size(); index++) {
      var previous = claims.get(index - 1).before().question();
      if (previous.compareTo(claims.get(index).before().question()) >= 0) {
        throw new IllegalArgumentException(target + " has repeated or unordered design questions");
      }
    }
    var assertions =
        LinkDeclaration.array(Objects.requireNonNull(fields.get("assertions"))).stream()
            .map(v -> Assertion.read(v, solver))
            .toList();
    var selections =
        LinkDeclaration.array(Objects.requireNonNull(fields.get("selections"))).stream()
            .map(Selection::read)
            .toList();
    var additions =
        LinkDeclaration.array(Objects.requireNonNull(fields.get("additions"))).stream()
            .map(Addition::read)
            .toList();
    if (claims.isEmpty()
        && assertions.isEmpty()
        && selections.isEmpty()
        && additions.stream().noneMatch(added -> added.creation().isPresent()))
      throw SolveInputs.invalid();
    return new LinkEvidence(solver, target, claims, assertions, selections, additions);
  }

  /// Predictions have set semantics and one canonical order.
  private static List<String> sortedNames(JsonValue value) {
    var result = LinkDeclaration.words(value);
    if (!result.equals(result.stream().distinct().sorted(CodePointOrder.INSTANCE).toList()))
      throw SolveInputs.invalid();
    return result;
  }
}
