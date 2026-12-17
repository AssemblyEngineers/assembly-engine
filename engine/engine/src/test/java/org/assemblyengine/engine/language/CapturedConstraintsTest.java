package org.assemblyengine.engine.language;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.Map;
import org.assemblyengine.engine.editor.EditorResult;
import org.junit.jupiter.api.Test;

/// Compares captured site geometry with the design sources that supplied it.
class CapturedConstraintsTest {
  private static final int WORLD_MINIMUM = 0;
  private static final int WORLD_MAXIMUM = 9;
  private static final int ALPHA_MINIMUM = 1;
  private static final int ALPHA_MAXIMUM = 2;
  private static final int BETA_MINIMUM = 3;
  private static final int BETA_MAXIMUM = 4;

  @Test
  void comparesBoundsAndProtectionsAgainstEveryCapturedSource() {
    var sources =
        Map.of(
            "site.ae", source("site town { bounds = { min = [0, 0, 0] max = [9, 9, 9] } }"),
            "a.ae", source("protection alpha { box = { min = [1, 1, 1] max = [2, 2, 2] } }"),
            "b.ae", source("protection beta { box = { min = [3, 3, 3] max = [4, 4, 4] } }"));
    var bounds =
        new EditorResult.Box(
            WORLD_MINIMUM,
            WORLD_MINIMUM,
            WORLD_MINIMUM,
            WORLD_MAXIMUM,
            WORLD_MAXIMUM,
            WORLD_MAXIMUM);
    var alpha =
        new EditorResult.Box(
            ALPHA_MINIMUM,
            ALPHA_MINIMUM,
            ALPHA_MINIMUM,
            ALPHA_MAXIMUM,
            ALPHA_MAXIMUM,
            ALPHA_MAXIMUM);
    var beta =
        new EditorResult.Box(
            BETA_MINIMUM, BETA_MINIMUM, BETA_MINIMUM, BETA_MAXIMUM, BETA_MAXIMUM, BETA_MAXIMUM);
    assertTrue(
        CapturedConstraints.match(
            sources,
            new EditorResult.SiteConstraints(bounds, Map.of("alpha", alpha, "beta", beta))));
    assertFalse(
        CapturedConstraints.match(
            sources,
            new EditorResult.SiteConstraints(alpha, Map.of("alpha", alpha, "beta", beta))));
    assertFalse(
        CapturedConstraints.match(
            sources,
            new EditorResult.SiteConstraints(bounds, Map.of("alpha", beta, "beta", alpha))));
  }

  private static EditorResult.Source source(String text) {
    return new EditorResult.Source(text.getBytes(StandardCharsets.UTF_8));
  }
}
