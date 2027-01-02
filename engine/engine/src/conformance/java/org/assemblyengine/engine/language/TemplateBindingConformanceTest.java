package org.assemblyengine.engine.language;

import static org.assemblyengine.engine.language.TemplateFixtures.read;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.regex.Pattern;
import org.assemblyengine.engine.FindingContext;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.core.SourceRange;
import org.assemblyengine.engine.editor.EditorQuery;
import org.junit.jupiter.api.Test;

/// Exercise the binding contract against written examples and exact source ranges.
class TemplateBindingConformanceTest {
  private final TemplateFixtures fixtures = new TemplateFixtures();

  TemplateBindingConformanceTest() throws IOException {}

  private static BoundSite bound(Outcome<BoundSite> result) {
    return (BoundSite) assertInstanceOf(Outcome.Done.class, result, result.toString()).value();
  }

  private static List<Finding> refused(Outcome<?> result) {
    if (result instanceof Outcome.Refused<?> failure) return failure.findings();
    throw new AssertionError("Expected a refusal");
  }

  private static List<Object> inputs(BoundSite bound) {
    return Sites.of(bound).extensions().stream()
        .map(element ->
            (Object)
                List.of(
                    element.name(),
                    element.kind(),
                    element.members(),
                    element.texts(),
                    element.defaults()))
        .toList();
  }

  @Test
  void expandedInputsMatchTheWrittenOutForms() throws IOException {
    for (String name : List.of("compatibility", "nested", "files", "scope", "format")) {
      String definitions = name.equals("files") ? read("files/definitions") : "";
      String library = List.of("files", "scope").contains(name) ? read(name + "/library") : "";
      var result = fixtures.bind(read(name + "/written"), definitions, library);
      assertEquals(
          inputs(bound(fixtures.bind(read(name + "/ordinary")))), inputs(bound(result)), name);
    }
  }

  @Test
  void incompleteInstancesPointToTheirNameAndOrdinaryBlocksKeepTheirType() throws IOException {
    check(read("partial/written"), read("partial/findings").lines().toList());
    var failures = refused(fixtures.bind(read("partial/written") + "template plain {}"));
    assertEquals(2, failures.size());
    assertEquals(range(8, 1, 9).start(), failures.getLast().place());
    assertEquals(List.of(), failures.getLast().marks());
  }

  @Test
  void aDowngradeCannotReplaceElementOrigins() {
    String design = "template amber = ink downgrade amber = warning";
    String definitions =
        " ".repeat(100)
            + "template template ink { each = 2 } "
            + "template downgrade warning { code = \"AE4090\" reason = \"example\" }";
    var inspection = fixtures.inspect(design, definitions, "");
    assertEquals(List.of(), inspection.findings());
    assertEquals(
        "main/wash.ae",
        inspection.elements().orElseThrow().getFirst().members().get("each").start().path());
    var site = bound(fixtures.bind(design, definitions, ""));
    var file = site.files().get(2).parsed();
    var written = TemplateSources.block(file.source(), file.blocks().getLast());
    assertTrue(site.expansion().origins(written).containsKey("code"));
    assertFalse(site.expansion().origins("amber").containsKey("code"));
  }

  @Test
  void libraryCallsAndFilesResolveInTheirSupplyingScope() {
    var result =
        fixtures.bind("template template ink { each = 1 }", "", "template template std_wash = ink");
    assertEquals(List.of("AE2703"), refused(result).stream().map(f -> f.code().text()).toList());
    String library =
        "template template std_ink(path) { each = 1 file = $path } "
            + "template template std_wash(path = \"ink.json\") = std_ink(path = $path)";
    var site = bound(fixtures.bind("template pale = std_wash", "", library));
    assertEquals(
        ".ae/libraries/" + "a".repeat(64) + "/data/ink.json",
        ((Site.MemberValue.DataFileValue)
                Sites.of(site).extensions().getFirst().members().get("file"))
            .path());
    refused(fixtures.bind("template pale = std_wash(path = \"ink.json\")", "", library));
  }

