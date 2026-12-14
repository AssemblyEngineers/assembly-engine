package org.assemblyengine.engine.language;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.assemblyengine.engine.core.Outcome;
import org.junit.jupiter.api.Test;

/// A `settings` block is read and written as any block is: a list of a setting that does not fit a
/// line is written one item to a line, and the block still binds against its group.
class SettingsFormatTest {
  private static final String SITE =
      "site hall { language = 1 dimension = \"minecraft:overworld\" "
          + "bounds = { min = [0, 0, 0] max = [9, 9, 9] } uses = [\"example.transport\"] }\n";
  private static final Kinds KINDS =
      new Kinds(
          Map.of("example.transport", Map.of()),
          Map.of(),
          Map.of(),
          Map.of(
              "example.transport",
              new Kinds.Group(
                  "transport",
                  Map.of(
                      "points",
                      new Kinds.Declared(
                          Kinds.Type.POSITIONS, true, List.of(), List.of(), false)))));
  private static final int COUNT = 12;

  @Test
  void groupCopiesMembersInTheirSuppliedOrder() {
    var members = new LinkedHashMap<String, Kinds.Declared>();
    members.put("z", Kinds.Declared.required(Kinds.Type.INTEGER));
    members.put("a", Kinds.Declared.required(Kinds.Type.NUMBER));
    members.put("m", Kinds.Declared.required(Kinds.Type.CHOICE));
    var group = new Kinds.Group("example", members);
    members.clear();

    assertEquals(List.of("z", "a", "m"), List.copyOf(group.members().keySet()));
    assertThrows(UnsupportedOperationException.class, () -> group.members().clear());
  }

  /// The positions of the list, each written as the canonical form writes it.
  private static List<String> positions() {
    return IntStream.rangeClosed(1, COUNT)
        .mapToObj(each -> "[" + 10 * each + ", " + (10 * each + 1) + ", " + (10 * each + 2) + "]")
        .toList();
  }

  private static String canonical(String source) {
    var outcome = Formatter.format("settings.ae", source.getBytes(StandardCharsets.UTF_8));
    return ((CanonicalText) assertInstanceOf(Outcome.Done.class, outcome).value()).text();
  }

  private static String wrapped() {
    return "settings transport {\n  points = [\n"
        + positions().stream().map(each -> "    " + each).collect(Collectors.joining(",\n"))
        + "\n  ]\n}\n";
  }

  @Test
  void aLongListOfAListSettingIsWrittenOneItemToALine() {
    String oneLine = "settings transport { points = [" + String.join(", ", positions()) + "] }\n";

    assertEquals(wrapped(), canonical(oneLine));
    assertEquals(wrapped(), canonical(wrapped()));
  }

  @Test
  void aListTheAuthorWrappedByHandHasTheCanonicalFormOfTheSameTokens() {
    String byHand =
        "settings   transport {\n points=[\n" + String.join(",\n", positions()) + "\n ]\n\n}\n";

    assertEquals(wrapped(), canonical(byHand));
  }

  @Test
  void aShortListOfAListSettingStaysOnOneLine() {
    assertEquals(
        "settings transport {\n  points = [[1, 2, 3], [4, 5, 6]]\n}\n",
        canonical("settings transport { points = [ [1,2,3],\n[4,5,6] ] }"));
  }

  @Test
  void theWrappedBlockBindsAgainstItsGroupAndHoldsEveryPosition() {
    Outcome<Site> compiled =
        TestSites.compile(
            Map.of(
                "site.ae", SITE.getBytes(StandardCharsets.UTF_8),
                "settings.ae", wrapped().getBytes(StandardCharsets.UTF_8)),
            KINDS);

    assertInstanceOf(Outcome.Done.class, compiled);
    Site site = ((Outcome.Done<Site>) compiled).value();
    var points =
        assertInstanceOf(
            Site.MemberValue.PositionsValue.class,
            site.settings().get("transport").members().get("points"));
    assertEquals(COUNT, points.positions().size());
  }

  @Test
  void aBoundSettingsBlockKeepsItsValuesAndAnAbsentBlockStaysAbsent() {
    var site = Map.of("site.ae", SITE.getBytes(StandardCharsets.UTF_8));
    var withSettings =
        Map.of(
            "site.ae",
            SITE.getBytes(StandardCharsets.UTF_8),
            "settings.ae",
            "settings transport { points = [[1, 2, 3], [4, 5, 6]] }"
                .getBytes(StandardCharsets.UTF_8));

    assertEquals(List.of(), SiteCheck.inspect(site, KINDS, _ -> false).settings());
    var setting = SiteCheck.inspect(withSettings, KINDS, _ -> false).settings().getFirst();
    assertEquals("transport", setting.group());
    assertEquals("example.transport", setting.component());
    assertEquals(
        new org.assemblyengine.canonical.json.JsonArray(
            List.of(
                new org.assemblyengine.canonical.json.JsonArray(
                    List.of(
                        new org.assemblyengine.canonical.json.JsonInteger(1),
                        new org.assemblyengine.canonical.json.JsonInteger(2),
                        new org.assemblyengine.canonical.json.JsonInteger(3))),
                new org.assemblyengine.canonical.json.JsonArray(
                    List.of(
                        new org.assemblyengine.canonical.json.JsonInteger(4),
                        new org.assemblyengine.canonical.json.JsonInteger(5),
                        new org.assemblyengine.canonical.json.JsonInteger(6))))),
        setting.members().get("points").value());
  }
}
