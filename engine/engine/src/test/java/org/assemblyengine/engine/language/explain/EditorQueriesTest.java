package org.assemblyengine.engine.language.explain;

import static org.assemblyengine.engine.DeclaredCompletions.field;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.editor.EditorQuery;
import org.assemblyengine.engine.editor.EditorResult;
import org.junit.jupiter.api.Test;

/// Exercises editor queries on captured text and registration metadata.
class EditorQueriesTest {
  private static final String SITE = "site test { uses = [\"example.roads\"] }";
  private static final EditorResult.Metadata METADATA =
      new EditorResult.Metadata(
          List.of(kind("example.roads", "road", roadMembers())),
          Map.of(),
          List.of("minecraft:glass", "minecraft:stone"));

  private static Map<String, String> roadMembers() {
    var members = new LinkedHashMap<String, String>();
    members.put("block", "RESOURCE_ID");
    members.put("file", "DATA_FILE");
    members.put("target", "ELEMENT");
    return members;
  }

  private static EditorQueries queries(Map<String, String> files) {
    return queries(files, METADATA);
  }

  /// Supplies retained declarations without running unrelated world checks.
  private static EditorQueries queries(Map<String, String> files, EditorResult.Metadata metadata) {
    var sources = new java.util.LinkedHashMap<String, EditorResult.Source>();
    files.forEach((path, text) ->
        sources.put(path, new EditorResult.Source(text.getBytes(StandardCharsets.UTF_8))));
    return new EditorQueries(
        new EditorResult(
            List.of(),
            sources,
            List.of(),
            Optional.empty(),
            Optional.of(metadata),
            Optional.empty(),
            NOTHING_RAN));
  }

  /// A status for a result built directly, whose checks are not under test.
  private static final EditorResult.Status NOTHING_RAN =
      new EditorResult.Status(
          new EditorResult.Stored.Unselected(), new EditorResult.Stored.Unselected(), List.of());

  /// A kind known only by its member types, every member required.
  private static EditorResult.Kind kind(
      String component, String name, Map<String, String> members) {
    return new EditorResult.Kind(
        component,
        name,
        members,
        List.of(),
        List.of(),
        Optional.empty(),
        Set.of(),
        Map.of(),
        Map.of());
  }

  @Test
  void positionsRemainVisibleToCompletionHoverAndFormatting() {
    String source = "road route { points = [ [1,2,3], [] ] }";
    var metadata =
        new EditorResult.Metadata(
            List.of(kind("example.roads", "road", Map.of("points", "POSITIONS"))),
            Map.of(),
            List.of());
    var result =
        new EditorResult(
            List.of(),
            Map.of(
                "site.ae", new EditorResult.Source(SITE.getBytes(StandardCharsets.UTF_8)),
                "a.ae", new EditorResult.Source(source.getBytes(StandardCharsets.UTF_8))),
            List.of(),
            Optional.empty(),
            Optional.of(metadata),
            Optional.empty(),
            NOTHING_RAN);
    var queries = new EditorQueries(result);

    assertEquals(
        "points: POSITIONS (required) @ 13-19", shown(queries.hover("a.ae", 14).orElseThrow()));
    assertEquals(
        Optional.of("road route {\n  points = [[1, 2, 3], []]\n}\n"), queries.format("a.ae"));

    String incomplete = "road route { poi";
    var incompleteResult =
        new EditorResult(
            List.of(),
            Map.of(
                "site.ae", new EditorResult.Source(SITE.getBytes(StandardCharsets.UTF_8)),
                "a.ae", new EditorResult.Source(incomplete.getBytes(StandardCharsets.UTF_8))),
            List.of(),
            Optional.empty(),
            Optional.of(metadata),
            Optional.empty(),
            NOTHING_RAN);
    assertEquals(
        List.of(field("points", "POSITIONS", true)),
        new EditorQueries(incompleteResult).completion("a.ae", incomplete.length()));
  }

