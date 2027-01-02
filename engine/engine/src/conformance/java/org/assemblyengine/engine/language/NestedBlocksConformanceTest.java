package org.assemblyengine.engine.language;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.editor.Explanation;
import org.assemblyengine.engine.editor.MemberEdit;
import org.assemblyengine.engine.language.explain.Explainer;
import org.assemblyengine.engine.layout.ElementScope;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.NestedBlock;
import org.junit.jupiter.api.Test;

/// The nested spelling keeps its own layout, while the equivalent rows stay a list.
class NestedBlocksConformanceTest {
  private static final Path FIXTURES =
      Path.of(System.getProperty("assembly.fixtureRoot"), "nested-blocks");
  private static final String COMPONENT = "example.pulses";
  private static final Name SCOPE = new Name("tempo");
  private static final Name PULSE = new Name("pulse");
  private static final NestedBlock BLOCK =
      new NestedBlock(
          new Name("sequence"),
          new Name("steps"),
          PULSE,
          new Name("key"),
          true,
          Map.of(PULSE, new Name("parent")));
  private static final Kinds.Declared STEPS =
      new Kinds.Declared(
          Kinds.Type.RECORDS,
          false,
          List.of(),
          List.of(
              field(Member.definesName(new Name("key"), SCOPE)),
              field(Member.optional(Member.refersToName(new Name("parent"), SCOPE))),
              new Kinds.Field("beats", Kinds.Type.INTEGER, List.of()),
              new Kinds.Field("bounds", Kinds.Type.BOX, true, List.of())),
          false);
  private static final Kinds KINDS =
      new Kinds(
          Map.of(COMPONENT, Map.of("sequence", Map.of("steps", STEPS))),
          Map.of(),
          Map.of(),
          Map.of(),
          Map.of(),
          Map.of(COMPONENT, List.of(BLOCK)));

  private static Kinds.Field field(Member declaration) {
    return new Kinds.Field(
        declaration.name().text(),
        Kinds.Type.NAME,
        declaration.presence() == Member.Presence.OPTIONAL,
        List.of(),
        declaration.names());
  }

  private static Map<String, byte[]> files(byte[] design) {
    String site =
        "site test { language = 1 dimension = \"minecraft:overworld\" "
            + "bounds = { min = [0, 0, 0] max = [9, 9, 9] } uses = [\"example.pulses\"] }";
    return Map.of("site.ae", site.getBytes(StandardCharsets.UTF_8), "design.ae", design);
  }

  private static Site.Extension element(byte[] design) {
    var result = TestSites.compile(files(design), KINDS);
    var site = (Site) assertInstanceOf(Outcome.Done.class, result, result.toString()).value();
    return site.extensions().getFirst();
  }

  private static byte[] fixture(String name) throws IOException {
    return Files.readAllBytes(FIXTURES.resolve(name));
  }

  private static byte[] format(byte[] input) {
    var result = Formatter.formatDesign("design.ae", input);
    return ((CanonicalText) assertInstanceOf(Outcome.Done.class, result, result.toString()).value())
        .bytes();
  }

  @Test
  void formatsParentsAndLeavesWithoutFlattening() throws IOException {
    byte[] canonical = fixture("canonical.ae");
    assertArrayEquals(canonical, format(fixture("nested.ae")));
    assertArrayEquals(canonical, format(canonical));
  }

  @Test
  void preservesTheFlatSpelling() throws IOException {
    byte[] flat = fixture("flat.ae");
    assertArrayEquals(flat, format(flat));
  }

  @Test
  void expandedRowsAndSolverTextsMatchTheFlatSpelling() throws IOException {
    var flat = element(fixture("flat.ae"));
    var nested = element(fixture("canonical.ae"));
    assertEquals(flat.members(), nested.members());
    assertEquals(flat.texts(), nested.texts());
    var origins = nested.rowSources().get("steps");
    assertEquals(List.of(2, 4, 6), origins.stream().map(row -> row.block().line()).toList());
    var echo = origins.get(1);
    assertEquals(new Place.Position("design.ae", 4, 11), echo.fields().get("key"));
    assertEquals(new Place.Position("design.ae", 4, 5), echo.fields().get("parent"));
    assertEquals(new Place.Position("design.ae", 4, 26), echo.fields().get("beats"));
    var parsed =
        files(fixture("canonical.ae")).entrySet().stream()
            .map(file ->
                ((Outcome.Done<Parsed>) SourceReader.read(file.getKey(), file.getValue())).value())
            .toList();
    var bound = Binder.bind(parsed, KINDS, _ -> false, List.of());
    var design =
        ((Outcome.Done<BoundSite>) bound)
            .value().files().stream()
                .filter(file -> file.parsed().source().path().equals("design.ae"))
                .findFirst()
                .orElseThrow();
    var source = design.parsed().source();
    var values =
        BindingProjection.members(
            source, design.blocks().getFirst(), BindingProjection.ends(source));
    assertEquals(echo, values.get("steps").rowSources().get(1));
  }