  @Test
  void libraryRowsUseOnlyTheirOwnComponentsEvenWhenTheAssemblyCallsThem() throws IOException {
    var library = read("row-scope/library");
    var design = read("row-scope/written");
    bound(fixtures.bind(design, "", library));
    var isolated = new TemplateFixtures(List.of(), List.of("chime"));
    for (var caller : List.of("", "chime dawn {}", design)) {
      checkFindings(
          TemplateFixtures.LIBRARY + "/design.ae",
          library,
          isolated.bind(caller, "", library),
          List.of("AE2002 not_accepted | 1 pulse"));
    }
  }

  @Test
  void aRowTemplateNeedsOneVisibleDeclarationOfItsWord() throws IOException {
    var ambiguous = new TemplateFixtures(List.of(), List.of("chime", "bell"));
    var source = "template pulse note { count = 1 }";
    checkFindings(source, ambiguous.bind(source), List.of("AE2002 ambiguous | 1 pulse"));
    bound(ambiguous.bind("chime dawn { pulse high { count = 1 } }"));
  }

  @Test
  void localDefaultsAndForwardedLiteralsCannotCaptureCallerRows() {
    for (String design :
        List.of(
            "template pulse note(n = dawn_high) { count = 1 parent = $n }",
            "template pulse note(n = dawn_high) { count = 1 parent = $n }\n"
                + "chime dawn { pulse high { count = 1 } pulse low = note }",
            "template pulse note(n) { count = 1 parent = $n }\n"
                + "template pulse pair = note(n = dawn_high)")) {
      var failures = refused(fixtures.bind(design));
      assertEquals(1, failures.size(), failures.toString());
      assertEquals("AE2520", failures.getFirst().code().text());
    }
    check(
        "template glint dot(n = blue) { echo = $n tone = $n } chime blue {}",
        List.of("AE2701 invalid_default | 1 blue | 1 2 $n"));
  }

  @Test
  void nestedReferencesKeepTheirDefiningPathThroughDefaultsAndForwarding() {
    String design =
        """
        template pulse note(n) { count = 1 parent = $n }
        template chime band(n = high) {
          pulse high { count = 1 }
          pulse low = note(n = $n)
        }
        template chime duet = band
        chime dawn = duet
        chime dusk = duet
        """;
    var site = bound(fixtures.bind(design));
    var written =
        """
        chime dawn { pulse high { count = 1 } pulse low { count = 1 parent = dawn_high } }
        chime dusk { pulse high { count = 1 } pulse low { count = 1 parent = dusk_high } }
        """;
    assertEquals(inputs(bound(fixtures.bind(written))), inputs(site));
  }

  @Test
  void aSharedWordOnlyGetsTheInstancePathAtItsReferenceUse() {
    String ordinary =
        """
        chime dawn {
          pulse high { count = 1 parent = dawn_high }
          taps = [{ key = high count = 2 }]
        }
        """;
    var expected = inputs(bound(fixtures.bind(ordinary)));
    for (String definition :
        List.of(
            """
            template chime band(n = high) {
              pulse high { count = 1 parent = $n }
              taps = [{ key = $n count = 2 }]
            }
            """,
            """
            template pulse note(n) { count = 1 parent = $n }
            template chime band(n = high) {
              pulse high = note(n = $n)
              taps = [{ key = $n count = 2 }]
            }
            """,
            """
            template chime base(n) {
              taps = [{ key = $n count = 2 }]
              pulse high { count = 1 parent = $n }
            }
            template chime band = base(n = high)
            """)) {
      assertEquals(expected, inputs(bound(fixtures.bind(definition + "chime dawn = band"))));
    }
  }