  @Test
  void hoverShowsTheAuthorsLabelAndDescriptionOfAMemberAndOfARecordField() {
    String source = "road route { depth = 3 rows = [{ rise = 1 edge = open }] }";
    var fields =
        List.of(
            new EditorResult.Field("rise", "INTEGER", true, List.of()),
            new EditorResult.Field("edge", "CHOICE", false, List.of("open", "closed")));
    var depth =
        new EditorResult.MemberPresentation(facts("Depth", "How deep <b>it</b> goes."), Map.of());
    var rows =
        new EditorResult.MemberPresentation(new JsonObject(Map.of()), Map.of("rise", riseFacts()));
    var presentation =
        new EditorResult.Presentation(Map.of("depth", depth, "rows", rows), List.of());
    var road =
        new EditorResult.Kind(
            "example.roads",
            "road",
            new LinkedHashMap<>(Map.of("depth", "INTEGER", "rows", "RECORDS")),
            List.of(),
            List.of(),
            Optional.empty(),
            Set.of("depth"),
            Map.of(),
            Map.of("rows", fields),
            Optional.empty(),
            Map.of(),
            presentation);
    var result =
        new EditorResult(
            List.of(),
            Map.of(
                "site.ae", new EditorResult.Source(SITE.getBytes(StandardCharsets.UTF_8)),
                "a.ae", new EditorResult.Source(source.getBytes(StandardCharsets.UTF_8))),
            List.of(),
            Optional.empty(),
            Optional.of(new EditorResult.Metadata(List.of(road), Map.of(), List.of())),
            Optional.empty(),
            NOTHING_RAN);
    var queries = new EditorQueries(result);

    var member = queries.hover("a.ae", source.indexOf("depth") + 1).orElseThrow().doc();
    int rise = source.indexOf("rise");
    var field = queries.hover("a.ae", rise + 1).orElseThrow();

    assertEquals("Depth | depth: INTEGER (optional)", member.title());
    assertEquals(Optional.of("How deep <b>it</b> goes."), member.presentation());
    assertEquals(new EditorQuery.Range("a.ae", rise, rise + "rise".length()), field.range());
    assertEquals("Rise | rise: INTEGER (optional)", field.doc().title());
    assertEquals(
        Optional.of(
            "Rise at the origin.\n\nWrite a positive whole number (blocks).\n\n"
                + "Applies when edge is closed."),
        field.doc().presentation());
  }

  private static JsonObject riseFacts() {
    return new JsonObject(
        Map.of(
            "label", new JsonString("Rise"),
            "description", new JsonString("Rise at the origin."),
            "minimum", new JsonInteger(1),
            "maximum", new JsonInteger(Long.MAX_VALUE),
            "unit", new JsonString("blocks"),
            "appliesWhen",
                new JsonObject(
                    Map.of(
                        "member", new JsonString("edge"),
                        "words", new JsonArray(List.of(new JsonString("closed")))))));
  }

  private static JsonObject facts(String label, String description) {
    return new JsonObject(
        Map.of("label", new JsonString(label), "description", new JsonString(description)));
  }

  @Test
  void hoverUsesTheScopedKindAndKeepsItsExplicitExample() {
    String design = "road path { depth = 9 cut = 10 }";
    String partial = "road path { c";
    var siteDocs =
        new EditorResult.KindDocs(
            "Raise a track.", Map.of("cut", "Cut below the track."), Optional.of(design));
    var libraryDocs =
        new EditorResult.KindDocs(
            "Dig a channel.", Map.of("cut", "Cut below the channel."), Optional.empty());
    var editor =
        queries(
            Map.of(
                "site.ae", SITE,
                "site-road.ae", design,
                "partial.ae", partial,
                "library/road.ae", design,
                "ambiguous/road.ae", design),
            new EditorResult.Metadata(
                List.of(
                    documentedRoad("example.channels", "Channel depth", libraryDocs),
                    documentedRoad("example.roads", "Track depth", siteDocs)),
                Map.of(
                    "library", List.of("example.channels"),
                    "ambiguous", List.of("example.channels", "example.roads")),
                List.of()));

    var road = editor.hover("site-road.ae", 1).orElseThrow();
    assertEquals(new EditorQuery.Range("site-road.ae", 0, 4), road.range());
    assertEquals(Optional.of(design), road.doc().example());
    assertTrue(road.doc().summary().contains("Raise a track."));
    String roadHelp = road.doc().presentation().orElseThrow();
    assertTrue(roadHelp.contains("Track depth"), roadHelp);
    assertTrue(roadHelp.contains("Cut below the track."), roadHelp);

    var completions = editor.completion("partial.ae", partial.length());
    assertEquals(
        Optional.of("Cut below the track."),
        completions.stream()
            .filter(item -> item.label().equals("cut"))
            .findFirst()
            .orElseThrow()
            .info()
            .orElseThrow()
            .description());

    var channel = editor.hover("library/road.ae", 1).orElseThrow().doc();
    assertTrue(channel.summary().contains("Dig a channel."));
    assertEquals(Optional.empty(), channel.example());
    String channelHelp = channel.presentation().orElseThrow();
    assertTrue(channelHelp.contains("Channel depth"), channelHelp);
    assertFalse(channelHelp.contains("Track depth"), channelHelp);
    var member = editor.hover("library/road.ae", design.indexOf("depth")).orElseThrow().doc();
    assertEquals("Channel depth | depth: INTEGER (required)", member.title());
    assertTrue(editor.hover("ambiguous/road.ae", 1).isEmpty());
  }

