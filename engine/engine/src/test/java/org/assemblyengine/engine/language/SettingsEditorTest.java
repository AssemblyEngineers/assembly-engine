package org.assemblyengine.engine.language;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import org.assemblyengine.engine.editor.EditorQuery;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.language.explain.EditorQueries;
import org.junit.jupiter.api.Test;

/// What the editor does in and around a `settings` block: it offers the groups of the components
/// the file uses in the block's name, the settings of the group the block is named for in its body,
/// and the settings' types in a hover, and it leaves a block of an unknown or an ambiguous group, a
/// library's block and `site.ae` without any of it.
class SettingsEditorTest {
  private static final String SITE =
      "site hall { language = 1 dimension = \"minecraft:overworld\" "
          + "bounds = { min = [0, 0, 0] max = [10, 10, 10] } uses = [\"example.transport\", "
          + "\"example.alt\", \"example.roads\"] }\n";

  private static EditorResult.Group group(String component, String name, String... optional) {
    var members = new LinkedHashMap<String, String>();
    members.put("min_radius", "INTEGER");
    members.put("width", "INTEGER");
    members.put("mode", "CHOICE");
    return new EditorResult.Group(
        component,
        name,
        members,
        Set.of(optional),
        Map.of("mode", List.of("surface", "tunnel")),
        Map.of());
  }

  private static EditorQueries queries(String design, EditorResult.Group... groups) {
    return queries(SITE, design, groups);
  }

  private static EditorQueries queries(String site, String design, EditorResult.Group... groups) {
    var sources =
        Map.of(
            "site.ae", new EditorResult.Source(site.getBytes(StandardCharsets.UTF_8)),
            "design.ae", new EditorResult.Source(design.getBytes(StandardCharsets.UTF_8)));
    var status =
        new EditorResult.Status(
            new EditorResult.Stored.Unselected(), new EditorResult.Stored.Unselected(), List.of());
    return new EditorQueries(
        new EditorResult(
            List.of(),
            sources,
            List.of(),
            Optional.empty(),
            Optional.of(new EditorResult.Metadata(List.of(), Map.of(), List.of(), List.of(groups))),
            Optional.empty(),
            status));
  }

  private static List<String> labels(List<EditorQuery.Completion> items) {
    return items.stream()
        .map(item -> item.label() + "/" + item.detail())
        .collect(Collectors.toList());
  }

  @Test
  void theNameOfASettingsBlockOffersTheGroupsOfTheUsedComponentsOneForEachName() {
    var queries =
        queries(
            "settings t",
            group("example.transport", "transport"),
            group("example.alt", "transport"),
            group("example.roads", "roads"),
            group("example.earthworks", "terrain"));

    // Two components declare `transport`, and the first id in code point order is its detail. The
    // group of a component the site does not use is not offered, and neither is one that does not
    // begin with the prefix.
    assertEquals(List.of("transport/example.alt"), labels(queries.completion("design.ae", 10)));
    assertEquals(
        List.of("roads/example.roads", "transport/example.alt"),
        labels(
            queries(
                    "settings ",
                    group("example.transport", "transport"),
                    group("example.alt", "transport"),
                    group("example.roads", "roads"),
                    group("example.earthworks", "terrain"))
                .completion("design.ae", 9)));
  }

  @Test
  void theNameIsOfferedGroupsWhetherOrNotTheBlockHasItsBraceYet() {
    var group = group("example.transport", "transport");

    assertEquals(
        List.of("transport/example.transport"),
        labels(queries("settings tr", group).completion("design.ae", 11)));
    assertEquals(
        List.of("transport/example.transport"),
        labels(queries("settings tr {\n}\n", group).completion("design.ae", 11)));
    assertEquals(
        List.of("transport/example.transport"),
        labels(queries("settings   {\n}\n", group).completion("design.ae", 9)));
  }

