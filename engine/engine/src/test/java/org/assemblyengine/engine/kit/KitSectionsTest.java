package org.assemblyengine.engine.kit;

import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;

import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.engine.editor.KitSection;
import org.junit.jupiter.api.Test;

/// The blocks of a section, as the request that shows one is answered.
class KitSectionsTest {
  @Test
  void cellsOfOneStateShareOneObjectSoThatAReplyIsNoLargerInMemoryThanItsStates() {
    // Two roles of one state, so that sharing by role alone would not do.
    String kit =
        """
        kit k {
          version = 1
          roles = {
            a = "minecraft:stone"
            b = "minecraft:stone"
          }
          legend = {
            a = a
            b = b
          }
        }

        section s {
          bay = 1
          at = [0, 0]
          rows = ["ab", "ba"]
        }
        """;

    var shown = assertInstanceOf(KitSection.Shown.class, KitSections.show(kit, "s", null));
    var rows = shown.rows().elements();
    Object first = ((JsonArray) rows.get(0)).elements().get(0);

    for (var row : rows) {
      for (var cell : ((JsonArray) row).elements()) {
        assertSame(first, cell);
      }
    }
  }
}
