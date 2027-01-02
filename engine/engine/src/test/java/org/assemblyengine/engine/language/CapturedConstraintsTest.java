package org.assemblyengine.engine.language;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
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

  @Test
  void replaysLibraryProtectionOnlyWithinItsVisibleScope() {
    var sources =
        Map.of(
            "world.ae", source("world hall { format = 2 language = 1 }"),
            "bay/assembly.ae",
                source(
                    "assembly bay { dimension = \"minecraft:overworld\" bounds = { min = [0, 0, 0]"
                        + " max = [1, 1, 1] } }"),
            ".ae-world/libraries/one/defs.ae",
                source("template protection rule { box = { at = [0, 0, 0] size = [1, 1, 1] } }"),
            "bay/main.ae", source("protection edge = rule"),
            "bay/other.ae",
                source("template chime tone(note) { pitch = $note }\nchime bell = tone(note = 1)"));
    var constraints =
        new EditorResult.SiteConstraints(
            new EditorResult.Box(0, 0, 0, 1, 1, 1),
            Map.of("edge", new EditorResult.Box(0, 0, 0, 0, 0, 0)));
    assertTrue(CapturedConstraints.match(sources, constraints));
    var misplaced = new java.util.LinkedHashMap<>(sources);
    misplaced.put(".ae-world/libraries/two/main.ae", misplaced.remove("bay/main.ae"));
    assertFalse(CapturedConstraints.match(misplaced, constraints));
  }

  @Test
  void aCaptureIsOfTheSourcesOnlyWithTheNamesTheirProtectionsAllow() {
    var sources =
        Map.of(
            "site.ae", source("site town { bounds = { min = [0, 0, 0] max = [9, 9, 9] } }"),
            "a.ae",
                source(
                    "protection alpha { box = { min = [1, 1, 1] max = [2, 2, 2] } allows = [shaft]"
                        + " }"));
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

    assertTrue(CapturedConstraints.match(sources, allowing(bounds, alpha, "shaft")));
    assertFalse(CapturedConstraints.match(sources, allowing(bounds, alpha, "floor")));
    assertFalse(
        CapturedConstraints.match(
            sources, new EditorResult.SiteConstraints(bounds, Map.of("alpha", alpha))));
  }

  private static EditorResult.SiteConstraints allowing(
      EditorResult.Box bounds, EditorResult.Box alpha, String element) {
    return new EditorResult.SiteConstraints(
        bounds,
        Map.of("alpha", alpha),
        Optional.empty(),
        Optional.empty(),
        Map.of("alpha", Set.of(element)));
  }

  private static EditorResult.Source source(String text) {
    return new EditorResult.Source(text.getBytes(StandardCharsets.UTF_8));
  }
}
