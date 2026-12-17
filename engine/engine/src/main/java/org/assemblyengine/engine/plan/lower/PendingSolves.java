package org.assemblyengine.engine.plan.lower;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.SortedMap;
import java.util.SortedSet;
import java.util.TreeMap;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.Finding.Propagation;
import org.assemblyengine.engine.plan.compose.Lowered;
import org.assemblyengine.engine.plan.compose.Lowered.Unresolved;

/// Finds the propagated dependencies that wait for solves alone, so their findings are pending
/// rather than errors. The failed prerequisites of a dependency are the element's dependencies that
/// are unresolved, not every element its design names, and a read its own lowerer made that refused
/// the element is a reason of its own, which no solve removes.
final class PendingSolves {
  private final SortedMap<String, Lowered> lowered;
  private final SortedMap<String, SortedSet<String>> dependencies;
  private final Set<String> readRefused;
  // Whether each element looked at so far waits for solves alone, by name.
  private final SortedMap<String, Boolean> waiting = new TreeMap<>(CodePointOrder.INSTANCE);

  /// A marking of the settled elements, with no answer yet.
  private PendingSolves(
      SortedMap<String, Lowered> lowered,
      SortedMap<String, SortedSet<String>> dependencies,
      Set<String> readRefused) {
    this.lowered = lowered;
    this.dependencies = dependencies;
    this.readRefused = readRefused;
  }

  /// Marks each propagated dependency that waits for solves alone with [Propagation#PENDING_SOLVE].
  ///
  /// @param lowered what each element lowered to, by name, which this changes in place
  /// @param dependencies the dependencies of each element, by name
  /// @param readRefused the elements whose own lowerer made a read that refused them
  static void mark(
      SortedMap<String, Lowered> lowered,
      SortedMap<String, SortedSet<String>> dependencies,
      Set<String> readRefused) {
    var marking = new PendingSolves(lowered, dependencies, readRefused);
    for (Map.Entry<String, Lowered> entry : lowered.entrySet()) {
      if (entry.getValue() instanceof Unresolved unresolved
          && unresolved.propagation() == Propagation.FAILED
          && marking.propagatedFromSolves(entry.getKey())) {
        entry.setValue(
            new Unresolved(
                unresolved.element(),
                unresolved.causes(),
                unresolved.reason(),
                Propagation.PENDING_SOLVE));
      }
    }
  }

  /// Whether every failed prerequisite of a propagated dependency waits for a solve alone, and its
  /// own lowerer made no read that refused it.
  private boolean propagatedFromSolves(String name) {
    if (readRefused.contains(name)) {
      return false;
    }

    List<String> failed =
        Objects.requireNonNull(dependencies.get(name), "every element has its dependencies")
            .stream()
            .filter(dependency -> lowered.get(dependency) instanceof Unresolved)
            .toList();
    return !failed.isEmpty() && failed.stream().allMatch(this::waitsForSolve);
  }

  /// Whether each cause of an unresolved element is a solve it waits for, or a dependency
  /// propagated from such elements alone.
  private boolean waitsForSolve(String name) {
    Boolean known = waiting.get(name);
    if (known != null) {
      return known;
    }

    // An element in a cycle has the cause `cycle`, so no answer depends on itself; the guard keeps
    // that from being an assumption.
    waiting.put(name, false);
    boolean waits =
        lowered.get(name) instanceof Unresolved unresolved
            && unresolved.causes().stream()
                .allMatch(cause ->
                    Code.SOLVED_DATA.pendingCauses().contains(cause)
                        || (cause == Cause.DEPENDENCY
                            && unresolved.propagation() != Propagation.NONE
                            && propagatedFromSolves(name)));
    waiting.put(name, waits);
    return waits;
  }
}