  @Test
  void inheritedLiteralKeysStayUnqualifiedInAForwardingDefinition() {
    String definition =
        """
        template chime band(p) {
          beats = [{ key = high count = 1 }, { key = low parent = $p count = 2 }]
        }
        template chime duet = band(p = high)
        chime dawn = duet
        """;
    String ordinary =
        "chime dawn { beats = [{ key = high count = 1 }, { key = low parent = high count = 2 }] }";
    assertEquals(inputs(bound(fixtures.bind(ordinary))), inputs(bound(fixtures.bind(definition))));
  }

  @Test
  void rowTemplatesResolveRelativeNamesBeneathEachCallingHeader() {
    String definition =
        """
        template pulse note(n) { count = 1 parent = $n }
        template pulse pair {
          count = 1
          pulse echo { count = 2 }
        }
        template chime band {
          pulse high = pair
          pulse low = note(n = high_echo)
        }
        chime main.dawn = band
        """;
    String ordinary =
        """
        chime main.dawn {
          pulse high { count = 1 pulse echo { count = 2 } }
          pulse low { count = 1 parent = dawn_high_echo }
        }
        """;
    assertEquals(inputs(bound(fixtures.bind(ordinary))), inputs(bound(fixtures.bind(definition))));
  }

  @Test
  void unusedDefinitionsCheckNestedPathsAndLiteralRowsOnce() {
    check(
        "template chime band { pulse high { count = 1 } pulse high { count = 2 } }",
        List.of("AE2520 duplicate_name | 1 2 high"));
    check("template pulse note { key = high count = 1 }", List.of("AE2003 duplicate | 1 key"));
    check(
        "template chime band { marks = [{ count = 1 count = 2 }] }",
        List.of("AE2003 duplicate | 1 2 count | 1 1 count"));
    check(
        "template chime band { marks = [{}] } chime dawn = band chime dusk = band",
        List.of("AE2003 missing | 1 2 {"));
    check(
        "chime dawn { marks = [{ count = 1 each skip {} }] }",
        List.of("AE2709 not_accepted | 1 each"));
  }

  @Test
  void closedContributionsFailOnceAtTheirDefinitionWithOrWithoutCallers() throws IOException {
    var definitions = read("closed/definitions");
    var expected = read("closed/findings").lines().toList();
    for (var design : List.of("", read("closed/written"))) {
      checkFindings("main/wash.ae", definitions, fixtures.bind(design, definitions, ""), expected);
    }
  }

  @Test
  void nestedCallsCanCompletePartialRowsBeforeTheEnclosingTemplateIsUsed() {
    check(
        """
        template pulse note {}
        template chime band { pulse high = note { count = 1 } }
        chime dawn = band
        """,
        List.of());
    check(
        "template chime band { pulse high = absent }",
        List.of("AE2703 unknown_template | 1 absent"));
  }

  @Test
  void onlyNestedChildrenInferAParent() {
    check(
        "template pulse note { count = 1 } "
            + "chime dawn { pulse high = note pulse low { parent = dawn_high count = 2 } }",
        List.of());
    check(
        "template chime band { pulse high { count = 1 pulse low { parent = high count = 2 } } }",
        List.of("AE2003 duplicate | 1 parent"));
  }

  @Test
  void inheritedChildrenCollideInEitherOrderAndThroughAliases() {
    String notes =
        """
        template pulse note { count = 1 pulse echo { count = 2 } }
        template pulse alias = note
        """;
    for (String target : List.of("note", "alias")) {
      for (String calls : List.of("", "\nchime dawn = pair chime dusk = pair")) {
        String nested = "pulse high = " + target;
        String sibling = "pulse high_echo { count = 3 }";
        check(
            notes + "template chime pair { " + sibling + " " + nested + " }" + calls,
            List.of("AE2520 duplicate_name | 3 " + target + " | 3 high_echo"));
        check(
            notes + "template chime pair { " + nested + " " + sibling + " }" + calls,
            List.of("AE2520 duplicate_name | 3 high_echo"));
      }
    }
  }

