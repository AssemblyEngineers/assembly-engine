package org.assemblyengine.engine.language.explain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.assemblyengine.engine.command.Guide;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.editor.EditorResult;
import org.junit.jupiter.api.Test;

/// Pins what the guide says about the kinds of installed extensions, which the Engine knows only
/// from their declarations.
class GuideTextTest {
  private static final EditorResult.Kind ROAD =
      kind("example.roads", "road", "Lays a road. It follows a route.");
  private static final EditorResult.Kind RAIL = kind("example.rails", "rail", "");

  @Test
  void theFirstLineNamesEveryExtensionWithItsRelease() {
    String text = text(List.of(), Guide.Detail.LISTED);

    assertEquals(
        "Guide of ae 1.2.3 with example.roads 0.4.0, example.rails (version unknown),"
            + " example.gone (not installed).",
        text.lines().findFirst().orElseThrow());
  }

  @Test
  void theOverviewGroupsKindsByExtensionAndUsesTheFirstSentence() {
    String text = text(List.of(), Guide.Detail.LISTED);

    assertTrue(text.contains("From the extension `example.roads`:"), text);
    assertTrue(text.contains("- `road`: Lays a road."), text);
    assertFalse(text.contains("It follows a route."), text);
    assertTrue(text.contains("- `rail` needs `route`"), text);
  }

  @Test
  void aKindInFullShowsItsMembersAndAPattern() {
    String text = text(List.of("road"), Guide.Detail.LISTED);

    assertTrue(text.contains("# road (from example.roads)"), text);
    assertTrue(text.contains("It follows a route."), text);
    assertTrue(text.contains("- `route` (required): "), text);
    assertTrue(text.contains("- `depth`: "), text);
    assertTrue(text.contains("Set the depth."), text);
    assertTrue(text.contains("Write one of `gravel`, `stone`."), text);
    assertTrue(text.contains("a pattern and not a recommendation"), text);
    assertFalse(text.contains("# rail"), text);
    assertFalse(text.contains("# Order of work"), text);
  }

  @Test
  void allShowsThePageAndEveryKindInFull() {
    String text = text(List.of(), Guide.Detail.FULL);

    assertTrue(text.contains("# Order of work"), text);
    assertTrue(text.contains("# road (from example.roads)"), text);
    assertTrue(text.contains("# rail (from example.rails)"), text);
    assertTrue(text.contains("# cells"), text);
  }

  @Test
  void aKindOfAnExtensionThatTheWorldDoesNotUseIsUnknown() {
    var outcome =
        GuideText.of(
            new GuideText.World(
                "bay", List.of(installed("example.rails")), metadata(ROAD, RAIL)),
            query(List.of("road"), Guide.Detail.LISTED));

    assertEquals(List.of("road"), unknownNames(outcome));
  }

  @Test
  void oneUnknownNameRefusesTheWholeRequestAndEachNameIsReportedOnce() {
    assertEquals(
        List.of("raod", "rial"),
        unknownNames(guide(query(List.of("raod", "road", "rial", "raod"), Guide.Detail.LISTED))));
  }

  @Test
  void aNameOfTwoExtensionsShowsBoth() {
    var other = kind("example.rails", "road", "");
    var outcome =
        GuideText.of(
            new GuideText.World(
                "bay",
                List.of(installed("example.roads"), installed("example.rails")),
                metadata(ROAD, other)),
            query(List.of("road"), Guide.Detail.LISTED));
    String text = ((Outcome.Done<Guide>) outcome).value().text();

    assertTrue(text.contains("# road (from example.roads)"), text);
    assertTrue(text.contains("# road (from example.rails)"), text);
  }

  private static List<String> unknownNames(Outcome<Guide> outcome) {
    return ((Outcome.Refused<Guide>) outcome)
        .findings().stream()
            .map(Finding.Named.class::cast)
            .peek(finding -> assertEquals(Code.UNKNOWN_KIND, finding.code()))
            .map(Finding.Named::name)
            .toList();
  }

  private static String text(List<String> kinds, Guide.Detail detail) {
    return ((Outcome.Done<Guide>) guide(query(kinds, detail))).value().text();
  }

  private static Outcome<Guide> guide(Guide.Query query) {
    return GuideText.of(
        new GuideText.World(
            "bay",
            List.of(
                new GuideText.Component(
                    "example.roads", Optional.of("0.4.0"), GuideText.Installation.INSTALLED),
                installed("example.rails"),
                new GuideText.Component(
                    "example.gone", Optional.empty(), GuideText.Installation.MISSING)),
            metadata(ROAD, RAIL)),
        query);
  }

  private static Guide.Query query(List<String> kinds, Guide.Detail detail) {
    return new Guide.Query("1.2.3", kinds, detail);
  }

  private static GuideText.Component installed(String id) {
    return new GuideText.Component(id, Optional.empty(), GuideText.Installation.INSTALLED);
  }

  private static EditorResult.Metadata metadata(EditorResult.Kind... kinds) {
    return new EditorResult.Metadata(List.of(kinds), Map.of(), List.of());
  }

  /// An empty summary stands for a kind without a description.
  private static EditorResult.Kind kind(String component, String name, String summary) {
    var members = new LinkedHashMap<String, String>();
    members.put("route", "POSITIONS");
    members.put("depth", "INTEGER");
    members.put("surface", "CHOICE");
    return new EditorResult.Kind(
        component,
        name,
        members,
        List.of(),
        List.of(),
        Optional.of(summary)
            .filter(text -> !text.isEmpty())
            .map(text -> new EditorResult.KindDocs(text, Map.of(), Optional.empty())),
        Set.of("depth", "surface"),
        Map.of("surface", List.of("gravel", "stone")),
        Map.of(),
        Optional.empty(),
        Map.of(),
        new EditorResult.Presentation(
            Map.of("depth", EditorResult.MemberPresentation.plain("Depth", "Set the depth.")),
            List.of()));
  }
}