  private static EditorResult.Kind documentedRoad(
      String component, String label, EditorResult.KindDocs docs) {
    return new EditorResult.Kind(
        component,
        "road",
        Map.of("depth", "INTEGER", "cut", "INTEGER"),
        List.of(),
        List.of(),
        Optional.of(docs),
        Set.of(),
        Map.of(),
        Map.of(),
        Optional.empty(),
        Map.of(),
        new EditorResult.Presentation(
            Map.of("depth", EditorResult.MemberPresentation.plain(label, "Set the depth.")),
            List.of()));
  }

  @Test
  void kindHoverBoundsItsOverviewWithoutDroppingNamesFromCompletion() {
    var names = List.of("zeta", "alpha", "one", "two", "three", "four", "five", "six", "seven");
    var members = new LinkedHashMap<String, String>();
    names.forEach(name -> members.put(name, "INTEGER"));
    var kind =
        new EditorResult.Kind(
            "example.roads",
            "road",
            members,
            List.of(),
            List.of(),
            Optional.of(new EditorResult.KindDocs("Set the route.", Map.of(), Optional.empty())),
            Set.of(),
            Map.of(),
            Map.of());
    String design = "road path {\n  ";
    var editor =
        queries(
            Map.of("site.ae", SITE, "a.ae", design),
            new EditorResult.Metadata(List.of(kind), Map.of(), List.of()));

    var doc = editor.hover("a.ae", 0).orElseThrow().doc();
    String overview = doc.presentation().orElseThrow();
    assertTrue(
        overview.indexOf("zeta (required)") < overview.indexOf("alpha (required)"), overview);
    assertTrue(overview.contains("six (required)"), overview);
    assertFalse(overview.contains("seven"), overview);
    assertTrue(
        overview.contains("9 members in all. Use completion to see what you can add."), overview);
    assertEquals(Optional.empty(), doc.example());
    assertEquals(
        names,
        editor.completion("a.ae", design.length()).stream()
            .map(EditorQuery.Completion::label)
            .toList());
  }

  @Test
  void recoversCompleteHeadersAfterBrokenNesting() {
    var expected =
        List.of(
            new EditorQuery.Completion(
                "minecraft:glass", EditorQuery.CompletionKind.RESOURCE_ID, "RESOURCE_ID"),
            new EditorQuery.Completion(
                "minecraft:stone", EditorQuery.CompletionKind.RESOURCE_ID, "RESOURCE_ID"));
    for (String broken :
        List.of(
            "road bad { target = [",
            "road bad { target = { min = [0, 1]",
            "road bad { target = [ }",
            "road bad { target = { min = [0, 1 } ]")) {
      String source = broken + "\nroad next { block = \"mine";

      assertEquals(
          expected,
          queries(Map.of("site.ae", SITE, "a.ae", source)).completion("a.ae", source.length()),
          broken);
    }
    String complete = "road bad { target = [\nroad next {}\nroad last {}";
    assertEquals(
        List.of(
            new EditorQuery.Symbol("next", new EditorQuery.Range("a.ae", 22, 34)),
            new EditorQuery.Symbol("last", new EditorQuery.Range("a.ae", 35, 47))),
        queries(Map.of("site.ae", SITE, "a.ae", complete)).symbols("a.ae"));
  }