  @Test
  void inheritedParentFieldsConflictOnlyWhereTheParentIsInferred() {
    String notes =
        """
        template pulse note(related) { count = 1 parent = $related }
        template pulse alias(x) = note(related = $x)
        """;
    for (String calls :
        List.of("", "\nchime dawn = pair(x = dawn_high) chime dusk = pair(x = dusk_high)")) {
      check(
          notes
              + "template chime pair(x) { pulse high { count = 1 pulse low = note(related = $x) } }"
              + calls,
          List.of("AE2003 duplicate | 3 note | 1 parent"));
      check(
          notes
              + "template chime pair(x) { pulse high { count = 1 pulse low = alias(x = $x) } }"
              + calls,
          List.of("AE2003 duplicate | 3 alias | 1 parent"));
    }
    check(
        notes + "chime dawn { pulse high { count = 1 } pulse low = alias(x = dawn_high) }",
        List.of());
  }

  @Test
  void anOverrideReplacesTheDefiningDefaultEvenWithTheSameWord() {
    String base = "template chime band(k = high) { beats = [{ key = $k count = 1 }] }\n";
    for (String alias :
        List.of(
            "template chime alias = band(k = high)",
            "template chime alias(x = high) = band(k = $x)")) {
      check(base + alias + "\nchime dawn = alias", List.of());
    }
    check(
        base.replace("count = 1 }", "count = 1 }, { key = low count = 2 }")
            + "template chime alias = band(k = low)",
        List.of("AE2520 duplicate_name | 2 band | 2 low"));
  }

  @Test
  void inheritedPathsAndLiteralNamesAreCheckedOnceAtTheDefinition() {
    for (String calls : List.of("", "\nchime dawn = band2 chime dusk = band2")) {
      check(
          "template chime band { pulse high { count = 1 } }\n"
              + "template chime band2 = band { pulse high { count = 2 } }"
              + calls,
          List.of("AE2520 duplicate_name | 2 high"));
      check(
          "template chime band2 { beats = [{ key = high count = 1 }, { key = high count = 2 }] }"
              + calls,
          List.of("AE2520 duplicate_name | 1 2 high | 1 1 high"));
    }
  }

  @Test
  void namedRowsInInputsAreRejectedAtEach() {
    check(
        "template template ink(n = { each first {} }) { each = $n }",
        List.of("AE2709 not_accepted | 1 1 each"));
    check(
        "template template ink(n) { each = $n }\ntemplate pale = ink(n = { each first {} })",
        List.of("AE2709 not_accepted | 2 each"));
  }

  @Test
  void rejectedArgumentsStillUseTheirWrittenInputs() {
    String ink = "template template ink(n) { each = $n }\n";
    check(
        ink + "template template wash(n) = ink(n = 1, n = $n)",
        List.of("AE2704 duplicate | 2 3 n | 2 2 n"));
    check(
        ink + "template template wash(n) = ink(n = 1, other = $n)",
        List.of("AE2704 unknown_input | 2 other"));
    check(
        ink + "template template wash(n) = ink(n = 1, other = { count = $n })",
        List.of("AE2704 unknown_input | 2 other"));
  }

  @Test
  void failedCallsReserveNamesAndConsumeWrittenInputs() {
    check(
        "template template ink(n) = missing(n = $n)",
        List.of("AE2703 unknown_template | 1 missing"));
    check(
        "template pale = missing protection guard { allows = [pale] "
            + "box = { min = [0, 0, 0] max = [0, 0, 0] } }",
        List.of("AE2703 unknown_template | 1 missing"));
    check(
        "template template ink { each = 2 } owns ink { roles = [\"core:base\"] } "
            + "downgrade ink { code = \"AE5007\" reason = \"example\" }",
        List.of("AE2005 duplicate_name | 1 1 ink | 1 2 ink | 1 3 ink"));
  }

