package org.assemblyengine.engine.language;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.editor.EditorQuery;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.editor.Explanation;
import org.assemblyengine.engine.language.explain.EditorQueries;
import org.assemblyengine.engine.language.explain.EditorTokenRanges;
import org.assemblyengine.engine.language.explain.Explainer;
import org.junit.jupiter.api.Test;

/// What the editor offers and says for a member of type `NUMBER`: its type in completion and hover,
/// the range of a decimal or a fraction as one token, and the explanation of the syntax findings of
/// a number.
class NumberEditorTest {
  private static final String SITE = "site test { uses = [\"example.roads\"] }";

  private static EditorResult result(String design) {
    var members = new LinkedHashMap<String, String>();
    members.put("grade", "NUMBER");
    members.put("share", "NUMBER");
    members.put("lanes", "INTEGER");
    var route =
        new EditorResult.Kind(
            "example.roads",
            "route",
            members,
            List.of(),
            List.of(),
            Optional.empty(),
            Set.of("share"),
            Map.of(),
            Map.of());
    return new EditorResult(
        List.of(),
        Map.of(
            "site.ae", new EditorResult.Source(SITE.getBytes(StandardCharsets.UTF_8)),
            "a.ae", new EditorResult.Source(design.getBytes(StandardCharsets.UTF_8))),
        List.of(),
        Optional.empty(),
        Optional.of(new EditorResult.Metadata(List.of(route), Map.of(), List.of())),
        Optional.empty(),
        new EditorResult.Status(
            new EditorResult.Stored.Unselected(), new EditorResult.Stored.Unselected(), List.of()));
  }

  @Test
  void aNumberMemberIsOfferedWithTheTypeNumber() {
    String design = "route r { grade = 1/2 lanes = 4\n  ";

    assertEquals(
        List.of(new EditorQuery.Completion("share", EditorQuery.CompletionKind.MEMBER, "NUMBER")),
        new EditorQueries(result(design)).completion("a.ae", design.length()));
  }

  @Test
  void aHoverOfANumberMemberSaysHowToWriteOneAndTheKindsExampleShowsANumber() {
    String design = "route r { grade = 6.25 }";
    var queries = new EditorQueries(result(design));

    var member = queries.hover("a.ae", design.indexOf("grade")).orElseThrow().doc();
    var kind = queries.hover("a.ae", 0).orElseThrow().doc();

    assertTrue(
        member.summary().contains("Takes an integer, a decimal or a fraction, such as `4`, `6.25`"),
        member.summary());
    assertTrue(kind.example().orElseThrow().contains("grade = 0\n"), kind.example().get());
    assertTrue(kind.example().orElseThrow().contains("share = 0\n"), kind.example().get());
  }

  @Test
  void aDecimalWhereAnIntegerIsDeclaredIsExplainedAsANumber() {
    String design = "route r { lanes = 1.5 }";
    var finding =
        new Finding.Named(
            Code.VALUE,
            Cause.WRONG_TYPE,
            new Place.Position("a.ae", 1, design.indexOf("1.5") + 1),
            "lanes");

    Explanation explanation = new Explainer(result(design)).explain(finding);

    assertTrue(explanation.summary().contains("the number `1.5`"), explanation.summary());
  }

  @Test
  void aHoverOfANumberMembersNameGivesItsTypeAndPresence() {
    String design = "route r { grade = 6.25 share = 1/6 }";
    var queries = new EditorQueries(result(design));

    assertEquals(
        "grade: NUMBER (required)",
        queries.hover("a.ae", design.indexOf("grade")).orElseThrow().doc().title());
    assertEquals(
        "share: NUMBER (optional)",
        queries.hover("a.ae", design.indexOf("share")).orElseThrow().doc().title());
  }

  @Test
  void aDecimalAndAFractionAreOneTokenEach() {
    String design = "route r { grade = -0.25 share = 3/12 }";
    EditorResult result = result(design);

    var tokens = EditorTokenRanges.of(result, "a.ae");
    var decimal = tokens.containing(design.indexOf("-0.25") + 3);
    var fraction = tokens.containing(design.indexOf("3/12") + 2);

    assertEquals(design.indexOf("-0.25"), decimal.orElseThrow().start());
    assertEquals(design.indexOf("-0.25") + 5, decimal.orElseThrow().end());
    assertEquals(design.indexOf("3/12"), fraction.orElseThrow().start());
    assertEquals(design.indexOf("3/12") + 4, fraction.orElseThrow().end());
  }

  @Test
  void aNumberOutOfRangeIsExplainedWithTheNumberAndItsLimits() {
    String design = "route r { grade = 0.1234567890123456789012 }";
    var finding =
        new Finding.Plain(
            Code.NUMBER_SYNTAX,
            Cause.NUMBER_OUT_OF_RANGE,
            new Place.Position("a.ae", 1, design.indexOf("0.12") + 1));

    Explanation explanation = new Explainer(result(design)).explain(finding);

    assertTrue(
        explanation.summary().contains("`0.1234567890123456789012` does not fit"),
        explanation.summary());
    assertTrue(explanation.summary().contains("256 digits"), explanation.summary());
  }

  @Test
  void aZeroDenominatorIsExplainedAsAFractionWithNoValue() {
    String design = "route r { grade = 1/0 }";
    var finding =
        new Finding.Plain(
            Code.NUMBER_SYNTAX,
            Cause.ZERO_DENOMINATOR,
            new Place.Position("a.ae", 1, design.indexOf("1/0") + 3));

    Explanation explanation = new Explainer(result(design)).explain(finding);

    assertTrue(explanation.summary().contains("denominator"), explanation.summary());
    assertTrue(explanation.summary().contains("no value"), explanation.summary());
  }
}
