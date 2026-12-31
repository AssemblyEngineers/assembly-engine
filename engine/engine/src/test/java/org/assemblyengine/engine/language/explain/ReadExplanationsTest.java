package org.assemblyengine.engine.language.explain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.editor.EditorQuery;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.editor.Explanation;
import org.junit.jupiter.api.Test;

/// Pins the advice the editor gives for the causes of `AE3003` that are a defect of the component
/// that registers the element's kind.
class ReadExplanationsTest {
  private static final String SITE = "site test { uses = [\"example.seams\"] }";
  private static final String DESIGN = "deck bad { }";
  private static final EditorResult.Status NOTHING_RAN =
      new EditorResult.Status(
          new EditorResult.Stored.Unselected(), new EditorResult.Stored.Unselected(), List.of());

  private static Explanation explain(Cause cause) {
    var kind =
        new EditorResult.Kind(
            "example.seams",
            "deck",
            Map.of(),
            List.of(),
            List.of(),
            Optional.empty(),
            Set.of(),
            Map.of(),
            Map.of());
    var result =
        new EditorResult(
            List.of(),
            Map.of(
                "site.ae", new EditorResult.Source(SITE.getBytes(StandardCharsets.UTF_8)),
                "a.ae", new EditorResult.Source(DESIGN.getBytes(StandardCharsets.UTF_8))),
            List.of(),
            Optional.empty(),
            Optional.of(new EditorResult.Metadata(List.of(kind), Map.of(), List.of())),
            Optional.empty(),
            NOTHING_RAN);

    return new Explainer(result)
        .explain(new Finding.Named(Code.LOWERING, cause, new Place.Position("a.ae", 1, 6), "bad"));
  }

  /// The explanation of `unknown_read` for the element `bad` of a design with a junction that names
  /// a list of elements.
  private static Explanation explainListRead(String arms) {
    var members = new java.util.LinkedHashMap<String, String>();
    members.put("arms", "ELEMENTS");
    var junction =
        new EditorResult.Kind(
            "example.seams",
            "junction",
            members,
            List.of(),
            List.of(new EditorResult.KindRead("arms", EditorResult.ReadKind.FACET, "shapes:frame")),
            Optional.empty(),
            Set.of(),
            Map.of(),
            Map.of());
    var road =
        new EditorResult.Kind(
            "example.seams",
            "road",
            Map.of(),
            List.of(),
            List.of(),
            Optional.empty(),
            Set.of(),
            Map.of(),
            Map.of());
    String design = "junction bad { arms = " + arms + " }\nroad north_road {}\nroad east_road {}\n";
    var result =
        new EditorResult(
            List.of(),
            Map.of(
                "site.ae", new EditorResult.Source(SITE.getBytes(StandardCharsets.UTF_8)),
                "a.ae", new EditorResult.Source(design.getBytes(StandardCharsets.UTF_8))),
            List.of(),
            Optional.empty(),
            Optional.of(new EditorResult.Metadata(List.of(junction, road), Map.of(), List.of())),
            Optional.empty(),
            NOTHING_RAN);

    return new Explainer(result)
        .explain(
            new Finding.Named(
                Code.LOWERING, Cause.UNKNOWN_READ, new Place.Position("a.ae", 1, 10), "bad"));
  }