  @Test
  void sameNamesUnderDifferentParentsGiveDifferentPaths() {
    var source =
        "sequence dawn { pulse high { beats = 4 pulse sub { beats = 2 } } "
            + "pulse low { beats = 3 pulse sub { beats = 1 } } }";
    var rows =
        (Site.MemberValue.RecordsValue)
            element(source.getBytes(StandardCharsets.UTF_8)).members().get("steps");
    assertEquals(new Site.MemberValue.NameValue("dawn_high_sub"), rows.records().get(1).get("key"));
    assertEquals(new Site.MemberValue.NameValue("dawn_low_sub"), rows.records().get(3).get("key"));
  }

  @Test
  void localizesQualifiedElementHeadersAndFieldsBeforeExpandingPaths() {
    String source = "sequence song.dawn { pulse high { beats = 4 target = song.dusk } }";
    var read = SourceReader.readDesign("song/design.ae", source.getBytes(StandardCharsets.UTF_8));
    var parsed = ((Outcome.Done<Parsed>) read).value();
    var findings = new ArrayList<Finding>();
    var fields = new ArrayList<>(Binder.fields(Map.of("steps", STEPS)).getFirst().fields());
    fields.add(new BuiltIn.Field("target", BuiltIn.Kind.ELEMENT));
    var list =
        new BuiltIn.Field(
            "steps", BuiltIn.Kind.RECORDS, false, List.of(), fields, java.util.Optional.empty());
    var scoped = new ScopedDesign(ElementScope.of("song"), parsed.source(), findings);
    var local = scoped.extension(parsed.blocks().getFirst(), List.of(list), List.of(BLOCK));
    var expanded =
        NestedRows.expand(parsed.source(), local, List.of(BLOCK), List.of(list), findings);
    assertEquals(List.of(), findings);
    var steps = Shapes.members(expanded.block().body()).getFirst();
    var row = Shapes.records(steps.value()).orElseThrow().getFirst();
    var members = Shapes.members(row);
    assertEquals(
        "dawn_high",
        org.assemblyengine.engine.language.syntax.Canonical.valueText(members.getFirst()));
    assertEquals(
        "dusk", org.assemblyengine.engine.language.syntax.Canonical.valueText(members.getLast()));
  }

  @Test
  void refusesBlocksInsideKernelAndBoxRecords() {
    String source =
        "protection quiet { pulse high {} box = { min = [0, 0, 0] "
            + "pulse low {} max = [1, 1, 1] } }";
    var findings = TestSites.check(files(source.getBytes(StandardCharsets.UTF_8)), KINDS);
    assertEquals(2, findings.size(), findings.toString());
    assertEquals(
        List.of(Cause.UNKNOWN, Cause.UNKNOWN), findings.stream().map(Finding::cause).toList());
  }

  @Test
  void explainsTheOwningRowAndNeverOffersAListMemberInsideIt() {
    var unknown = explain("pulse high { beats = 4 step = 1 }");
    assertTrue(unknown.summary().contains("pulse high"), unknown.summary());
    assertTrue(
        unknown.summary().contains("the available fields are `parent` (NAME), `bounds` (BOX)"),
        unknown.summary());
    assertFalse(unknown.summary().contains("beats"), unknown.summary());
    assertEquals(List.of(), unknown.fixes());
    var explicit = explain("pulse high { key = manual beats = 4 }");
    assertTrue(explicit.summary().contains("header"), explicit.summary());
    assertTrue(explicit.steps().getFirst().text().contains("explicit"));
    var missing = explain("pulse high {}");
    assertTrue(missing.summary().contains("pulse high"), missing.summary());
    assertTrue(missing.steps().getFirst().text().contains("beats ="));
    var wrong = explain("pulse high { beats = bad }");
    assertTrue(wrong.summary().contains("integer"), wrong.summary());
    for (String mixed :
        List.of("steps = [] pulse high { beats = 4 }", "pulse high { beats = 4 } steps = []")) {
      var explanation = explain(mixed);
      assertTrue(
          explanation.summary().contains("both as a list and as blocks"), explanation.summary());
      assertEquals(List.of(), explanation.fixes());
    }
  }