  @Test
  void preservesNestedValuesAndIgnoresHeadersInStringsAndComments() {
    String source =
        "road first { target = { min = [0, 1, 2] text = \"road fake {\" } "
            + "# road hidden {\n block = \"minecraft:stone\" }\nroad last {}";
    var queries = queries(Map.of("site.ae", SITE, "a.ae", source));

    assertEquals(
        List.of(
            new EditorQuery.Symbol("first", new EditorQuery.Range("a.ae", 0, 107)),
            new EditorQuery.Symbol("last", new EditorQuery.Range("a.ae", 108, 120))),
        queries.symbols("a.ae"));
  }

  @Test
  void navigationUsesOnlyTypedValuesAndPreservesAmbiguity() {
    String source = "road route { target = \"floor\" file = \"floor\" }";
    var queries = queries(Map.of("site.ae", SITE, "a.ae", source, "b.ae", "cells floor {}"));
    int reference = source.indexOf("\"floor\"") + 1;
    assertEquals(
        List.of(new EditorQuery.Range("b.ae", 0, 14)), queries.definition("a.ae", reference));
    assertEquals(
        List.of(new EditorQuery.Range("a.ae", 22, 29), new EditorQuery.Range("b.ae", 6, 11)),
        queries.references("a.ae", reference, EditorQuery.Declaration.INCLUDE));
    assertEquals(
        List.of(new EditorQuery.Range("a.ae", 22, 29)),
        queries.references("b.ae", 7, EditorQuery.Declaration.OMIT));
    assertTrue(queries.definition("b.ae", 7).isEmpty());
    assertTrue(queries.definition("a.ae", source.lastIndexOf("\"floor\"") + 1).isEmpty());
    var ambiguous =
        queries(
            Map.of(
                "site.ae",
                SITE,
                "a.ae",
                source,
                "b.ae",
                "cells floor {}",
                "c.ae",
                "cells floor {}"));
    assertTrue(ambiguous.definition("a.ae", reference).isEmpty());
  }

  @Test
  void emptyValueStartsAfterTheAssignmentAndEndsBeforeTheNextMember() {
    String source = "road route { block # choose a material\n = \n target = route }";
    var editor = queries(Map.of("site.ae", SITE, "a.ae", source));
    int assignment = source.indexOf('=');
    assertTrue(editor.completion("a.ae", assignment).isEmpty());
    assertEquals(
        List.of("minecraft:glass", "minecraft:stone"),
        editor.completion("a.ae", assignment + 1).stream()
            .map(EditorQuery.Completion::label)
            .toList());
    assertTrue(
        editor.completion("a.ae", source.indexOf("target")).stream()
            .noneMatch(item -> item.kind() == EditorQuery.CompletionKind.RESOURCE_ID));
  }

  @Test
  void completesAnUnfinishedTypedStringAndUnusedMembers() {
    String source = "road first { block = \"minecraft:glass\" }\nroad second { block = \"mine";
    var queries = queries(Map.of("site.ae", SITE, "a.ae", source));
    assertEquals(
        List.of(
            new EditorQuery.Completion(
                "minecraft:glass", EditorQuery.CompletionKind.RESOURCE_ID, "RESOURCE_ID"),
            new EditorQuery.Completion(
                "minecraft:stone", EditorQuery.CompletionKind.RESOURCE_ID, "RESOURCE_ID")),
        queries.completion("a.ae", source.length()));
    String member = "road first { block = \"minecraft:glass\" }\nroad second { bl";
    assertEquals(
        List.of(field("block", "RESOURCE_ID", true)),
        queries(Map.of("site.ae", SITE, "a.ae", member)).completion("a.ae", member.length()));
    String closed = "road first {}";
    assertTrue(
        queries(Map.of("site.ae", SITE, "a.ae", closed))
            .completion("a.ae", closed.indexOf('}'))
            .isEmpty());
    String emptyValue = "road first { block = }";
    assertTrue(
        queries(Map.of("site.ae", SITE, "a.ae", emptyValue))
            .completion("a.ae", emptyValue.indexOf('}'))
            .isEmpty());
    String floor =
        """
        cells floor {
          box = { min = [0, 0, 0] max = [1, 0, 0] }
          block = "minecraft:stone"
        }
        """;
    assertTrue(
        queries(Map.of("site.ae", SITE, "floor.ae", floor))
            .completion("floor.ae", floor.lastIndexOf('}'))
            .isEmpty());
  }