  /// The explanation of the `dependency` of `d1`, which reads the feature of `r1`, when `r1` has
  /// the finding given.
  private static Explanation explainDependencyOn(Finding... refusals) {
    var route =
        new EditorResult.Kind(
            "example.seams",
            "route",
            Map.of("x", "INTEGER"),
            List.of(),
            List.of(),
            Optional.empty(),
            Set.of(),
            Map.of(),
            Map.of());
    var dependent =
        new EditorResult.Kind(
            "example.seams",
            "dependent",
            new java.util.LinkedHashMap<>(Map.of("x", "INTEGER", "on", "ELEMENT")),
            List.of(),
            List.of(new EditorResult.KindRead("on", EditorResult.ReadKind.FEATURE, "level")),
            Optional.empty(),
            Set.of(),
            Map.of(),
            Map.of());
    String design = "route r1 { x = 0 }\ndependent d1 { x = 4 on = \"r1\" }\n";
    var result =
        new EditorResult(
            Stream.of(refusals)
                .map(found -> new EditorResult.Diagnostic(found, Finding.Standing.ERROR))
                .toList(),
            Map.of(
                "site.ae", new EditorResult.Source(SITE.getBytes(StandardCharsets.UTF_8)),
                "a.ae", new EditorResult.Source(design.getBytes(StandardCharsets.UTF_8))),
            List.of(),
            Optional.empty(),
            Optional.of(new EditorResult.Metadata(List.of(route, dependent), Map.of(), List.of())),
            Optional.empty(),
            NOTHING_RAN);

    return new Explainer(result)
        .explain(
            new Finding.Named(
                Code.LOWERING, Cause.DEPENDENCY, new Place.Position("a.ae", 2, 11), "d1"));
  }

  @Test
  void aDependencyOnAnElementRefusedForASettingNamesItsFindingAsTheRootAndSaysToFixIt() {
    var refusedByLowerer =
        new Finding.Named(Code.LOWERING, Cause.REFUSED, new Place.Position("a.ae", 1, 7), "r1");
    var refusedBySetting =
        new Finding.Named(
            Code.SETTING,
            Cause.MISSING_SETTING,
            new Place.Position("a.ae", 1, 7),
            "min_radius in settings transport");

    Explanation expected = explainDependencyOn(refusedByLowerer);
    Explanation actual = explainDependencyOn(refusedBySetting);

    assertEquals(Optional.of(refusedByLowerer), expected.root());
    assertEquals(Optional.of(refusedBySetting), actual.root());
    assertTrue(
        actual.summary().contains("fix `r1` and this finding clears with it"), actual.summary());
    assertEquals(expected.summary().replace("(refused)", "(missing setting)"), actual.summary());
  }

  @Test
  void aFindingOfASettingPlacedAtAnotherElementIsNoRootOfThisDependency() {
    var elsewhere =
        new Finding.Named(
            Code.SETTING,
            Cause.MISSING_SETTING,
            new Place.Position("a.ae", 2, 11),
            "min_radius in settings transport");

    assertEquals(Optional.empty(), explainDependencyOn(elsewhere).root());
  }

  /// A bound element, with cells when it was lowered.
  private static EditorResult.Element bound(String name, int line, boolean lowered) {
    var at = new Place.Position("a.ae", line, 7);
    return new EditorResult.Element(
        name,
        "route",
        "example.seams",
        at,
        at,
        at,
        at,
        Optional.empty(),
        lowered ? Optional.of(List.of()) : Optional.empty());
  }