  @Test
  void aCursorOutsideTheNameOffersNoGroupAndSiteAeOffersNone() {
    var group = group("example.transport", "transport");

    // On the type itself the completion is of block types, which offers no group.
    assertEquals(
        List.of(),
        labels(queries("settings tr {\n}\n", group).completion("design.ae", 4)).stream()
            .filter(label -> label.startsWith("transport"))
            .toList());
    // Inside the body, after the brace, a block's name is not completed.
    assertEquals(
        List.of(),
        labels(queries("settings transport {\n  \n}\n", group).completion("design.ae", 23)).stream()
            .filter(label -> label.startsWith("transport"))
            .toList());
    // A member named `settings` that is followed by a name is no block header either: the name
    // stands inside a body.
    assertEquals(
        List.of(),
        labels(queries("route r {\n  settings tr\n}\n", group).completion("design.ae", 23)).stream()
            .filter(label -> label.startsWith("transport"))
            .toList());
    // A member whose name is `settings` is no block type.
    assertEquals(
        List.of(),
        labels(queries("route r {\n  settings = tr\n}\n", group).completion("design.ae", 25)));
    // `site.ae` holds the site block alone, so a `settings` block written there is offered no
    // group.
    String written = SITE + "settings tr {\n}\n";
    assertEquals(
        List.of(),
        labels(queries(written, "", group).completion("site.ae", written.length() - 5)).stream()
            .filter(label -> label.startsWith("transport"))
            .toList());
  }

  @Test
  void theBodyOffersTheSettingsOfTheGroupTheBlockIsNamedForThatItDoesNotHoldYet() {
    String design = "settings transport {\n  width = 4\n  \n}\n";
    var queries = queries(design, group("example.transport", "transport", "mode"));

    assertEquals(
        List.of("min_radius/INTEGER", "mode/CHOICE"),
        labels(queries.completion("design.ae", design.indexOf("  \n}") + 2)));
  }

  @Test
  void theBodyOfABlockOfAnUnknownOrAnAmbiguousGroupOffersNothing() {
    String unknown = "settings nothing {\n  \n}\n";
    String ambiguous = "settings transport {\n  \n}\n";

    assertEquals(
        List.of(),
        labels(
            queries(unknown, group("example.transport", "transport"))
                .completion("design.ae", unknown.indexOf("  \n}") + 2)));
    assertEquals(
        List.of(),
        labels(
            queries(
                    ambiguous,
                    group("example.transport", "transport"),
                    group("example.alt", "transport"))
                .completion("design.ae", ambiguous.indexOf("  \n}") + 2)));
  }

  @Test
  void aWordOfAChoiceSettingIsOfferedInItsValue() {
    String design = "settings transport {\n  mode = \"\"\n}\n";
    var queries = queries(design, group("example.transport", "transport"));

    assertEquals(
        List.of("surface/CHOICE", "tunnel/CHOICE"),
        labels(queries.completion("design.ae", design.indexOf("\"\"") + 1)));
  }

  @Test
  void aSettingHoversWithItsTypeAndPresenceAndAGroupMemberIsNotDescribedByTheKernel() {
    String design = "settings transport {\n  width = 4\n  mode = \"tunnel\"\n}\n";
    var queries = queries(design, group("example.transport", "transport", "mode"));

    var width = queries.hover("design.ae", design.indexOf("width")).orElseThrow().doc();
    var mode = queries.hover("design.ae", design.indexOf("mode")).orElseThrow().doc();

    assertEquals("width: INTEGER (required)", width.title());
    assertTrue(width.summary().contains("`transport` that `example.transport` declares"));
    assertEquals("mode: CHOICE (optional)", mode.title());
  }

  @Test
  void aRecordsSettingHoversWithTheFieldsItsGroupDeclaresInTheOrderDeclared() {
    String design = "settings transport {\n  stretches = [ { from = 1 } ]\n}\n";
    var records =
        new EditorResult.Group(
            "example.transport",
            "transport",
            new LinkedHashMap<>(Map.of("stretches", "RECORDS")),
            Set.of(),
            Map.of(),
            Map.of(
                "stretches",
                List.of(
                    new EditorResult.Field("to", "INTEGER", List.of()),
                    new EditorResult.Field("from", "INTEGER", List.of()),
                    new EditorResult.Field("kind", "CHOICE", List.of("flat", "steep")))));
    var queries = queries(design, records);

    var doc = queries.hover("design.ae", design.indexOf("stretches")).orElseThrow().doc();

    assertEquals("stretches: RECORDS (required)", doc.title());
    assertEquals(
        List.of("to: INTEGER", "from: INTEGER", "kind: CHOICE"), doc.sections().getFirst().items());
  }

  @Test
  void aSettingsBlockIsNoDocumentSymbolAndItsTypeIsHoveredAsAKernelBlockTypeWithNoMembers() {
    String design = "settings transport {\n  width = 4\n}\n";
    var queries = queries(design, group("example.transport", "transport"));

    assertEquals(List.of(), queries.symbols("design.ae"));
    var doc = queries.hover("design.ae", 2).orElseThrow().doc();
    assertEquals("settings <name> {  }  (kernel)", doc.title());
    assertTrue(doc.summary().contains("Holds the settings of one group"));
  }
}