  @Test
  void completionExcludesCommentsAndRecoversAfterMalformedInput() {
    String comment = "# comment";
    assertTrue(
        queries(Map.of("site.ae", SITE, "a.ae", comment))
            .completion("a.ae", comment.length())
            .isEmpty());
    String newline = comment + "\n";
    assertTrue(
        queries(Map.of("site.ae", SITE, "a.ae", newline))
            .completion("a.ae", newline.length())
            .stream()
            .anyMatch(item -> item.label().equals("road")));

    var expected =
        List.of(
            new EditorQuery.Completion(
                "minecraft:glass", EditorQuery.CompletionKind.RESOURCE_ID, "RESOURCE_ID"),
            new EditorQuery.Completion(
                "minecraft:stone", EditorQuery.CompletionKind.RESOURCE_ID, "RESOURCE_ID"));
    String mismatch = "road bad { target = [ }\nroad next { block = \"mine";
    assertEquals(
        expected,
        queries(Map.of("site.ae", SITE, "a.ae", mismatch)).completion("a.ae", mismatch.length()));
    String adjacent = "road bad { target = [ }road next { block = \"mine";
    assertEquals(
        expected,
        queries(Map.of("site.ae", SITE, "a.ae", adjacent)).completion("a.ae", adjacent.length()));
    String missing = "road next { target =\n block = \"mine";
    assertEquals(
        expected,
        queries(Map.of("site.ae", SITE, "a.ae", missing)).completion("a.ae", missing.length()));
    assertTrue(
        queries(Map.of("site.ae", SITE, "a.ae", missing))
            .completion("a.ae", missing.indexOf("block"))
            .stream()
            .noneMatch(item -> item.kind() == EditorQuery.CompletionKind.ELEMENT));
  }

  @Test
  void kindHoverAndElementCompletionUseComponentAndPrefix() {
    String source = "cells floor {}\ncells elsewhere {}\nroad use { target = \"fl";
    var queries = queries(Map.of("site.ae", SITE, "a.ae", source));

    int road = source.indexOf("road");
    String kind = shown(queries.hover("a.ae", road).orElseThrow());
    assertTrue(kind.startsWith("road <name> { "), kind);
    assertTrue(kind.endsWith(" }  (example.roads) @ " + road + "-" + (road + 4)), kind);
    for (String member : List.of("target: ELEMENT", "block: RESOURCE_ID", "file: DATA_FILE")) {
      assertTrue(kind.contains(member), kind);
    }
    assertTrue(
        queries.hover("a.ae", road).orElseThrow().doc().summary().contains("gives no description"),
        "a kind without a component description says so rather than inventing one");
    assertEquals(
        List.of(new EditorQuery.Completion("floor", EditorQuery.CompletionKind.ELEMENT, "cells")),
        queries.completion("a.ae", source.length()));
  }