  /// The explanation of the `dependency` of `d1`, which reads `r2` and then `r1`, when `r1` was
  /// refused by its lowerer and `r2` has an `AE3510` finding, and `r2` kept its cells when
  /// `r2Lowered` says so, as an element a rule or a report contributor refused does.
  private static Explanation explainTwoReads(boolean r2Lowered) {
    var route =
        new EditorResult.Kind(
            "example.seams",
            "route",
            Map.of("x", "INTEGER"),
            List.of(),
            List.of(),
            Optional.empty(),
            Set.of(),
            Map.of(),
            Map.of());
    var members = new java.util.LinkedHashMap<String, String>();
    members.put("x", "INTEGER");
    members.put("on", "ELEMENT");
    members.put("also", "ELEMENT");
    var dependent =
        new EditorResult.Kind(
            "example.seams",
            "dependent",
            members,
            List.of(),
            List.of(
                new EditorResult.KindRead("on", EditorResult.ReadKind.FEATURE, "level"),
                new EditorResult.KindRead("also", EditorResult.ReadKind.FEATURE, "level")),
            Optional.empty(),
            Set.of(),
            Map.of(),
            Map.of());
    String design =
        """
        route r1 { x = 0 }
        route r2 { x = 0 }
        dependent d1 { x = 4 on = "r2" also = "r1" }
        """;
    var refused =
        new Finding.Named(Code.LOWERING, Cause.REFUSED, new Place.Position("a.ae", 1, 7), "r1");
    var missing =
        new Finding.Named(
            Code.SETTING,
            Cause.MISSING_SETTING,
            new Place.Position("a.ae", 2, 7),
            "min_radius in settings transport");
    var result =
        new EditorResult(
            List.of(
                new EditorResult.Diagnostic(refused, Finding.Standing.ERROR),
                new EditorResult.Diagnostic(missing, Finding.Standing.ERROR)),
            Map.of(
                "site.ae", new EditorResult.Source(SITE.getBytes(StandardCharsets.UTF_8)),
                "a.ae", new EditorResult.Source(design.getBytes(StandardCharsets.UTF_8))),
            List.of(),
            Optional.empty(),
            Optional.of(new EditorResult.Metadata(List.of(route, dependent), Map.of(), List.of())),
            Optional.of(
                new EditorResult.Bound(
                    List.of(),
                    List.of(
                        bound("r1", 1, false), bound("r2", 2, r2Lowered), bound("d1", 3, false)))),
            NOTHING_RAN);

    return new Explainer(result)
        .explain(
            new Finding.Named(
                Code.LOWERING, Cause.DEPENDENCY, new Place.Position("a.ae", 3, 11), "d1"));
  }

  @Test
  void aRuleRefusedElementThatKeptItsCellsIsNoRootWhenAnUnloweredElementIsReadToo() {
    Explanation explanation = explainTwoReads(true);

    assertEquals("r1", ((Finding.Named) explanation.root().orElseThrow()).name());
    assertTrue(explanation.summary().contains("fix `r1` and"), explanation.summary());
  }

  @Test
  void anElementNoLowererLoweredIsTheRootEvenWhenItIsReadFirstAmongSeveral() {
    Explanation explanation = explainTwoReads(false);

    assertEquals(Code.SETTING, explanation.root().orElseThrow().code());
    assertTrue(explanation.summary().contains("fix `r2` and"), explanation.summary());
  }

  /// The explainer of a compile of one unlowered `route`, `r1`, with the findings given.
  private static Explainer explainerOfOneRoute(List<EditorResult.Diagnostic> findings) {
    var route =
        new EditorResult.Kind(
            "example.seams",
            "route",
            Map.of("x", "INTEGER"),
            List.of(),
            List.of(),
            Optional.empty(),
            Set.of(),
            Map.of(),
            Map.of());
    var result =
        new EditorResult(
            findings,
            Map.of(
                "site.ae", new EditorResult.Source(SITE.getBytes(StandardCharsets.UTF_8)),
                "a.ae",
                    new EditorResult.Source(
                        "route r1 { x = 0 }\n".getBytes(StandardCharsets.UTF_8))),
            List.of(),
            Optional.empty(),
            Optional.of(new EditorResult.Metadata(List.of(route), Map.of(), List.of())),
            Optional.of(new EditorResult.Bound(List.of(), List.of(bound("r1", 1, false)))),
            NOTHING_RAN);

    return new Explainer(result);
  }

  // Every dependency of an element asks for the refusals, and each full pass locates each
  // finding of the compile, so the pass is made once and the answer kept.
  @Test
  void theRefusalsByASettingAreWorkedOutOnceForAnExplainer() {
    var missing =
        new Finding.Named(
            Code.SETTING,
            Cause.MISSING_SETTING,
            new Place.Position("a.ae", 1, 7),
            "min_radius in settings transport");
    Explainer explainer =
        explainerOfOneRoute(List.of(new EditorResult.Diagnostic(missing, Finding.Standing.ERROR)));

    Map<String, Finding> first = explainer.settingRefusals();
    explainer.explainAll();

    assertEquals(Map.of("r1", missing), first);
    assertSame(first, explainer.settingRefusals());
  }

