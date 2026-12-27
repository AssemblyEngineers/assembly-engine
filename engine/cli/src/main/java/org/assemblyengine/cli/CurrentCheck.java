package org.assemblyengine.cli;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.assemblyengine.canonical.json.JsonObject;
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

  static boolean marked(EditorResult.Kind kind) {
    return kind.reads().stream()
        .anyMatch(read -> read.read() == EditorResult.ReadKind.DIGEST && !read.target().isEmpty());
  }

  /// Checks only the marked publishers and their prerequisites, in solve order.
  static Optional<Blocked> before(EditorResult result, String target) {
    var elements = result.bound().orElseThrow().elements();
    var metadata = result.metadata().orElseThrow();
    try {
      if (!marked(SolveInputsProof.kind(metadata, SolveChanges.element(result, target)))) {
        return Optional.empty();
      }
      var requirements = CurrentInputs.requirements(metadata, elements, target);
      var required = new LinkedHashMap<String, List<String>>();
      for (var read : requirements) {
        for (String name : read.names()) {
          required.computeIfAbsent(name, _ -> new ArrayList<>()).add(read.member());
        }
      }
      if (required.isEmpty()) return Optional.empty();
      var graph = StaleOrder.of(elements, metadata);
      for (String name : graph.prerequisites(required.keySet())) {
        var element = SolveChanges.element(result, name);
        var blocked = check(result, element, required.getOrDefault(name, List.of()));
        if (blocked.isPresent()) return blocked;
      }
      return Optional.empty();
    } catch (IllegalArgumentException invalid) {
      return Optional.of(
          new Blocked(
              target,
              Finding.Named.refused(
                  Place.NONE, target, Objects.toString(invalid.getMessage(), "unverified input")),
              false));
    }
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

  /// Reproduce the transition at the exact proposal that caused it. A preexisting stale input
  /// cannot justify skipping a reader, even when the final site is still stale.
  static void verifyDeferred(EditorResult before, EditorResult after, JsonObject deferred) {
    for (var entry : deferred.members().entrySet()) {
      String target = entry.getKey();
      if (!(entry.getValue() instanceof JsonObject inputs)) {
        throw new IllegalArgumentException("invalid deferred inputs of " + target);
      }
      SolveInputsProof.check(before, target, inputs);
      var failure = before(after, target);
      if (before(before, target).isPresent()
          || failure.isEmpty()
          || !failure.orElseThrow().stale()) {
        throw new IllegalArgumentException("changed deferral of " + target);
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
    if (!CurrentInputs.answers(binding, target).equals(expected)) {
      throw new IllegalArgumentException("changed current inputs of " + target);
    }
  }
}
