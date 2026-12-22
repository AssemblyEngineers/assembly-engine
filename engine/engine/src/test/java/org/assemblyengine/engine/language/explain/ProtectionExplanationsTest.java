package org.assemblyengine.engine.language.explain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.FindingCatalog;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.editor.Explanation;
import org.assemblyengine.engine.language.Formatter;
import org.junit.jupiter.api.Test;

/// The advice for a name in `allows` that no element has, which may be misspelled or may be the
/// name of an element that is gone.
class ProtectionExplanationsTest {
  private static final String REMEDY = FindingCatalog.entry(Code.PROTECTION).orElseThrow().remedy();

  @Test
  void aNearNameIsOfferedWithoutBeingPreferred() {
    String design = design("allows = [north_tunnel]", "south_tunnel");

    Explanation explanation = explain(design, "north_tunnel");

    assertTrue(explanation.summary().contains("misspelled"), explanation.summary());
    assertTrue(explanation.summary().contains("may be gone"), explanation.summary());
    assertEquals(List.of("Change `north_tunnel` to `south_tunnel`"), titles(explanation));
    assertFalse(explanation.fixes().getFirst().preferred());
    assertEquals("south_tunnel", explanation.fixes().getFirst().edits().getFirst().text());
    var steps = steps(explanation);
    assertTrue(steps.getFirst().contains("lets `south_tunnel` write"), steps.toString());
    assertTrue(steps.getLast().contains("remove `allows`"), steps.toString());
    assertTrue(steps.getLast().contains("remove the protection"), steps.toString());
  }

  @Test
  void aNameTheListHoldsIsNotProposedAndTheRemedyStays() {
    for (String listed : List.of("lane_a", "\"lane_a\"")) {
      String design = design("allows = [" + listed + ", lane_b]", "lane_a");

      Explanation explanation = explain(design, "lane_b");

      assertEquals(List.of("Remove `lane_b` from `allows`"), titles(explanation));
      assertFalse(explanation.fixes().getFirst().preferred());
      assertTrue(steps(explanation).contains(REMEDY), steps(explanation).toString());
    }
  }

  @Test
  void aNearNameAndTheRemovalAreOfferedSideBySide() {
    String design = design("allows = [lane_c, shaft]", "lane_a");

    Explanation explanation = explain(design, "lane_c");

    assertEquals(
        List.of("Change `lane_c` to `lane_a`", "Remove `lane_c` from `allows`"),
        titles(explanation));
    assertTrue(explanation.fixes().stream().noneMatch(Explanation.Fix::preferred));
  }

  @Test
  void anOnlyNameWithNoNearOneHasNoEditAndKeepsTheRemedy() {
    String design = design("allows = [nothing_like_it]", "shaft");

    Explanation explanation = explain(design, "nothing_like_it");

    assertEquals(List.of(), explanation.fixes());
    assertTrue(steps(explanation).contains(REMEDY), steps(explanation).toString());
    assertTrue(steps(explanation).getFirst().contains("cannot be empty"));
  }

  @Test
  void theRemovalLeavesAListThatParsesWithItsCommentsKept() {
    String list =
        """
        allows = [ # the bores
            gone_first, # first
            kept, # and
            # between
            gone_middle
            , gone_last # last
          ]\
        """;
    // Each removal takes the name and one comma, and leaves every space, comment and line break.
    var removals =
        List.of(
            new Removal("gone_first", list.replace("gone_first,", "")),
            new Removal(
                "gone_middle",
                list.replace("gone_middle", "").replace(", gone_last", " gone_last")),
            new Removal("gone_last", list.replace(", gone_last", " ")));

    for (Removal removal : removals) {
      String design = design(list, "kept");
      Explanation explanation = explain(design, removal.name());
      String edited = applied(design, explanation.fixes().getLast());

      assertEquals(design(removal.left(), "kept"), edited);
      assertInstanceOf(
          Outcome.Done.class,
          Formatter.format("guarded.ae", edited.getBytes(StandardCharsets.UTF_8)),
          edited);
    }
  }

  /// A name removed from the list, and the list as its removal leaves it.
  private record Removal(String name, String left) {}

  private static String design(String allows, String element) {
    return """
    protection bore {
      box = { min = [0, 0, 0] max = [1, 1, 1] }
      %s
    }

    cells %s {
      box = { min = [0, 0, 0] max = [1, 1, 1] }
      block = "minecraft:stone"
    }
    """
        .formatted(allows.replace("\n", "\n  "), element);
  }

  private static Explanation explain(String design, String name) {
    int at = design.indexOf(name, design.indexOf("allows"));
    String before = design.substring(0, at);
    var place =
        new Place.Position(
            "guarded.ae", (int) before.lines().count(), at - before.lastIndexOf('\n'));
    var finding = new Finding.Named(Code.PROTECTION, Cause.UNKNOWN_ELEMENT, place, "bore");
    var result =
        new EditorResult(
            List.of(),
            Map.of("guarded.ae", new EditorResult.Source(design.getBytes(StandardCharsets.UTF_8))),
            List.of(),
            Optional.empty(),
            Optional.empty(),
            Optional.empty(),
            new EditorResult.Status(
                new EditorResult.Stored.Unselected(),
                new EditorResult.Stored.Unselected(),
                List.of()));

    return new Explainer(result).explain(finding);
  }

  private static List<String> titles(Explanation explanation) {
    return explanation.fixes().stream().map(Explanation.Fix::title).toList();
  }

  private static List<String> steps(Explanation explanation) {
    return explanation.steps().stream().map(Explanation.Step::text).toList();
  }

  // The design is ASCII, so a code point offset of an edit is a character index.
  private static String applied(String design, Explanation.Fix fix) {
    var edited = new StringBuilder(design);
    fix.edits().stream()
        .sorted(Comparator.comparingInt((Explanation.Edit edit) -> edit.range().start()).reversed())
        .forEach(edit -> edited.replace(edit.range().start(), edit.range().end(), edit.text()));
    return edited.toString();
  }
}