  @Test
  void memberCompletionExcludesMembersAlreadyUsedInTheSameBlock() {
    String used = "road first { block = \"minecraft:stone\"\n bl";
    var members = new LinkedHashMap<String, String>();
    members.put("block", "RESOURCE_ID");
    members.put("blocker", "RESOURCE_ID");
    var kind = kind("example.roads", "road", members);
    var metadata = new EditorResult.Metadata(List.of(kind), Map.of(), List.of());
    var usedQueries =
        new EditorQueries(
            new EditorResult(
                List.of(),
                Map.of(
                    "site.ae", new EditorResult.Source(SITE.getBytes(StandardCharsets.UTF_8)),
                    "a.ae", new EditorResult.Source(used.getBytes(StandardCharsets.UTF_8))),
                List.of(),
                Optional.empty(),
                Optional.of(metadata),
                Optional.empty(),
                NOTHING_RAN));

    assertEquals(
        List.of(field("blocker", "RESOURCE_ID", true)),
        usedQueries.completion("a.ae", used.length()));

    String unused = "road first { bl";
    var unusedQueries =
        new EditorQueries(
            new EditorResult(
                List.of(),
                Map.of(
                    "site.ae", new EditorResult.Source(SITE.getBytes(StandardCharsets.UTF_8)),
                    "a.ae", new EditorResult.Source(unused.getBytes(StandardCharsets.UTF_8))),
                List.of(),
                Optional.empty(),
                Optional.of(metadata),
                Optional.empty(),
                NOTHING_RAN));
    assertEquals(
        List.of(field("block", "RESOURCE_ID", true), field("blocker", "RESOURCE_ID", true)),
        unusedQueries.completion("a.ae", unused.length()));
  }

  @Test
  void headerCompletionUsesVisibleComponentsAndSymbolsExcludeConfiguration() {
    var visible = queries(Map.of("site.ae", SITE, "a.ae", "ro"));
    assertEquals(
        List.of(
            new EditorQuery.Completion("road", EditorQuery.CompletionKind.BLOCK, "example.roads")),
        visible.completion("a.ae", 2));
    var hidden = queries(Map.of("site.ae", "site test {}", "a.ae", "ro"));
    assertTrue(hidden.completion("a.ae", 2).isEmpty());
    var incomplete =
        queries(Map.of("site.ae", "site test { uses = [\"example.roads\"", "a.ae", "ro"));
    assertTrue(incomplete.completion("a.ae", 2).isEmpty());
    String text = "protection p {}\nroad first {}\nview top {}\ncells last {}";
    var symbols = queries(Map.of("site.ae", SITE, "a.ae", text)).symbols("a.ae");
    assertEquals(List.of("first", "last"), symbols.stream().map(EditorQuery.Symbol::name).toList());
    assertTrue(
        visible.completion("a.ae", 1).stream().allMatch(item -> item.label().startsWith("r")));
  }

  @Test
  void headerCompletionOffersSiteOnlyInTheSiteFileAndTheDesignBlocksOnlyElsewhere() {
    var siteFile = queries(Map.of("site.ae", "si"));
    assertEquals(
        List.of(new EditorQuery.Completion("site", EditorQuery.CompletionKind.BLOCK, "kernel")),
        siteFile.completion("site.ae", 2));
    assertTrue(queries(Map.of("site.ae", "ce")).completion("site.ae", 2).isEmpty());

    var designFile = queries(Map.of("site.ae", SITE, "a.ae", "si"));
    assertTrue(designFile.completion("a.ae", 2).isEmpty());
    assertEquals(
        List.of(new EditorQuery.Completion("cells", EditorQuery.CompletionKind.BLOCK, "kernel")),
        queries(Map.of("site.ae", SITE, "a.ae", "ce")).completion("a.ae", 2));
  }

  @Test
  void memberCompletionAndHoverUseTheDeclaredMembersOfTheSiteAndDesignBlocks() {
    String site = "site test { ";
    assertEquals(
        List.of(
            new EditorQuery.Completion("bounds", EditorQuery.CompletionKind.MEMBER, "BOX"),
            new EditorQuery.Completion(
                "dimension", EditorQuery.CompletionKind.MEMBER, "RESOURCE_ID"),
            new EditorQuery.Completion(
                "language", EditorQuery.CompletionKind.MEMBER, "LANGUAGE_VERSION"),
            new EditorQuery.Completion("uses", EditorQuery.CompletionKind.MEMBER, "USES")),
        queries(Map.of("site.ae", site)).completion("site.ae", site.length()));

    String hovered = "site test { dimension = \"minecraft:overworld\" bounds = {} }";
    var siteQueries = queries(Map.of("site.ae", hovered));
    int dimension = hovered.indexOf("dimension");
    assertEquals(
        "dimension: RESOURCE_ID (required) @ " + dimension + "-" + (dimension + 9),
        shown(siteQueries.hover("site.ae", dimension).orElseThrow()));
    int bounds = hovered.indexOf("bounds");
    assertEquals(
        "bounds: BOX (required) @ " + bounds + "-" + (bounds + 6),
        shown(siteQueries.hover("site.ae", bounds).orElseThrow()));

    String cells = "cells floor { ";
    assertEquals(
        List.of(
            new EditorQuery.Completion("adopt", EditorQuery.CompletionKind.MEMBER, "ADOPTION"),
            new EditorQuery.Completion("block", EditorQuery.CompletionKind.MEMBER, "RESOURCE_ID"),
            new EditorQuery.Completion("box", EditorQuery.CompletionKind.MEMBER, "BOX"),
            new EditorQuery.Completion(
                "properties", EditorQuery.CompletionKind.MEMBER, "PROPERTIES")),
        queries(Map.of("site.ae", SITE, "a.ae", cells)).completion("a.ae", cells.length()));
  }