  @Test
  void anExplainerWithNoRefusalByASettingKeepsThatAnswerToo() {
    Explainer explainer = explainerOfOneRoute(List.of());

    Map<String, Finding> first = explainer.settingRefusals();

    assertEquals(Map.of(), first);
    assertSame(first, explainer.settingRefusals());
  }

  @Test
  void theNameOfAListThatCannotBeReadIsExplainedWhereverItStandsInTheList() {
    Explanation second = explainListRead("[\"north_road\", \"ghost\"]");
    Explanation third = explainListRead("[\"north_road\", \"east_road\", \"phantom\"]");

    assertTrue(second.summary().contains("`ghost`"), second.summary());
    assertTrue(second.summary().contains("through `arms`"), second.summary());
    assertTrue(third.summary().contains("`phantom`"), third.summary());
  }

  @Test
  void theNameOfAListThatCannotBeReadIsExplainedWhenItStandsFirst() {
    Explanation explanation = explainListRead("[\"ghost\", \"north_road\"]");

    assertTrue(explanation.summary().contains("`ghost`"), explanation.summary());
    assertTrue(explanation.summary().contains("through `arms`"), explanation.summary());
  }

  @Test
  void aListWhoseNamesCanAllBeReadHasNoUnknownReadToExplain() {
    Explanation explanation = explainListRead("[\"north_road\", \"east_road\"]");

    assertTrue(!explanation.summary().contains("cannot read"), explanation.summary());
  }

  @Test
  void anInvalidTerminalIsADefectOfTheComponentAndNotOfTheDesign() {
    for (Cause cause : List.of(Cause.TERMINAL_OUTSIDE, Cause.TERMINAL_INWARD)) {
      Explanation explanation = explain(cause);

      assertEquals(Explanation.Category.COMPONENT, explanation.category(), cause.text());
      assertEquals(
          "The `example.seams` component broke the extension contract while lowering `bad` ("
              + cause.text().replace('_', ' ')
              + "). This is a defect in the component, not in the design, and no change to `bad` is"
              + " known to fix it.",
          explanation.summary());
      assertEquals(1, explanation.steps().size(), cause.text());
      assertTrue(
          explanation.steps().getFirst().text().startsWith("Report it to the author of"),
          explanation.steps().getFirst().text());
    }
  }

  @Test
  void aBrokenReportIsNotSaidToCostTheElementItsCells() {
    Explanation explanation = explain(Cause.MALFORMED_REPORT);

    assertEquals(Explanation.Category.COMPONENT, explanation.category());
    assertTrue(explanation.summary().contains("while reporting on `bad`"), explanation.summary());
    String step = explanation.steps().getFirst().text();
    assertTrue(step.endsWith("the plan is blocked and has no report for this element."), step);
  }

  /// The result for a design of two `route` blocks, whose kind has the reads given, through an
  /// element member named `after`.
  private static EditorResult routes(String design, List<EditorResult.KindRead> reads) {
    var route =
        new EditorResult.Kind(
            "example.seams",
            "route",
            Map.of("after", "ELEMENT"),
            List.of(),
            reads,
            Optional.empty(),
            Set.of(),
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
        NOTHING_RAN);
  }

  @Test
  void aDigestReadIsNamedWhenTheElementItReadsCannotBeRead() {
    var result =
        routes(
            "route bad { after = \"ghost\" }\nroute other {}\n",
            List.of(new EditorResult.KindRead("after", EditorResult.ReadKind.DIGEST, "")));

    Explanation explanation =
        new Explainer(result)
            .explain(
                new Finding.Named(
                    Code.LOWERING, Cause.UNKNOWN_READ, new Place.Position("a.ae", 1, 7), "bad"));

    assertTrue(explanation.summary().contains("`ghost`"), explanation.summary());
    assertTrue(
        explanation.summary().contains("reads the digest of the element `after` names"),
        explanation.summary());
    // A digest needs none of the cells of the element it reads.
    assertTrue(
        explanation.details().stream()
            .noneMatch(detail -> detail.contains("is only known once it is lowered")),
        explanation.details().toString());
    assertTrue(
        explanation.steps().stream().noneMatch(step -> step.text().contains("whose cells under")),
        explanation.steps().toString());
  }

