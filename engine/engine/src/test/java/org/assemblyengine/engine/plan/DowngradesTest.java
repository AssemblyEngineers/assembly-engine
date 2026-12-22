package org.assemblyengine.engine.plan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.FindingCells;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.language.Site;
import org.assemblyengine.engine.language.SiteCheck;
import org.junit.jupiter.api.Test;

/// Pins what a site's `downgrade` blocks make of a plan's findings, for what the plan cases cannot
/// reach: no fixture kind has both a seam and a support condition, so no case downgrades two
/// findings of one element.
class DowngradesTest {
  private static final Place.Position FLOOR = new Place.Position("floor.ae", 1, 7);

  /// The floor's `AE4170` and `AE4171`, raised in that order.
  static final List<Finding> RAISED =
      List.of(
          new Finding.Named(Code.PHYSICAL_SEAM, Cause.OPEN_SEAM, FLOOR, "floor"),
          new Finding.Named(Code.PHYSICAL_SUPPORT, Cause.UNMET_SUPPORT, FLOOR, "floor"));

  /// The `downgrades.json` of a plan that downgrades both of the floor's findings.
  static final String BOTH =
      "{\"downgrades\":["
          + "{\"cause\":\"open_seam\",\"code\":\"AE4170\",\"element\":\"floor\",\"reason\":\"seam\"},"
          + "{\"cause\":\"unmet_support\",\"code\":\"AE4171\",\"element\":\"floor\","
          + "\"reason\":\"support\"}]}";

  /// A site of the floor alone with a `downgrade` block for each of its findings, the one for
  /// `AE4171` written first.
  static Site bothDowngraded() {
    return new Site(
        "minecraft:overworld",
        PlanData.BOUNDS,
        List.of(),
        List.of(),
        List.of(),
        List.of(),
        Map.of(),
        List.of(
            new Site.Downgrade("floor", "AE4171", "support", new Place.Position("d.ae", 2, 10)),
            new Site.Downgrade("floor", "AE4170", "seam", new Place.Position("d.ae", 7, 10))));
  }

  @Test
  void writesBothFindingsOfOneElementInOrderOfCodeWhateverOrderTheBlocksAreIn() {
    // The entries are ordered by element and then code, and each has the finding's code, cause and
    // element and the block's reason.
    Downgrades downgrades = Downgrades.of(bothDowngraded(), RAISED);

    assertEquals(
        BOTH,
        new String(CanonicalJson.write(downgrades.file().orElseThrow()), StandardCharsets.UTF_8));

    // Both are downgraded, so nothing blocks, and both are still published.
    assertFalse(downgrades.blocking());
    assertEquals(SiteCheck.orderedByMessage(RAISED), downgrades.findings());
    assertEquals(Set.copyOf(RAISED), downgrades.downgraded());
  }

  @Test
  void writesOneEntryForTheFindingsOfOneElementAndCodeAndDowngradesEach() {
    // An element has a finding of `AE4173` for each label of its spans that nothing carries.
    List<Finding> raised = List.of(uncarried("the far end"), uncarried("the middle"));
    var site =
        new Site(
            "minecraft:overworld",
            PlanData.BOUNDS,
            List.of(),
            List.of(),
            List.of(),
            List.of(),
            Map.of(),
            List.of(new Site.Downgrade("floor", "AE4173", "span", FLOOR)));

    Downgrades downgrades = Downgrades.of(site, raised);

    assertFalse(downgrades.blocking());
    assertEquals(Set.copyOf(raised), downgrades.downgraded());
    assertEquals(raised, downgrades.findings());
    assertEquals(
        "{\"downgrades\":[{\"cause\":\"uncarried\",\"code\":\"AE4173\",\"element\":\"floor\","
            + "\"reason\":\"span\"}]}",
        new String(CanonicalJson.write(downgrades.file().orElseThrow()), StandardCharsets.UTF_8));
  }

  private static Finding uncarried(String label) {
    return new Finding.Named(
        Code.PHYSICAL_UNCARRIED_SPAN,
        Cause.UNCARRIED,
        FLOOR,
        "floor",
        new FindingCells(List.of(new FindingCells.Cell(0, 0, 0)), 0),
        label);
  }

  @Test
  void blocksOnTheFindingThatIsNotDowngraded() {
    // Only the seam is downgraded, so the support finding blocks.
    var site =
        new Site(
            "minecraft:overworld",
            PlanData.BOUNDS,
            List.of(),
            List.of(),
            List.of(),
            List.of(),
            Map.of(),
            List.of(new Site.Downgrade("floor", "AE4170", "seam", FLOOR)));

    Downgrades downgrades = Downgrades.of(site, RAISED);

    assertTrue(downgrades.blocking());
    assertEquals(Set.of(RAISED.getFirst()), downgrades.downgraded());
    assertEquals(
        "{\"downgrades\":[{\"cause\":\"open_seam\",\"code\":\"AE4170\",\"element\":\"floor\","
            + "\"reason\":\"seam\"}]}",
        new String(CanonicalJson.write(downgrades.file().orElseThrow()), StandardCharsets.UTF_8));
  }
}
