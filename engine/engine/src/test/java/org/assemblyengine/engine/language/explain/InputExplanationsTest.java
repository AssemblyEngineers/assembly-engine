package org.assemblyengine.engine.language.explain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.FindingCells;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.editor.Explanation;
import org.junit.jupiter.api.Test;

/// The advice for an unreadable lock, a refused class scan and a component's invalid descriptor.
class InputExplanationsTest {
  private static final EditorResult.Status NOTHING_RAN =
      new EditorResult.Status(
          new EditorResult.Stored.Unselected(), new EditorResult.Stored.Unselected(), List.of());

  @Test
  void invalidMembersInAComponentJarPointToItsDescriptorRules() {
    var finding =
        new Finding.Named(
            Code.LOCK_COMPONENT,
            Cause.INVALID_MEMBERS,
            new Place.WholeFile(".ae/components/" + "0".repeat(64) + ".jar"),
            "example.roads");

    Explanation explanation = explain(finding);

    assertEquals(finding, explanation.finding());
    assertEquals(Explanation.Category.COMPONENT, explanation.category());
    assertTrue(explanation.steps().getFirst().text().contains("Fix `component.json`"));
    assertTrue(explanation.steps().getFirst().text().contains("`authoring` and `studio`"));
    assertTrue(explanation.references().contains("contracts/schemas/component.schema.json"));
  }

  @Test
  void aClassScanRefusalKeepsTheFindingReferenceAndAdvice() {
    var place = new Place.WholeFile(".ae/components/" + "0".repeat(64) + ".jar");
    String component = "example.roads";
    var withoutReason =
        new Finding.Named(Code.LOCK_COMPONENT, Cause.UNLISTED_MEMBER, place, component);
    var finding =
        new Finding.Named(
            Code.LOCK_COMPONENT,
            Cause.UNLISTED_MEMBER,
            place,
            component,
            FindingCells.NONE,
            "unlisted_member in \"example.roads.Road\": \"java.lang.String.charAt:(I)C\"");

    Explanation original = explain(withoutReason);
    Explanation explanation = explain(finding);

    assertEquals(finding.message(), explanation.summary());
    assertEquals(Explanation.Category.COMPONENT, explanation.category());
    assertEquals(original.steps(), explanation.steps());
    assertEquals(original.details(), explanation.details());
    assertTrue(explanation.references().contains("contracts/findings.json#AE8006"));
  }

  @Test
  void invalidMembersInAeLockKeepTheLockAdvice() {
    var finding =
        new Finding.Plain(Code.LOCK_FILE, Cause.INVALID_MEMBERS, new Place.WholeFile("ae.lock"));

    Explanation explanation = explain(finding);

    assertEquals(finding, explanation.finding());
    assertEquals(Explanation.Category.ENVIRONMENT, explanation.category());
    assertEquals(
        "Fix `ae.lock` so it is a JSON object of `components` and `libraries`.",
        explanation.steps().getFirst().text());
    assertTrue(explanation.references().contains("contracts/schemas/lock.schema.json"));
    assertTrue(
        explanation.references().stream()
            .noneMatch(reference -> reference.equals("contracts/schemas/component.schema.json")));
  }

  private static Explanation explain(Finding finding) {
    var result =
        new EditorResult(
            List.of(),
            Map.of(),
            List.of(),
            Optional.empty(),
            Optional.empty(),
            Optional.empty(),
            NOTHING_RAN);

    return new Explainer(result).explain(finding);
  }
}
