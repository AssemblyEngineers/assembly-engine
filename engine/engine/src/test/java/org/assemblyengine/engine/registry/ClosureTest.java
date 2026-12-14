package org.assemblyengine.engine.registry;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/// The closure a component's class loader looks through: every component a chain of `requires`
/// members leads to, once, and never the component itself.
class ClosureTest {
  private static Set<String> closure(String id, Map<String, List<String>> requires) {
    return Closure.of(id, requires::get);
  }

  @Test
  void aComponentThatRequiresNothingHasAnEmptyClosure() {
    assertEquals(Set.of(), closure("a", Map.of("a", List.of())));
  }

  // A closure of the listed ids alone, or of their own lists, would miss the third step.
  @Test
  void aChainIsFollowedToItsEnd() {
    var requires =
        Map.of("a", List.of("b"), "b", List.of("c"), "c", List.of("d"), "d", List.<String>of());

    assertEquals(Set.of("b", "c", "d"), closure("a", requires));
    assertEquals(Set.of("c", "d"), closure("b", requires));
  }

  // The two are joined, but only `a` names `b`.
  @Test
  void aRequirementIsNotFollowedBackwards() {
    var requires = Map.of("a", List.of("b"), "b", List.<String>of());

    assertEquals(Set.of("b"), closure("a", requires));
    assertEquals(Set.of(), closure("b", requires));
  }

  @Test
  void aComponentTwoChainsLeadToIsInTheClosureOnce() {
    var requires =
        Map.of(
            "apex", List.of("left", "right"),
            "left", List.of("base"),
            "right", List.of("base"),
            "base", List.<String>of());

    assertEquals(Set.of("left", "right", "base"), closure("apex", requires));
  }

  @Test
  void aCycleEndsAndLeavesEachMemberInTheClosureOfTheOthersButNotItsOwn() {
    var requires = Map.of("bay", List.of("cove"), "cove", List.of("dock"), "dock", List.of("bay"));

    assertEquals(Set.of("cove", "dock"), closure("bay", requires));
    assertEquals(Set.of("dock", "bay"), closure("cove", requires));
    assertEquals(Set.of("bay", "cove"), closure("dock", requires));
  }

  @Test
  void aComponentThatRequiresAMemberOfACycleHasAllItsMembers() {
    var requires =
        Map.of(
            "outer", List.of("north"),
            "north", List.of("south"),
            "south", List.of("north"));

    assertEquals(Set.of("north", "south"), closure("outer", requires));
  }

  @Test
  void aComponentThatRequiresTwoOfAChainHasTheChainOnce() {
    var requires = Map.of("a", List.of("b", "c"), "b", List.of("c"), "c", List.<String>of());

    assertEquals(Set.of("b", "c"), closure("a", requires));
  }
}