  @Test
  void publicInspectionProjectsCrossFileValuesAndPreservesElementOrder() throws IOException {
    var inspection =
        fixtures.inspect(read("files/written"), read("files/definitions"), read("files/library"));
    assertEquals(List.of(), inspection.findings());
    var elements = inspection.elements().orElseThrow();
    assertEquals(
        List.of("main.pale", "main.dark"),
        elements.stream().map(SiteCheck.BoundElement::name).toList());
    assertEquals("main/wash.ae", elements.getFirst().members().get("template").start().path());
    var each = elements.getLast().members().get("each");
    assertEquals(".ae/libraries/" + "a".repeat(64) + "/design.ae", each.start().path());
    assertEquals(each.start().column() + 1, each.end().column());
  }

  @Test
  void substitutionsCanFillCoordinatesAndWholePositionsWithoutChangingTheDefinition() {
    String design =
        """
        template glint dot(at, height = 4) {
          box = { min = $at max = [5, $height, 6] }
          points = [$at, [5, $height, 6]]
          shade = "minecraft:stone"
        }
        glint amber = dot(at = [2, 2, 3])
        glint blue = dot(at = [1, 3, 4], height = 5)
        """;
    var site = bound(fixtures.bind(design));
    var amber = site.expansion().origins("amber");
    assertEquals(amber.get("box.min").token(), amber.get("points[0]").token());
    assertEquals(amber.get("box.max[1]").token(), amber.get("points[1][1]").token());
    assertEquals(1, amber.get("box.max[1]").token().start().line());
    assertEquals(7, site.expansion().origins("blue").get("box.max[1]").token().start().line());
    assertEquals(List.of("amber"), site.expansion().names(amber.get("").token()));
    assertEquals(
        List.of(design),
        site.files().stream()
            .filter(file -> file.parsed().source().path().equals("main/design.ae"))
            .map(file -> file.parsed().source().spelling(0, file.parsed().source().length()))
            .toList());
  }

  @Test
  void aLiteralNameCannotCaptureOneFromAnInstance() {
    String design =
        """
        template chime band { beats = [{ key = high count = 2 parent = outside }] }
        chime dawn = band {}
        """;
    check(design, List.of("AE2520 undefined_name | 1 outside"));
  }

  @Test
  void declarationCollisionsHaveOnePrimaryAndAllRelatedNames() {
    check(
        """
        template template ink { each = 1 }
        template pale = ink
        template pale = ink
        template pale { each = 3 }
        """,
        List.of("AE2005 duplicate_name | 2 pale | 3 pale | 4 pale"));
  }

  @Test
  void projectionKeepsTheDistinctCallsForSharedRowTokens() throws IOException {
    String written = read("nested/written");
    var inspection = fixtures.inspect(written, "", "");
    var index = inspection.boundSite().orElseThrow().expansion();
    var elements = inspection.elements().orElseThrow();
    var dawn = elements.getFirst().members().get("beats");
    var dusk = elements.getLast().members().get("beats");
    assertEquals(index.origins("dawn").get(""), elements.getFirst().origin().orElseThrow());
    assertEquals(index.origins("dawn").get("beats[0].pitch"), dawn.origins().get("[0].pitch"));
    assertEquals(index.origins("dusk").get("beats[0].pitch"), dusk.origins().get("[0].pitch"));
    assertEquals(dawn.origins().get("[0].pitch").token(), dusk.origins().get("[0].pitch").token());
    assertFalse(dawn.origins().get("[0].pitch").equals(dusk.origins().get("[0].pitch")));
    assertEquals(index.origins("dawn").get("beats[1].parent"), dawn.origins().get("[1].parent"));
    assertEquals(index.origins("dawn").get("beats[1]"), dawn.origins().get("[1]"));
  }