  @Test
  void aDigestReadIsInTheKindHoverAndTheMemberHoverLikeEveryOtherRead() {
    String design = "route bad { after = \"other\" }\nroute other {}\n";
    var digest = new EditorResult.KindRead("after", EditorResult.ReadKind.DIGEST, "");
    var feature = new EditorResult.KindRead("after", EditorResult.ReadKind.FEATURE, "level");
    String sentence =
        "reads, through `after`, the digest of the element `after` names, which must be an"
            + " extension element of the assembly.";

    var only = new EditorQueries(routes(design, List.of(digest)));
    var both = new EditorQueries(routes(design, List.of(digest, feature)));

    assertEquals(List.of(sentence), readItems(only.hover("a.ae", 0).orElseThrow()));
    assertEquals(2, readItems(both.hover("a.ae", 0).orElseThrow()).size());
    assertTrue(readItems(both.hover("a.ae", 0).orElseThrow()).contains(sentence));
    assertTrue(
        only.hover("a.ae", design.indexOf("after")).orElseThrow().doc().notes().stream()
            .anyMatch(note -> note.equals("`route` " + sentence)));
  }

  // The lines of a hover's `Reads` section.
  private static List<String> readItems(EditorQuery.Hover hover) {
    return hover.doc().sections().stream()
        .filter(section -> section.heading().equals("Reads"))
        .flatMap(section -> section.items().stream())
        .toList();
  }

  /// Other codes can name an element too, and lowering can find two things wrong with one.
  @Test
  void theRootOfADependencyIsTheFirstFindingOfLoweringThatNamesTheElement() {
    var place = new Place.Position("a.ae", 1, 1);
    var taken = new Finding.Named(Code.OWNS, Cause.UNKNOWN_ELEMENT, place, "r1");
    var first = new Finding.Named(Code.LOWERING, Cause.UNKNOWN_READ, place, "r1");
    var second = new Finding.Named(Code.LOWERING, Cause.MISSING_FEATURE, place, "r1");

    assertEquals(Optional.of(first), explainDependencyOn(taken, first, second).root());
  }

  /// `alpha` reads an element that is not there. It could name any ramp that does not read it,
  /// directly or through others, or a deck, which has the level a ramp reads, but not a road.
  @Test
  void aReadIsOfferedTheElementsThatAnswerItAndDoNotReadBack() {
    var level = new EditorResult.Feature("level", "integer");
    var deck =
        new EditorResult.Kind(
            "example.seams",
            "deck",
            Map.of(),
            List.of(level),
            List.of(),
            Optional.empty(),
            Set.of(),
            Map.of(),
            Map.of());
    var ramp =
        new EditorResult.Kind(
            "example.seams",
            "ramp",
            Map.of("on", "ELEMENT"),
            List.of(level),
            List.of(new EditorResult.KindRead("on", EditorResult.ReadKind.FEATURE, "level")),
            Optional.empty(),
            Set.of(),
            Map.of(),
            Map.of());
    var road =
        new EditorResult.Kind(
            "example.seams",
            "road",
            Map.of(),
            List.of(),
            List.of(),
            Optional.empty(),
            Set.of(),
            Map.of(),
            Map.of());
    String design =
        """
        ramp alpha { on = gamm }
        ramp beta { on = alpha }
        ramp gamma { on = beta }
        deck zed { }
        ramp other { on = zed }
        deck mid { }
        road lane { }
        """;
    var result =
        new EditorResult(
            List.of(),
            Map.of(
                "site.ae", new EditorResult.Source(SITE.getBytes(StandardCharsets.UTF_8)),
                "a.ae", new EditorResult.Source(design.getBytes(StandardCharsets.UTF_8))),
            List.of(),
            Optional.empty(),
            Optional.of(new EditorResult.Metadata(List.of(deck, ramp, road), Map.of(), List.of())),
            Optional.empty(),
            NOTHING_RAN);

    Explanation explanation =
        new Explainer(result)
            .explain(
                new Finding.Named(
                    Code.LOWERING, Cause.UNKNOWN_READ, new Place.Position("a.ae", 1, 1), "alpha"));

    assertEquals(
        "mid, other, zed",
        explanation.facts().stream()
            .filter(fact -> fact.name().equals("candidates"))
            .findFirst()
            .orElseThrow()
            .value());
    // `gamma` is one letter from what is written, and reads `alpha` through `beta`.
    assertEquals(List.of(), explanation.fixes());
  }

