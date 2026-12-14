package org.assemblyengine.build;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

/// Checks which of the links found under the walked trees a gate's roots select.
class SymbolicLinksTest {
  private static final List<String> TREES = List.of("inputs", "engine/conformance/fixtures");

  @Test
  void aRootSelectsItselfAndWhatLiesUnderIt() {
    List<String> links =
        List.of(
            "inputs/records",
            "inputs/records/list.txt",
            "inputs/records-old/list.txt",
            "inputs/checks.txt");

    assertEquals(
        List.of("inputs/records", "inputs/records/list.txt"),
        SymbolicLinks.select(links, TREES, List.of("inputs/records")));
    assertEquals(
        List.of("inputs/records/list.txt"),
        SymbolicLinks.select(links, TREES, List.of("inputs/records/list.txt")));
  }

  @Test
  void aRootOutsideEveryWalkedTreeFailsInsteadOfSelectingNothing() {
    var failure =
        assertThrows(
            IllegalArgumentException.class,
            () -> SymbolicLinks.select(List.of(), TREES, List.of("inputs/records", "engine/src")));

    assertTrue(failure.getMessage().contains("engine/src"), failure.getMessage());
    assertThrows(
        IllegalArgumentException.class,
        () -> SymbolicLinks.select(List.of(), TREES, List.of("inputs-extra")));
  }
}
