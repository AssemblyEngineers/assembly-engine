package org.assemblyengine.engine.plan.lower;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.SortedMap;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.junit.jupiter.api.Test;

/// Pins that the settler works out what an element depends on only when a cell asks, and once per
/// element, by counting the closures built rather than timing a plan.
class SettlerReachTest {
  private static final int CHAIN = 2000;

  // Each element depends on the one before it.
  private static SortedMap<String, SortedSet<String>> chain() {
    var dependencies = new TreeMap<String, SortedSet<String>>(CodePointOrder.INSTANCE);
    for (int i = 0; i < CHAIN; i++) {
      var on = new TreeSet<String>(CodePointOrder.INSTANCE);
      if (i > 0) {
        on.add(name(i - 1));
      }
      dependencies.put(name(i), on);
    }

    return dependencies;
  }

  private static String name(int index) {
    return String.format("e%05d", index);
  }

  @Test
  void aChainOfElementsBuildsNoClosureUntilACellAsks() {
    var reach = new Settler.Reach(chain());

    assertEquals(0, reach.built());
  }

  @Test
  void eachClosureIsBuiltOnceHoweverOftenItIsAsked() {
    var reach = new Settler.Reach(chain());

    for (int round = 0; round < 3; round++) {
      for (int i = 0; i < CHAIN; i += 100) {
        assertTrue(reach.dependsOn(name(i), name(0)) || i == 0);
        assertFalse(reach.dependsOn(name(0), name(i)));
      }
    }

    // 20 elements asked, and element 0 as the dependency asked about, built once each.
    assertEquals(20, reach.built());
  }
}