  /// Which elements a read could name depends on what it reads, so one compile answers each read
  /// with its own.
  @Test
  void readsOfDifferentFeaturesAreOfferedDifferentElements() {
    var kinds =
        List.of(
            publisher("deck", "level"),
            publisher("mast", "height"),
            new EditorResult.Kind(
                "example.seams",
                "ramp",
                Map.of("on", "ELEMENT"),
                List.of(),
                List.of(new EditorResult.KindRead("on", EditorResult.ReadKind.FEATURE, "level")),
                Optional.empty(),
                Set.of(),
                Map.of(),
                Map.of()),
            new EditorResult.Kind(
                "example.seams",
                "stay",
                Map.of("to", "ELEMENT"),
                List.of(),
                List.of(new EditorResult.KindRead("to", EditorResult.ReadKind.FEATURE, "height")),
                Optional.empty(),
                Set.of(),
                Map.of(),
                Map.of()),
            new EditorResult.Kind(
                "example.seams",
                "wrap",
                Map.of("around", "ELEMENT"),
                List.of(),
                List.of(
                    new EditorResult.KindRead(
                        "around", EditorResult.ReadKind.FACET, "shapes:body")),
                Optional.empty(),
                Set.of(),
                Map.of(),
                Map.of()));
    String design =
        """
        ramp alpha { on = ghost }
        stay beta { to = ghost }
        wrap gamma { around = ghost }
        deck zed { }
        mast top { }
        """;
    var explainer =
        new Explainer(
            new EditorResult(
                List.of(),
                Map.of(
                    "site.ae", new EditorResult.Source(SITE.getBytes(StandardCharsets.UTF_8)),
                    "a.ae", new EditorResult.Source(design.getBytes(StandardCharsets.UTF_8))),
                List.of(),
                Optional.empty(),
                Optional.of(new EditorResult.Metadata(kinds, Map.of(), List.of())),
                Optional.empty(),
                NOTHING_RAN));

    assertEquals("zed", candidatesOf(explainer, "alpha", 1));
    assertEquals("top", candidatesOf(explainer, "beta", 2));
    // A facet is read from any extension element, whatever it publishes.
    assertEquals("alpha, beta, top, zed", candidatesOf(explainer, "gamma", 3));
  }

  private static EditorResult.Kind publisher(String name, String feature) {
    return new EditorResult.Kind(
        "example.seams",
        name,
        Map.of(),
        List.of(new EditorResult.Feature(feature, "integer")),
        List.of(),
        Optional.empty(),
        Set.of(),
        Map.of(),
        Map.of());
  }

  private static String candidatesOf(Explainer explainer, String element, int line) {
    return explainer
        .explain(
            new Finding.Named(
                Code.LOWERING, Cause.UNKNOWN_READ, new Place.Position("a.ae", line, 1), element))
        .facts()
        .stream()
        .filter(fact -> fact.name().equals("candidates"))
        .findFirst()
        .orElseThrow()
        .value();
  }

  @Test
  void aCauseADesignEditFixesIsNotADefectOfTheComponent() {
    assertEquals(
        Explanation.Category.SOURCE, explain(Cause.UNSEEN_GROUND).category(), "unseen_ground");
  }
}