  @Test
  void explainsMissingAndUnknownCornersInsideTheNestedBox() {
    var missing = explain("pulse high { beats = 4 bounds = { min = [0, 0, 0] } }");
    assertTrue(missing.summary().contains("box `bounds` of `pulse high`"), missing.summary());
    assertTrue(missing.summary().contains("missing `max`"), missing.summary());
    assertTrue(missing.steps().getFirst().text().contains("inside the box"));
    var unknown =
        explain("pulse high { beats = 4 bounds = { min = [0, 0, 0] max = [2, 2, 2] key = 1 } }");
    assertTrue(unknown.summary().contains("box `bounds` of `pulse high`"), unknown.summary());
    assertTrue(unknown.summary().contains("all its members are supplied"), unknown.summary());
    assertEquals("Remove `key`.", unknown.steps().getFirst().text());
    assertTrue(!unknown.summary().contains("beats"), unknown.summary());
    assertEquals(List.of(), unknown.fixes());
  }

  @Test
  void normalizesANumberInsideANestedBlock() {
    String source = "sequence dawn { pulse high { ratio = 2/4 } }";
    assertEquals(
        "sequence dawn {\n  pulse high { ratio = 1/2 }\n}\n",
        new String(format(source.getBytes(StandardCharsets.UTF_8)), StandardCharsets.UTF_8));
  }

  @Test
  void appliesAQuotedWordFixAtTheWrittenFieldInTheChild() {
    String source = "pulse high { beats = 4 } pulse low { parent = \"dawn_high\" beats = 2 }";
    var explanation = explain(source);
    var fix = explanation.fixes().getFirst().edits().getFirst();
    String design = "sequence dawn { " + source + " }";
    String repaired =
        design.substring(0, fix.range().start()) + fix.text() + design.substring(fix.range().end());
    assertEquals(
        List.of(), TestSites.check(files(repaired.getBytes(StandardCharsets.UTF_8)), KINDS));
  }

  /// Both edit paths target the same synthetic list while keeping each row's box spelling.
  @Test
  void nestedBoxEditsKeepBothFormsAndFieldOrder() {
    String path = "design.ae";
    var start = new Place.Position(path, 1, 1);
    var fields =
        List.of(
            new EditorResult.Field(
                "key",
                "NAME",
                false,
                List.of(),
                java.util.Optional.of(
                    new EditorResult.LocalNames("tempo", EditorResult.NameUse.DEFINES))),
            new EditorResult.Field(
                "parent",
                "NAME",
                true,
                List.of(),
                java.util.Optional.of(
                    new EditorResult.LocalNames("tempo", EditorResult.NameUse.REFERS))),
            new EditorResult.Field("beats", "INTEGER", List.of()),
            new EditorResult.Field("bounds", "BOX", true, List.of()));
    var members =
        Map.of(
            "steps",
            new MemberEdit.Declaration("RECORDS", false, List.of(), fields, List.of(BLOCK)));
    var source =
        """
        sequence dawn {
          pulse high { beats = 4 bounds = { min = [0, 0, 0] max = [0, 0, 0] } }
          pulse low { beats = 3 bounds = { size = [1, 1, 1] at = [0, 0, 0] } }
        }
        """
            .getBytes(StandardCharsets.UTF_8);
    var zero = new JsonInteger(0);
    var box =
        new JsonObject(
            Map.of(
                "min", new JsonArray(List.of(zero, zero, zero)),
                "max", new JsonArray(List.of(new JsonInteger(2), zero, zero))));
    var rows =
        new JsonArray(
            List.of(
                new JsonObject(
                    Map.of(
                        "key",
                        new JsonString("dawn_high"),
                        "beats",
                        new JsonInteger(4),
                        "bounds",
                        box)),
                new JsonObject(
                    Map.of(
                        "key",
                        new JsonString("dawn_low"),
                        "beats",
                        new JsonInteger(3),
                        "bounds",
                        box))));
    var edit =
        MemberPrinter.edit(
            path, source, start, members, "steps", rows, List.of(), Map.of(), Map.of());
    String text =
        "[{ key = dawn_high beats = 4 bounds = { at = [0, 0, 0] size = [3, 1, 1] } },"
            + " { key = dawn_low beats = 3 bounds = { min = [0, 0, 0] max = [2, 0, 0] } }]";
    var proposal =
        MemberPrinter.proposal(
            path, source, start, members, Map.of("steps", text), List.of(), Map.of(), Map.of());
    for (var result : List.of(edit, proposal)) {
      var block = assertInstanceOf(MemberEdit.Edited.class, result).block();
      assertTrue(block.contains("bounds = { min = [0, 0, 0] max = [2, 0, 0] }"), block);
      assertTrue(block.contains("bounds = { size = [3, 1, 1] at = [0, 0, 0] }"), block);
    }
  }

