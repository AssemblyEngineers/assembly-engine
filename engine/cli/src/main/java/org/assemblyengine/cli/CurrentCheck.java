package org.assemblyengine.cli;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.solve.CurrentInputs;
import org.assemblyengine.engine.solve.StaleOrder;

/// A solved envelope can be readable and still be stale, or its lowerer can refuse it. Use the
/// actual lowering pass over the inputs of this job, including the proposals preceding it.
final class CurrentCheck {
  private CurrentCheck() {}

  /// The first prerequisite that failed, and whether an earlier proposal could have made it stale.
  record Blocked(String name, Finding finding, boolean stale) {}

  /// The files supplied by this particular proposal, both when staging and when replaying.
  record Proposal(String element, Set<String> members) {
    /// Only the members of this job can replace a stale answer at this prefix.
    static Proposal of(JsonObject acceptance) {
      var members = new LinkedHashSet<String>();
      for (var file : WorkerResult.members(acceptance)) {
        members.add(WorkerResult.text(file, "member"));
      }
      return new Proposal(WorkerResult.text(acceptance, "element"), members);
    }
  }

  /// One resolved publisher, independent of other entries of the same reference.
  record Input(String target, String reference, String publisher, String member) {
    /// Bind the identities on both sides of the exact proposal that spoiled the input.
    JsonObject evidence(EditorResult before, EditorResult after, Blocked failure) {
      return new JsonObject(
          Map.of(
              "target",
              new JsonString(target),
              "reference",
              new JsonString(reference),
              "publisher",
              new JsonString(publisher),
              "member",
              new JsonString(member),
              "blocked",
              new JsonString(failure.name()),
              "before",
              SolveInputsProof.capture(before, target),
              "after",
              SolveInputsProof.capture(after, target)));
    }
  }

  /// Each marked input can become current at a different point in the batch.
  static List<Input> inputs(EditorResult result, String target) {
    var required =
        CurrentInputs.requirements(
            result.metadata().orElseThrow(), result.bound().orElseThrow().elements(), target);
    var inputs = new ArrayList<Input>();
    for (var read : required) {
      for (String name : read.names()) {
        inputs.add(new Input(target, read.reference(), name, read.member()));
      }
    }
    return List.copyOf(inputs);
  }

  /// Checks one publisher and the chain of digest reads it relies on.
  static Optional<Blocked> failure(EditorResult result, Input input) {
    return check(result, Map.of(input.publisher(), List.of(input.member())));
  }

  static boolean marked(EditorResult.Kind kind) {
    return kind.reads().stream().anyMatch(CurrentCheck::marked);
  }

  private static boolean marked(EditorResult.KindRead read) {
    return read.read() == EditorResult.ReadKind.DIGEST && !read.target().isEmpty();
  }

  /// A mark always needs evidence. Only a named publisher needs lowering. Resolve defaults here but
  /// leave publisher validation to the ordered check, even for an invalid reference.
  static boolean hasPublishers(EditorResult.Kind kind, EditorResult.Element element) {
    return kind.reads().stream()
        .filter(CurrentCheck::marked)
        .map(read -> kind.named(element, read.member()))
        .flatMap(Optional::stream)
        .anyMatch(value -> !(value instanceof JsonArray list) || !list.elements().isEmpty());
  }

  /// Checks only the marked publishers and their prerequisites, in solve order.
  static Optional<Blocked> before(EditorResult result, String target) {
    var metadata = result.metadata().orElseThrow();
    try {
      var element = SolveChanges.element(result, target);
      if (!hasPublishers(SolveInputsProof.kind(metadata, element), element)) {
        return Optional.empty();
      }
      var required = new LinkedHashMap<String, List<String>>();
      for (var input : inputs(result, target)) {
        required.computeIfAbsent(input.publisher(), _ -> new ArrayList<>()).add(input.member());
      }
      return check(result, required);
    } catch (IllegalArgumentException invalid) {
      return Optional.of(new Blocked(target, refusal(target, invalid), false));
    }
  }

  /// Keep the input's name in the reason and the reader's name on the finding.
  static Finding refusal(String target, IllegalArgumentException invalid) {
    CommandLog.refused("an input of a solve cannot be verified", invalid);
    return Finding.Named.refused(
        Place.NONE, target, Objects.toString(invalid.getMessage(), "unverified input"));
  }

  /// The first failed prerequisite is chosen in solve order across all named publishers.
  private static Optional<Blocked> check(EditorResult result, Map<String, List<String>> required) {
    if (required.isEmpty()) return Optional.empty();
    for (String name : prerequisites(result, required.keySet())) {
      var element = SolveChanges.element(result, name);
      var blocked = check(result, element, required.getOrDefault(name, List.of()));
      if (blocked.isPresent()) return blocked;
    }
    return Optional.empty();
  }

  private static List<String> prerequisites(EditorResult result, Set<String> publishers) {
    return StaleOrder.of(result.bound().orElseThrow().elements(), result.metadata().orElseThrow())
        .prerequisites(publishers);
  }