  @Test
  void solverSubjectsUseTheSupplyingFileForEachRowAndField() {
    String calls = "chime dawn = band(n = 4)";
    String definitions =
        "template chime band(n) { beats = [{ key = high count = $n pitch = 0.5 }] }";
    var inspection = fixtures.inspect(calls, definitions, "");
    var beats = inspection.elements().orElseThrow().getFirst().members().get("beats");
    var context =
        new FindingContext(
            FindingContext.sources(
                Map.of(
                    "main/design.ae", calls.getBytes(java.nio.charset.StandardCharsets.UTF_8),
                    "main/wash.ae",
                        definitions.getBytes(java.nio.charset.StandardCharsets.UTF_8))));
    var count = new EditorQuery.ValuePlace(beats, OptionalInt.of(0), Optional.of("count"));
    var pitch = new EditorQuery.ValuePlace(beats, OptionalInt.of(0), Optional.of("pitch"));
    int start = calls.indexOf("4");
    assertEquals(
        new EditorQuery.Range("main/design.ae", start, start + 1),
        context.value(count).orElseThrow());
    start = definitions.indexOf("0.5");
    assertEquals(
        new EditorQuery.Range("main/wash.ae", start, start + 3),
        context.value(pitch).orElseThrow());
  }

  @Test
  void eachCopyPreservesItsOwnSources() throws IOException {
    var site = bound(fixtures.bind(read("nested/written")));
    var dawn = site.expansion().origins("dawn");
    var dusk = site.expansion().origins("dusk");
    assertEquals(range(17, 23, 24), dawn.get("beats[1].count").token());
    assertEquals(range(20, 23, 24), dusk.get("beats[1].count").token());
    assertEquals(range(7, 33, 36), dawn.get("beats[1].pitch").token());
    assertEquals(range(1, 28, 31), dawn.get("beats[0].pitch").token());
    assertEquals(dawn.get("beats[0].pitch").token(), dusk.get("beats[0].pitch").token());
    assertFalse(dawn.containsKey("beats[0].parent"));
    assertEquals(range(7, 3, 8), dawn.get("beats[1].parent").token());
    assertEquals("Row", dawn.get("beats[1].pitch").origins().getFirst().label());
    assertEquals(
        List.of("dawn_high_echo", "dusk_high_echo"),
        site.expansion().names(dawn.get("beats[1]").token()));
    assertTrue(
        dawn.get("beats[1].count").origins().stream()
            .map(origin -> origin.range().start().line())
            .toList()
            .containsAll(List.of(17, 10, 6, 1, 7)));
  }

  @Test
  void forwardingKeepsTheValueAndTheCallsAcrossFiles() throws IOException {
    var site =
        bound(
            fixtures.bind(read("files/written"), read("files/definitions"), read("files/library")));
    var pale = site.expansion().origins("pale").get("each");
    assertEquals(range(1, 26, 27), pale.token());
    assertEquals(
        List.of("main/design.ae", "main/wash.ae", ".ae/libraries/" + "a".repeat(64) + "/design.ae"),
        pale.origins().stream().map(mark -> mark.range().start().path()).distinct().toList());
    assertEquals(
        ".ae/libraries/" + "a".repeat(64) + "/design.ae",
        site.expansion().origins("dark").get("each").token().start().path());
  }

  @Test
  void libraryLiteralsAndDefaultsCannotCaptureCallerNames() throws IOException {
    String library = read("scope/library");
    String design = read("scope/written");
    for (String changed :
        List.of(
            library
                .replace("(target)", "")
                .replace("$target", "blue")
                .replace("(name)", "")
                .replace("(target = $name)", ""),
            library.replace("(target)", "(target = blue)"))) {
      String calls = changed.contains("$target") ? design : design.replace("(name = blue)", "");
      var findings = refused(fixtures.bind(calls, "", changed));
      assertEquals(1, findings.size(), findings.toString());
      assertTrue(
          ((Place.Position) findings.getFirst().place()).path().startsWith(".ae/libraries/"));
    }
  }