  private static Explanation explain(String body) {
    String source = "sequence dawn { " + body + " }";
    var inputs = files(source.getBytes(StandardCharsets.UTF_8));
    var findings = TestSites.check(inputs, KINDS);
    assertEquals(1, findings.size(), findings.toString());
    var sources = new java.util.LinkedHashMap<String, EditorResult.Source>();
    inputs.forEach((path, bytes) -> sources.put(path, new EditorResult.Source(bytes)));
    var fields =
        List.of(
            new EditorResult.Field("key", "NAME", List.of()),
            new EditorResult.Field("parent", "NAME", true, List.of()),
            new EditorResult.Field("beats", "INTEGER", List.of()),
            new EditorResult.Field("bounds", "BOX", true, List.of()));
    var kind =
        new EditorResult.Kind(
            COMPONENT,
            "sequence",
            Map.of("steps", "RECORDS"),
            List.of(),
            List.of(),
            java.util.Optional.empty(),
            java.util.Set.of(),
            Map.of(),
            Map.of("steps", fields),
            java.util.Optional.empty(),
            Map.of(),
            EditorResult.Presentation.EMPTY,
            Map.of(),
            java.util.Set.of(),
            java.util.Optional.empty(),
            java.util.Optional.empty(),
            List.of(BLOCK));
    var metadata = new EditorResult.Metadata(List.of(kind), Map.of(), List.of());
    var status =
        new EditorResult.Status(
            new EditorResult.Stored.Unselected(), new EditorResult.Stored.Unselected(), List.of());
    var result =
        new EditorResult(
            List.of(),
            sources,
            List.of(),
            java.util.Optional.empty(),
            java.util.Optional.of(metadata),
            java.util.Optional.empty(),
            status);
    return new Explainer(result).explain(findings.getFirst());
  }

  @Test
  void refusesTheLaterEntryAndPointsAtTheOriginalToken() {
    var first = "pulse high { beats = 4 }";
    refused(first + " pulse high { beats = 2 }", Cause.DUPLICATE_NAME, "high");
    refused(
        "pulse high { beats = 4 pulse sub { beats = 2 } } pulse high_sub { beats = 3 }",
        Cause.DUPLICATE_NAME,
        "high_sub");
    refused(first + " steps = []", Cause.DUPLICATE, "steps");
    refused("steps = [] " + first, Cause.DUPLICATE, "pulse");
    refused("pulse high { key = manual beats = 3 }", Cause.DUPLICATE, "key");
    refused("pulse high { beats = bad }", Cause.WRONG_TYPE, "bad");
    refused("pulse high {}", Cause.MISSING, "pulse");
    refused("pulse high { beats = 2 echo sub {} }", Cause.UNKNOWN, "echo");
    refused("steps = [{ key = mark beats = 1 pulse high {} }]", Cause.UNKNOWN, "pulse");
  }

  private static void refused(String body, Cause cause, String token) {
    String source = "sequence dawn { " + body + " }";
    var findings = TestSites.check(files(source.getBytes(StandardCharsets.UTF_8)), KINDS);
    assertEquals(1, findings.size(), findings.toString());
    assertEquals(cause, findings.getFirst().cause());
    int column = source.lastIndexOf(token) + 1;
    assertEquals(new Place.Position("design.ae", 1, column), findings.getFirst().place());
  }
}