  /// A present file can be stale even when the lowerer would otherwise accept its payload.
  private static Optional<Blocked> check(
      EditorResult result, EditorResult.Element element, List<String> required) {
    String name = element.name();
    for (String member : required) {
      var state = element.solved().get(member);
      if (state == EditorResult.SolveState.CURRENT) continue;
      var cause =
          state == EditorResult.SolveState.STALE
              ? Cause.STALE
              : state == EditorResult.SolveState.ABSENT ? Cause.ABSENT : Cause.INVALID;
      var finding = new Finding.Named(Code.SOLVED_DATA, cause, Place.NONE, name);
      return Optional.of(new Blocked(name, finding, cause == Cause.STALE));
    }
    for (var finding : result.blocking().findings()) {
      if (finding instanceof Finding.Named named
          && name.equals(named.name())
          && (named.code() == Code.SOLVED_DATA || named.code() == Code.LOWERING)) {
        return Optional.of(new Blocked(name, named, named.cause() == Cause.STALE));
      }
    }
    if (element.cells().isEmpty()) {
      return Optional.of(
          new Blocked(
              name, Finding.Named.refused(Place.NONE, name, "cannot verify lowering"), false));
    }
    return Optional.empty();
  }

  /// A publisher can replace its own stale answer and spoil a verified input of that answer in the
  /// same edit. In that case the reader never sees the entire chain current.
  static boolean spoiled(
      EditorResult before, EditorResult after, Input input, Blocked blocked, Proposal proposal) {
    if (!blocked.stale() || !inputs(before, input.target()).contains(input)) return false;
    var previous = failure(before, input);
    if (previous.isEmpty()) return true;
    String publisher = input.publisher();
    if (!previous.orElseThrow().stale()
        || !previous.orElseThrow().name().equals(publisher)
        || !proposal.element().equals(publisher)
        || !proposal.members().contains(input.member())
        || SolveChanges.element(after, publisher).solved().get(input.member())
            != EditorResult.SolveState.CURRENT) return false;
    var prior = prerequisiteInputs(before, publisher, blocked.name());
    for (var prerequisite : prerequisiteInputs(after, publisher, blocked.name())) {
      if (prior.contains(prerequisite)
          && failure(before, prerequisite).isEmpty()
          && failure(after, prerequisite)
              .filter(Blocked::stale)
              .map(Blocked::name)
              .filter(blocked.name()::equals)
              .isPresent()) return true;
    }
    return false;
  }

  /// The first blocker may be beyond an intermediate reader. Match the exact marked edge on the
  /// publisher's chain in both captures, including its required solved member.
  private static Set<Input> prerequisiteInputs(
      EditorResult result, String publisher, String blocked) {
    var required = new LinkedHashSet<Input>();
    for (String reader : prerequisites(result, Set.of(publisher))) {
      for (var input : inputs(result, reader)) {
        if (input.publisher().equals(blocked)) required.add(input);
      }
    }
    return required;
  }

  /// Reproduce the transition at the exact proposal that caused it. A preexisting stale input
  /// cannot justify skipping a reader, even when the final site is still stale.
  static void verifyDeferred(EditorResult before, EditorResult after, JsonObject acceptance) {
    var deferred = acceptance.members().get("deferred");
    if (!(deferred instanceof JsonArray rows) || rows.elements().isEmpty()) {
      throw new IllegalArgumentException("invalid deferred inputs");
    }
    var proposal = Proposal.of(acceptance);
    for (var row : rows.elements()) {
      if (!(row instanceof JsonObject proof))
        throw new IllegalArgumentException("invalid deferral");
      String target = WorkerResult.text(proof, "target");
      var input =
          new Input(
              target,
              WorkerResult.text(proof, "reference"),
              WorkerResult.text(proof, "publisher"),
              WorkerResult.text(proof, "member"));
      var failure = failure(after, input);
      if (!inputs(after, target).contains(input)
          || failure.isEmpty()
          || !spoiled(before, after, input, failure.orElseThrow(), proposal)
          || !proof.equals(input.evidence(before, after, failure.orElseThrow()))) {
        throw new IllegalArgumentException(
            "changed deferral of " + target + " on " + input.publisher());
      }
    }
  }

  /// A mark's absence is evidence too. Reject a missing proof or a newly applicable mark.
  static void verify(
      EditorResult result,
      EditorResult.SolvedBinding binding,
      String target,
      JsonObject acceptance) {
    var blocked = before(result, target);
    if (blocked.isPresent()) {
      throw new IllegalArgumentException(blocked.orElseThrow().finding().message());
    }
    var expected = Optional.ofNullable(acceptance.members().get("currentInputs"));
    if (!CurrentInputs.answers(binding, WorkerBinding.local(target)).equals(expected)) {
      throw new IllegalArgumentException("changed current inputs of " + target);
    }
  }
}
