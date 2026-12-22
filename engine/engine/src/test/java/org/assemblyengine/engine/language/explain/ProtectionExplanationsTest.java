package org.assemblyengine.engine.language.explain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.editor.Explanation;
import org.junit.jupiter.api.Test;

/// The advice for a name in `allows` that no element has.
class ProtectionExplanationsTest {
  private static final String DESIGN =
      """
      protection bore {
        box = { min = [0, 0, 0] max = [1, 1, 1] }
        allows = [shatf]
      }

      cells shaft {
        box = { min = [0, 0, 0] max = [1, 1, 1] }
        block = "minecraft:stone"
      }
      """;

  @Test
  void aMisspelledNameIsNamedAndReplacedByTheElementNearestIt() {
    var finding =
        new Finding.Named(
            Code.PROTECTION,
            Cause.UNKNOWN_ELEMENT,
            new Place.Position("guarded.ae", 3, 13),
            "bore");
    var result =
        new EditorResult(
            List.of(),
            Map.of("guarded.ae", new EditorResult.Source(DESIGN.getBytes(StandardCharsets.UTF_8))),
            List.of(),
            Optional.empty(),
            Optional.empty(),
            Optional.empty(),
            new EditorResult.Status(
                new EditorResult.Stored.Unselected(),
                new EditorResult.Stored.Unselected(),
                List.of()));

    Explanation explanation = new Explainer(result).explain(finding);

    assertTrue(explanation.summary().contains("lets `shatf` through"), explanation.summary());
    var fix = explanation.fixes().getFirst();
    assertEquals("Change `shatf` to `shaft`", fix.title());
    assertEquals("shaft", fix.edits().getFirst().text());
  }
}