  @Test
  void formattingIsCanonicalAndDoesNotRequireBinding() {
    var queries =
        queries(
            Map.of(
                "site.ae", SITE, "a.ae", "unknown name { value=\"😀\" }", "bad.ae", "cells x {"));
    assertEquals(Optional.of("unknown name {\n  value = \"😀\"\n}\n"), queries.format("a.ae"));
    assertEquals(Optional.empty(), queries.format("bad.ae"));
    var canonical = queries(Map.of("site.ae", SITE, "a.ae", "cells floor {}\n"));
    assertEquals(Optional.of("cells floor {}\n"), canonical.format("a.ae"));
  }

  @Test
  void diagnosticHoverPrecedesKindAndUsesCodePointRangesAfterCrLf() {
    String text = "#😀\r\nroad route { target = \"floor\" }";
    var finding =
        new Finding.Plain(
            Code.SYNTAX, Cause.UNEXPECTED_CHARACTER, new Place.Position("a.ae", 2, 1));
    var result =
        new EditorResult(
            List.of(new EditorResult.Diagnostic(finding, Finding.Standing.ERROR)),
            Map.of(
                "site.ae",
                new EditorResult.Source(SITE.getBytes(StandardCharsets.UTF_8)),
                "a.ae",
                new EditorResult.Source(text.getBytes(StandardCharsets.UTF_8))),
            List.of(),
            Optional.empty(),
            Optional.of(METADATA),
            Optional.empty(),
            NOTHING_RAN);
    var queries = new EditorQueries(result);

    assertEquals(
        "AE1001 unexpected_character @ 4-8", shown(queries.hover("a.ae", 5).orElseThrow()));
    assertEquals(
        "target: ELEMENT (required) @ 17-23", shown(queries.hover("a.ae", 18).orElseThrow()));
  }

  /// Looking from each header for its closing brace to the end of the file takes many minutes on
  /// this text.
  @Test
  void headersWithoutAnEndAreReadInOnePass() {
    assertEquals(List.of("block", "file", "target"), labelsAtTheEndOfMany("road r {\n"));
  }

  /// The closing delimiter of a value that a block leaves open lies past the next header, if
  /// anywhere. Looking for it to the end of the file takes many minutes on these texts.
  @Test
  void valuesWithoutAnEndAreReadInOnePass() {
    for (String line : List.of("road r { block = {\n", "road r { block = [\n")) {
      assertEquals(List.of("file", "target"), labelsAtTheEndOfMany(line));
    }
  }

  /// The completions at the end of a design of 80,000 such lines.
  private static List<String> labelsAtTheEndOfMany(String line) {
    String text = line.repeat(80_000);
    return assertTimeoutPreemptively(
        Duration.ofSeconds(30),
        () ->
            queries(Map.of("site.ae", SITE, "a.ae", text))
                .completion("a.ae", text.length())
                .stream()
                .map(EditorQuery.Completion::label)
                .toList());
  }

  /// A hover's title and range, which are what these tests pin.
  private static String shown(EditorQuery.Hover hover) {
    return hover.doc().title() + " @ " + hover.range().start() + "-" + hover.range().end();
  }
}
