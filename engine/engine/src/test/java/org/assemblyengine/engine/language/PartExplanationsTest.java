package org.assemblyengine.engine.language;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Optional;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.editor.Explanation;
import org.assemblyengine.engine.language.explain.Explainer;
import org.junit.jupiter.api.Test;

/// The advice for `AE8021`, whose two causes point opposite ways: put a part in the jar, or declare
/// the part that is there.
class PartExplanationsTest {
  private static final EditorResult.Status NOTHING_RAN =
      new EditorResult.Status(
          new EditorResult.Stored.Unselected(), new EditorResult.Stored.Unselected(), List.of());

  private static Explanation explain(Cause cause) {
    var result =
        new EditorResult(
            List.of(),
            java.util.Map.of(),
            List.of(),
            Optional.empty(),
            Optional.empty(),
            Optional.empty(),
            NOTHING_RAN);

    return new Explainer(result)
        .explain(
            new Finding.Named(
                Code.LOCK_PART,
                cause,
                new Place.WholeFile(".ae/components/0123.jar"),
                "example.roads"));
  }

  @Test
  void aMissingPartIsPutInTheJarOrNoLongerDeclared() {
    Explanation explanation = explain(Cause.MISSING_PART);

    assertEquals(Explanation.Category.COMPONENT, explanation.category());
    assertTrue(explanation.summary().contains("`example.roads`"), explanation.summary());
    assertTrue(explanation.summary().contains("lacks a part"), explanation.summary());
    assertTrue(explanation.steps().getFirst().text().startsWith("Put the part at"));
    assertLocksTheNewJar(explanation);
  }

  // Any fix changes the jar's bytes, and a load with a finding registers no component at all.
  private static void assertLocksTheNewJar(Explanation explanation) {
    assertTrue(
        explanation.steps().get(1).text().contains("lock it"), explanation.steps().toString());
    assertTrue(explanation.summary().contains("registers no component"), explanation.summary());
  }

  @Test
  void anUndeclaredPartIsDeclaredOrLeftOutOfTheJar() {
    Explanation explanation = explain(Cause.UNDECLARED_PART);

    assertEquals(Explanation.Category.COMPONENT, explanation.category());
    assertTrue(explanation.summary().contains("holds a part it does not declare"));
    assertTrue(explanation.steps().getFirst().text().startsWith("Declare the part"));
    assertLocksTheNewJar(explanation);
    assertEquals(
        List.of("contracts/findings.json#AE8021"),
        explanation.references().stream().limit(1).toList());
  }
}
