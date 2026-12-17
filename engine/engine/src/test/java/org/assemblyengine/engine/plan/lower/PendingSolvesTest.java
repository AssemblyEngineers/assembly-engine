package org.assemblyengine.engine.plan.lower;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Map;
import java.util.Set;
import java.util.SortedMap;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Finding.Propagation;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.language.Site;
import org.assemblyengine.engine.plan.compose.Lowered;
import org.assemblyengine.engine.plan.compose.Lowered.Unresolved;
import org.junit.jupiter.api.Test;

/// Pins which propagated dependencies wait for solves alone. The settling state is built by hand: a
/// dependent whose own lowerer made a refused read while its prerequisite waits for a solve is a
/// state the rule covers, though the lowering order never calls such a dependent's lowerer.
class PendingSolvesTest {
  @Test
  void aDependencyWhoseFailedPrerequisitesWaitForSolvesAloneIsPending() {
    SortedMap<String, Lowered> lowered = waitingOnRoute();

    PendingSolves.mark(lowered, dependencies(), Set.of());

    assertEquals(Propagation.PENDING_SOLVE, propagation(lowered, "gap"));
    assertEquals(Propagation.PENDING_SOLVE, propagation(lowered, "tie"));
  }

  @Test
  void aReadItsOwnLowererRefusedKeepsTheDependencyAndItsDependentsErrors() {
    SortedMap<String, Lowered> lowered = waitingOnRoute();

    PendingSolves.mark(lowered, dependencies(), Set.of("gap"));

    assertEquals(Propagation.FAILED, propagation(lowered, "gap"));
    assertEquals(Propagation.FAILED, propagation(lowered, "tie"));
  }

  // `route` waits for its first solve, `gap` names it, and `tie` names `gap`.
  private static SortedMap<String, Lowered> waitingOnRoute() {
    var lowered = new TreeMap<String, Lowered>();
    lowered.put("gap", Unresolved.dependency(element("gap")));
    lowered.put("route", new Unresolved(element("route"), Cause.ABSENT));
    lowered.put("tie", Unresolved.dependency(element("tie")));
    return lowered;
  }

  private static SortedMap<String, SortedSet<String>> dependencies() {
    var dependencies = new TreeMap<String, SortedSet<String>>();
    dependencies.put("gap", new TreeSet<>(Set.of("route")));
    dependencies.put("route", new TreeSet<>());
    dependencies.put("tie", new TreeSet<>(Set.of("gap")));
    return dependencies;
  }

  private static Site.Extension element(String name) {
    return new Site.Extension(
        name, new Place.Position(name + ".ae", 1, 7), "fixture.test", "route", Map.of(), Map.of());
  }

  private static Propagation propagation(SortedMap<String, Lowered> lowered, String name) {
    return ((Unresolved) lowered.get(name)).propagation();
  }
}