  @Test
  void diagnosticRangesMatchEveryToken() throws IOException {
    for (String name : List.of("fault", "cycle", "forwarded")) {
      check(read(name + "/written"), read(name + "/findings").lines().toList());
    }
    var lines = read("diagnostics/written").lines().toList();
    var findings = read("diagnostics/findings").lines().toList();
    for (int i = 0; i < lines.size(); i++) {
      String line = String.valueOf(i + 1);
      check(
          "\n".repeat(i) + lines.get(i),
          findings.stream()
              .filter(finding -> finding.split(" \\| ", 3)[1].startsWith(line + " "))
              .toList());
    }
    var rows = read("named/errors/written").lines().toList();
    var expected = read("named/errors/findings").lines().toList();
    assertEquals(rows.size(), expected.size());
    for (int i = 0; i < rows.size(); i++) {
      check("\n".repeat(i) + rows.get(i), List.of(expected.get(i)));
    }
    // Until the repeatable declaration exists, tap has a unique path like any other nested word.
    var unique = bound(fixtures.bind(read("named/repeatable/written")));
    assertTrue(unique.expansion().generated().containsKey("dawn_rim_west"));
  }

  @Test
  void namedRowsProduceTheWrittenOutElementsAndNestedPaths() throws IOException {
    for (String name : List.of("named/elements", "named/nested", "named-rows")) {
      var written = bound(fixtures.bind(read(name + "/written")));
      var ordinary = bound(fixtures.bind(read(name + "/ordinary")));
      assertEquals(inputs(ordinary), inputs(written), name);
    }
    var elements = bound(fixtures.bind(read("named/elements/written")));
    var file = elements.files().get(2).parsed();
    var block = file.blocks().getLast();
    var index = elements.expansion();
    assertEquals(
        List.of("tint_west", "tint_east", "tint_north"),
        index.names(TemplateSources.block(file.source(), block)));
    assertTrue(index.origins("tint").isEmpty());
    assertEquals(
        List.of("tint_west", "tint_east", "tint_north"),
        index.names(index.origins("tint_west").get("").origins().get(1).range()));
    assertEquals(range(4, 8, 12), index.origins("tint_west").get("").origins().getFirst().range());
    assertEquals(range(5, 8, 12), index.origins("tint_east").get("").origins().getFirst().range());
  }

  @Test
  void aQualifiedBlockNameIndexesEveryRowAndItsLiteralChildren() {
    String written =
        """
        template chime band {}
        chime main.dawn = band {
          pulse high { count = 1 }
          each west { pulse low { count = 2 } }
          each east {}
        }
        """;
    var index = bound(fixtures.bind(written)).expansion();
    assertEquals(List.of("dawn_west", "dawn_east"), index.names(range(2, 7, 16)));
    assertEquals(List.of("dawn_west_high", "dawn_east_high"), index.names(range(3, 9, 13)));
    assertEquals(List.of("dawn_west_low"), index.names(range(4, 21, 24)));
    for (String name : List.of("dawn_west_high", "dawn_west_low", "dawn_east_high")) {
      var child = index.generated().get(name);
      assertEquals(
          List.of("Row", "Row", "Instance", "Definition", "Call"),
          child.origins().stream().map(origin -> origin.label()).toList());
      assertEquals(range(1, 16, 20), child.origins().get(3).range());
    }
  }

  @Test
  void aMissingNestedFieldPointsToTheIncompleteRow() {
    check(
        """
        template pulse note {}
        chime dawn { pulse high = note { each west {} each east { count = 1 } } }
        """,
        List.of("AE2003 missing | 2 west"));
    check(
        """
        template pulse note {}
        template chime band { pulse high = note { each west {} each east { count = 1 } } }
        """,
        List.of("AE2003 missing | 2 west"));
  }

  @Test
  void reversingTheRowsReversesTheElementsWithoutChangingTheirValues() throws IOException {
    var first = bound(fixtures.bind(read("named-rows/written")));
    var second = bound(fixtures.bind(read("named-rows/reversed")));
    assertEquals(inputs(first), inputs(second));
    assertEquals(List.of("band_west", "band_east"), bindingOrder(first));
    assertEquals(bindingOrder(first).reversed(), bindingOrder(second));
    assertEquals(
        inputs(bound(fixtures.bind(read("named-rows/reversed-ordinary")))), inputs(second));
    var west = first.expansion().origins("band_west");
    var east = first.expansion().origins("band_east");
    assertEquals(west.get("weight").token(), east.get("weight").token());
    assertEquals(west.get("tone").token(), east.get("tone").token());
    assertEquals(9, west.get("box").token().start().line());
    assertEquals(12, east.get("box").token().start().line());
    assertEquals(8, west.get("weight").origins().getFirst().range().start().line());
    assertEquals(11, east.get("weight").origins().getFirst().range().start().line());
  }

