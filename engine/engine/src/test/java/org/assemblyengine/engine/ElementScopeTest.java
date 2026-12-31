package org.assemblyengine.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.List;
import org.assemblyengine.engine.layout.ElementScope;
import org.assemblyengine.extension.api.Name;
import org.junit.jupiter.api.Test;

/// Pins local extension names and the stricter spelling required for persisted identities.
class ElementScopeTest {
  private final ElementScope scope = ElementScope.of("bay");

  @Test
  void bindsBothSpellingsToOneElementAndKeepsPublishedNamesLocal() {
    assertEquals("bay.part_2", scope.qualify("part_2"));
    assertEquals("bay.part_2", scope.qualify("bay.part_2"));
    assertEquals("part_2", scope.local("part_2"));
    assertEquals(new Name("part_2"), new Name(scope.local("bay.part_2")));
    assertEquals("bay.part_2", scope.requireFull("bay.part_2"));
    assertThrows(IllegalArgumentException.class, () -> new Name("bay.part_2"));
    assertThrows(IllegalArgumentException.class, () -> scope.requireFull("part_2"));
  }

  @Test
  void rejectsForeignAndMalformedNamesWithoutSearching() {
    for (String name :
        List.of(
            "other.part",
            "bay_2.part",
            "hall.bay.part",
            "bay.",
            ".part",
            "bay..part",
            "bay.Part",
            "bay.2",
            "part ",
            "part/a",
            "")) {
      assertThrows(IllegalArgumentException.class, () -> scope.local(name), name);
      assertThrows(IllegalArgumentException.class, () -> scope.qualify(name), name);
      assertThrows(IllegalArgumentException.class, () -> scope.requireFull(name), name);
    }
    assertThrows(IllegalArgumentException.class, () -> ElementScope.of("shared"));
    assertThrows(IllegalArgumentException.class, () -> ElementScope.of("hall.bay"));
  }
}