  /// Site extensions are sorted by name. Binding order belongs to the classified file.
  private static List<String> bindingOrder(BoundSite site) {
    return site.files().stream()
        .flatMap(file -> file.blocks().stream())
        .filter(BoundFile.Classified.Extension.class::isInstance)
        .map(block -> block.block().name().text())
        .toList();
  }

  @Test
  void aSharedArgumentKeepsItsTokenAndEachNestedRowKeepsItsOwnOrigin() throws IOException {
    var expanded = bound(fixtures.bind(read("named/nested/written"))).expansion();
    var paths = expanded.origins("dawn");
    var west = paths.get("beats[0].count");
    var east = paths.get("beats[2].count");
    assertEquals(west.token(), east.token());
    assertEquals(6, west.token().start().line());
    assertEquals(7, west.origins().getFirst().range().start().line());
    assertEquals(10, east.origins().getFirst().range().start().line());
    var pitch = paths.get("beats[2].pitch");
    assertEquals(10, pitch.token().start().line());
    assertEquals(
        List.of(10, 6, 1),
        pitch.origins().stream().map(origin -> origin.range().start().line()).limit(3).toList());
  }

  private void check(String source, List<String> expected) {
    var result = fixtures.bind(source);
    if (expected.isEmpty()) {
      bound(result);
      return;
    }
    checkFindings(source, result, expected);
  }

  static void checkFindings(String source, Outcome<?> result, List<String> expected) {
    checkFindings("main/design.ae", source, result, expected);
  }

  private static void checkFindings(
      String path, String source, Outcome<?> result, List<String> expected) {
    var actual =
        refused(result).stream()
            .sorted(Comparator.comparingInt(finding -> ((Place.Position) finding.place()).line()))
            .toList();
    assertEquals(expected.size(), actual.size(), source + actual);
    for (int i = 0; i < expected.size(); i++) {
      String[] sites = expected.get(i).split(" \\| ", -1);
      var finding = actual.get(i);
      assertEquals(sites[0], finding.code().text() + " " + finding.cause().text(), source);
      var ranges = new ArrayList<SourceRange>();
      for (int j = 1; j < sites.length; j++) ranges.add(site(path, source, sites[j]));
      assertEquals(ranges.getFirst().start(), finding.place(), source);
      assertEquals(ranges, finding.marks().stream().map(mark -> mark.range()).toList(), source);
    }
  }

  private static SourceRange site(String path, String source, String spec) {
    var words = spec.split(" ", 3);
    int line = Integer.parseInt(words[0]);
    boolean numbered = words.length == 3 && words[1].matches("[0-9]+");
    String token = numbered ? words[2] : spec.substring(words[0].length() + 1);
    String text = source.lines().toList().get(line - 1);
    int occurrence = numbered ? Integer.parseInt(words[1]) : 1;
    int at = -1;
    if (token.equals("{")) {
      int start = text.indexOf('{', text.indexOf('{') + 1) + 1;
      return range(path, line, start, start + 1);
    }
    var match =
        Pattern.compile("(?<![a-z_0-9$])" + Pattern.quote(token) + "(?![a-z_0-9])").matcher(text);
    for (int i = 0; i < occurrence; i++) {
      assertTrue(match.find(), spec);
      at = match.start();
    }
    return range(path, line, at + 1, at + 1 + token.length());
  }

  static SourceRange range(int line, int start, int end) {
    return range("main/design.ae", line, start, end);
  }

  private static SourceRange range(String path, int line, int start, int end) {
    return new SourceRange(
        new Place.Position(path, line, start), new Place.Position(path, line, end));
  }
}
