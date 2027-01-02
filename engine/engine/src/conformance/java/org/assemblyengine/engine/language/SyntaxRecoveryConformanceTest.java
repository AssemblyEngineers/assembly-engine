package org.assemblyengine.engine.language;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.assemblyengine.engine.FindingContext;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.editor.EditorQuery.Range;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.editor.EditorResult.NameRule;
import org.assemblyengine.engine.editor.Explanation;
import org.assemblyengine.engine.layout.WorldFormat;
import org.assemblyengine.engine.layout.WorldView;
import org.assemblyengine.extension.api.Member.LocalNames;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.NestedBlock;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.Test;

/// Check recovery against strict reads of the same bytes at the world inspection boundary.
class SyntaxRecoveryConformanceTest {
  private static final Path ROOT =
      Path.of(System.getProperty("assembly.fixtureRoot"), "syntax-recovery");
  private static final String COMPONENT = "fixture.glint";
  private static final String A = "main/a.ae";
  private static final String B = "main/b.ae";
  private static final WorldView WORLD =
      new WorldView(
          Path.of("."),
          "hall",
          List.of(COMPONENT),
          "main",
          "minecraft:overworld",
          new Box(new Position(-16, -16, -16), new Position(16, 16, 16)),
          new WorldFormat(Optional.empty(), Map.of())) {};

  /// A required reference and one legal child distinguish missing names from unread declarations.
  private static Kinds kinds() {
    var pitch = new Kinds.Declared(Kinds.Type.NUMBER, true, List.of(), List.of(), false);
    var shade = new Kinds.Declared(Kinds.Type.RESOURCE_ID, true, List.of(), List.of(), false);
    var source =
        new Kinds.Declared(
            Kinds.Type.ELEMENT,
            false,
            List.of(),
            List.of(),
            false,
            Optional.empty(),
            false,
            Optional.empty(),
            new NameRule(Optional.of(List.of("bell")), false));
    var key =
        new Kinds.Field(
            "key",
            Kinds.Type.NAME,
            false,
            List.of(),
            Optional.of(new LocalNames(new Name("beat"), LocalNames.Use.DEFINES)));
    var count = new Kinds.Field("count", Kinds.Type.INTEGER, false, List.of());
    var beats = new Kinds.Declared(Kinds.Type.RECORDS, true, List.of(), List.of(key, count), false);
    var pulse =
        new NestedBlock(
            new Name("chime"),
            new Name("beats"),
            new Name("pulse"),
            new Name("key"),
            true,
            Map.of());
    return new Kinds(
        Map.of(
            COMPONENT,
            Map.of(
                "bell", Map.of("pitch", pitch, "shade", shade),
                "song", Map.of("source", source),
                "chime", Map.of("beats", beats),
                "pulse", Map.of("count", pitch),
                "template", Map.of("pitch", pitch))),
        Map.of(),
        Map.of(TemplateFixtures.LIBRARY, List.of(COMPONENT)),
        Map.of(),
        Map.of(),
        Map.of(COMPONENT, List.of(pulse)));
  }

  /// Include the assembly headers but pass the original design bytes through unchanged.
  private static List<Finding> refused(Map<String, byte[]> designs) throws IOException {
    var files = new LinkedHashMap<>(designs);
    files.put("world.ae", TemplateFixtures.read("world").getBytes(UTF_8));
    files.put("main/assembly.ae", TemplateFixtures.read("assembly").getBytes(UTF_8));
    var inspection = SiteCheck.inspect(WORLD, files, kinds(), path -> false, List.of());
    assertInstanceOf(Outcome.Refused.class, inspection.outcome());
    assertTrue(inspection.boundSite().isEmpty());
    assertTrue(inspection.elements().isEmpty());
    assertTrue(inspection.settings().isEmpty());
    assertTrue(inspection.uses().isEmpty());
    assertTrue(inspection.open().isEmpty());
    return inspection.findings();
  }

  /// Compare the public finding identity and its one-based point in report order.
  private static List<String> points(List<Finding> findings) {
    return findings.stream()
        .map(finding -> {
          var at = assertInstanceOf(Place.Position.class, finding.place());
          return finding.code().text()
              + " "
              + finding.cause().text()
              + " "
              + at.path()
              + " "
              + at.line()
              + ":"
              + at.column();
        })
        .toList();
  }

  /// Locate a unique spelling in the original source, counting code points through CRLF.
  private static Range range(String source, String spelling) {
    int start = source.indexOf(spelling);
    assertTrue(start >= 0);
    assertEquals(start, source.lastIndexOf(spelling));
    return new Range(
        A, source.codePointCount(0, start), source.codePointCount(0, start + spelling.length()));
  }

  @Test
  void forwardReferencesToUnreadBodiesAndIndirectCallersDoNotHideIndependentErrors()
      throws IOException {
    var files =
        Map.of(
            A,
            Files.readAllBytes(ROOT.resolve("a.ae")),
            B,
            Files.readAllBytes(ROOT.resolve("b.ae")));
    assertEquals(Files.readAllLines(ROOT.resolve("findings.txt"), UTF_8), points(refused(files)));
    var strict = assertInstanceOf(Outcome.Refused.class, SourceReader.readDesign(B, files.get(B)));
    assertEquals(1, strict.findings().size());
    var failure = assertInstanceOf(Finding.class, strict.findings().getFirst());
    assertEquals(new Place.Position(B, 3, 9), failure.place());
  }

  @Test
  void commentsAndEscapedStringsCannotStartBlocksAndOnlyTheFirstSlipInABodyCounts()
      throws IOException {
    var text = Files.readString(ROOT.resolve("boundaries.ae"), UTF_8).replace("\n", "\r\n");
    var files = Map.of(A, text.getBytes(UTF_8));
    var findings = refused(files);
    assertEquals(
        List.of(
            "AE1001 unexpected_character main/a.ae 2:9",
            "AE1001 unexpected_character main/a.ae 7:27",
            "AE1001 unexpected_end main/a.ae 8:12",
            "AE1001 unexpected_end main/a.ae 10:12"),
        points(findings));
    var context = new FindingContext(FindingContext.sources(files));
    var missing = context.explain(findings.get(1));
    assertEquals(
        "The file cannot be read as the .ae language: unexpected_character.",
        findings.get(1).message());
    assertEquals("Expected `}` to close `third`.", findings.get(2).message());
    assertEquals("Expected `}` to close `fifth`.", findings.getLast().message());
    var member = missing.primary().orElseThrow();
    int start = range(text, "pitch = }").start();
    assertEquals(new Range(A, start, start + 5), member.range());
    assertEquals("`pitch` needs a value.", member.message());
    assertEquals(member.message(), missing.summary());
    assertTrue(missing.fixes().isEmpty());
    var before = context.explain(findings.get(2));
    var end = context.explain(findings.getLast());
    assertEquals("This block needs a closing brace.", before.summary());
    assertEquals(before.summary(), end.summary());
    int brace = range(text, "{ pitch = 4").start();
    assertEquals(new Range(A, brace, brace + 1), before.primary().orElseThrow().range());
    assertEquals(range(text, "bell fourth").start(), before.related().getFirst().range().start());
    int lastBrace = range(text, "{ pitch = 6").start();
    assertEquals(new Range(A, lastBrace, lastBrace + 1), end.primary().orElseThrow().range());
    int eof = text.codePointCount(0, text.length());
    assertEquals(new Range(A, eof, eof), end.related().getFirst().range());
  }

  @Test
  void anUnreadCallWithinARowLeavesTheJoinedNameUnavailable() throws IOException {
    var text =
        """
        template chime band {}
        template pulse note { count : 1 }
        chime dawn = band { each west { pulse high = note } }
        owns dawn_west { roles = ["core:base"] }
        owns dawn { roles = ["core:base"] }
        """;
    var findings = refused(Map.of(A, text.getBytes(UTF_8)));
    assertEquals(
        List.of("AE1001", "AE2320"),
        findings.stream().map(finding -> finding.code().text()).toList());
    assertEquals(new Place.Position(A, 5, 6), findings.getLast().place());
  }

  @Test
  void unreadDeclarationsAndTheirCallersAreNotRenameSuggestions() throws IOException {
    for (String source :
        List.of(
            "cells wall { block : \"minecraft:stone\" }\nowns wal { roles = [\"shapes:body\"] }",
            "cells wall { block = 1/0 }\nowns wal { roles = [\"shapes:body\"] }",
            "template cells stone { block : \"minecraft:stone\" }\ncells wall = stone {}\n"
                + "owns wal { roles = [\"shapes:body\"] }")) {
      var files = Map.of(A, source.getBytes(UTF_8));
      var missing =
          refused(files).stream()
              .filter(finding -> finding.code().text().equals("AE2320"))
              .findFirst()
              .orElseThrow();
      var explanation = new FindingContext(FindingContext.sources(files)).explain(missing);
      assertTrue(explanation.fixes().isEmpty(), explanation::toString);
      assertTrue(!explanation.summary().contains("Did you mean"), explanation::summary);
    }
  }

  @Test
  void theNextAssignmentIsEvidenceForAnEmptyValueRatherThanTheErrorItself() throws IOException {
    var text = "bell one {\n  pitch =\n  shade = \"sample:clear\"\n}";
    var files = Map.of(A, text.getBytes(UTF_8));
    var findings = refused(files);
    assertEquals(List.of("AE1001 unexpected_character main/a.ae 2:3"), points(findings));
    var explanation =
        new FindingContext(FindingContext.sources(files)).explain(findings.getFirst());
    assertEquals(range(text, "pitch"), explanation.primary().orElseThrow().range());
    assertEquals("`pitch` needs a value.", explanation.primary().orElseThrow().message());
    assertTrue(explanation.fixes().isEmpty());
  }

  @Test
  void rowsAndChildrenBelongToTheirEnclosingBlockEvenWhenTheyStartALine() throws IOException {
    assertEquals(
        List.of(
            "AE1001 unexpected_character main/a.ae 3:21",
            "AE1001 unexpected_character main/a.ae 7:22",
            "AE1001 unexpected_character main/a.ae 10:27",
            "AE1001 unexpected_character main/a.ae 11:18"),
        points(refused(Map.of(A, Files.readAllBytes(ROOT.resolve("nested.ae"))))));
  }

  @Test
  void aLegalChildAtAnAmbiguousBoundaryDoesNotInviteAClosingBraceBeforeIt() throws IOException {
    var files = Map.of(A, "chime dawn {\npulse west { count = 2 }\n".getBytes(UTF_8));
    var findings = refused(files);
    assertEquals(1, findings.size());
    var explanation =
        new FindingContext(FindingContext.sources(files)).explain(findings.getFirst());
    assertTrue(
        explanation.related().stream()
            .map(Explanation.Related::range)
            .noneMatch(r -> r.start() == "chime dawn {\n".length()));
    assertTrue(
        explanation.fixes().stream()
            .flatMap(fix -> fix.edits().stream())
            .noneMatch(edit -> edit.range().start() < files.get(A).length));
  }

  @Test
  void onlyOneMemberCheckedReadingCanNameTheMissingBrace() throws IOException {
    var inner = brace("inner");
    assertEquals("Add a closing `}` at the end of line 2.", inner.steps().getFirst().text());
    int end = range(braceSource("inner"), "11]").end();
    assertEquals(new Range(A, end, end), inner.related().getFirst().range());
    assertEquals("Closing brace goes here.", inner.related().getFirst().message());

    var outer = brace("outer");
    assertEquals("Add a closing `}` at the end of line 3.", outer.steps().getFirst().text());
    int last = range(braceSource("outer"), "\"minecraft:oak_planks\"").end();
    assertEquals(new Range(A, last, last), outer.related().getFirst().range());
  }

  @Test
  void twoGapsOrNoValidReadingLeaveThePositionOpen() throws IOException {
    for (String name : List.of("ambiguous", "invalid")) {
      var explanation = brace(name);
      assertEquals(
          "`cells floor` is still open. Check its closing brace and those of its nested records.",
          explanation.steps().getFirst().text());
      assertEquals(
          List.of("End of file"),
          explanation.related().stream().map(mark -> mark.message()).toList());
    }
  }

  @Test
  void aPossibleExternalReferencePreventsChoosingTheOtherReading() throws IOException {
    var source = braceSource("unverified");
    var ambiguous = frameAdvice(source);
    assertTrue(ambiguous.steps().getFirst().text().contains("`frame f` is still open"));
    assertEquals(
        List.of("End of file"), ambiguous.related().stream().map(mark -> mark.message()).toList());

    // With no reference, only the closing brace before count can supply the required integer.
    var unique = frameAdvice(source.replace("target = bob ", ""));
    int offset = range(source, "r {").end();
    assertEquals(new Range(A, offset, offset), unique.related().getFirst().range());
    assertTrue(unique.fixes().isEmpty());
  }

  /// The same word can be an optional element reference or a choice in a declared child.
  private static Explanation frameAdvice(String source) throws IOException {
    var row =
        new NestedBlock(
            new Name("frame"), new Name("rows"), new Name("row"), new Name("key"), true, Map.of());
    var fields =
        List.of(
            new EditorResult.Field("key", "NAME", List.of()),
            new EditorResult.Field("target", "CHOICE", true, List.of("bob")));
    var kind =
        new EditorResult.Kind(
            COMPONENT,
            "frame",
            Map.of("rows", "RECORDS", "count", "INTEGER", "target", "ELEMENT"),
            List.of(),
            List.of(),
            Optional.empty(),
            Set.of("target"),
            Map.of(),
            Map.of("rows", fields),
            Optional.of(Set.of()),
            Map.of(),
            EditorResult.Presentation.EMPTY,
            Map.of(),
            Set.of(),
            Optional.empty(),
            Optional.empty(),
            List.of(row));
    var files = Map.of(A, source.getBytes(UTF_8));
    var captured =
        FindingContext.sources(
            Map.of(
                A,
                files.get(A),
                "world.ae",
                TemplateFixtures.read("world").getBytes(UTF_8),
                "main/assembly.ae",
                TemplateFixtures.read("assembly").getBytes(UTF_8)));
    var result =
        new EditorResult(
            List.of(),
            captured.sources(),
            List.of(),
            Optional.empty(),
            Optional.of(new EditorResult.Metadata(List.of(kind), Map.of(), List.of())),
            Optional.empty(),
            captured.status());
    var findings = refused(files);
    assertEquals(List.of("AE1001 unexpected_end main/a.ae 1:9"), points(findings));
    return new FindingContext(result).explain(findings.getFirst());
  }

  @Test
  void scopedPropertiesAndDowngradeReasonsRequireMoreThanMemberTypes() throws IOException {
    var property =
        braceSource("outer").replace("  block", "  properties = { mode = bay.part }\n  block");
    var downgrade = "downgrade lost { code = \"AE5009\" reason = \"\"";
    for (String source : List.of(property, downgrade)) {
      var files = Map.of(A, source.getBytes(UTF_8));
      var findings = refused(files);
      assertEquals(1, findings.size());
      var explanation =
          new FindingContext(FindingContext.sources(files)).explain(findings.getFirst());
      assertTrue(explanation.steps().getFirst().text().contains("is still open"), source);
      assertEquals("End of file", explanation.related().getFirst().message());
      assertTrue(explanation.fixes().isEmpty());
    }
  }

  @Test
  void commentsAndTrialLimitsCannotGiveTheWrongPlace() throws IOException {
    var text = braceSource("inner").replace("11]", "11] # } 🔔").replace("\n", "\r\n");
    var explanation = braceAdvice(text);
    int end = range(text, "11]").end();
    assertEquals(new Range(A, end, end), explanation.related().getFirst().range());
    assertEquals(
        "Add a closing `}` after column 47 on line 2.", explanation.steps().getFirst().text());
    var large = braceSource("inner").replace("11]", "11] #" + "x".repeat(65536));
    assertTrue(braceAdvice(large).steps().getFirst().text().contains("is still open"));
    var many =
        braceSource("inner")
            .replace(
                "\n}",
                """

                  properties = { a = 1 b = 2 c = 3 d = 4 e = 5 f = 6 g = 7 h = 8
                                 i = 9 j = 10 k = 11 l = 12 m = 13 n = 14 o = 15 p = 16 }
                }\
                """);
    assertTrue(braceAdvice(many).steps().getFirst().text().contains("is still open"));
  }

  private static String braceSource(String name) throws IOException {
    return Files.readString(ROOT.resolve(name + "-brace.ae"), UTF_8);
  }

  private static Explanation brace(String name) throws IOException {
    return braceAdvice(braceSource(name));
  }

  private static Explanation braceAdvice(String text) throws IOException {
    var files = Map.of(A, text.getBytes(UTF_8));
    var findings = refused(files);
    assertEquals(List.of("AE1001 unexpected_end main/a.ae 1:13"), points(findings));
    var explanation =
        new FindingContext(FindingContext.sources(files)).explain(findings.getFirst());
    assertEquals(new Range(A, 12, 13), explanation.primary().orElseThrow().range());
    assertTrue(explanation.fixes().isEmpty());
    return explanation;
  }

  @Test
  void anUnclosedBlockCannotConsumeACompleteSibling() throws IOException {
    var text = "bell one { pitch = 1\nbell two { pitch = 2 }";
    var files = Map.of(A, text.getBytes(UTF_8));
    var findings = refused(files);
    assertEquals(List.of("AE1001 unexpected_end main/a.ae 1:10"), points(findings));
    var explanation =
        new FindingContext(FindingContext.sources(files)).explain(findings.getFirst());
    assertEquals(new Range(A, 9, 10), explanation.primary().orElseThrow().range());
    assertEquals(range(text, "bell two").start(), explanation.related().getFirst().range().start());
    assertTrue(explanation.steps().getFirst().text().contains("`bell one` is still open"));
    assertTrue(explanation.fixes().isEmpty());
  }

  @Test
  void anUnfinishedStringListOrInnerRecordKeepsItsOwnFirstFailure() throws IOException {
    for (String first :
        List.of(
            "bell a { shade = \"unfinished",
            "bell a { pitch = [1, 2",
            "bell a { pitch = { value = 2")) {
      var text = (first + "\nbell b { pitch = 4 }").getBytes(UTF_8);
      var strict = assertInstanceOf(Outcome.Refused.class, SourceReader.readDesign(A, text));
      var findings = refused(Map.of(A, text));
      assertEquals(strict.findings().getFirst(), findings.getFirst());
    }
  }

  @Test
  void aValueOnTheNextLineIsValidAndASeparateFileStillGetsChecked() throws IOException {
    var files =
        Map.of(
            A, "bell dawn { pitch =\n  3 }".getBytes(UTF_8),
            B, "song dusk { source =\n  dawn }\nbell fault { pitch : 2 }".getBytes(UTF_8));
    assertEquals(List.of("AE1001 unexpected_character main/b.ae 3:20"), points(refused(files)));
  }

  @Test
  void invalidEncodingAndExcessiveDepthStopOnlyTheirOwnFiles() throws IOException {
    var tooDeep = "bell deep { pitch = " + "{ x = ".repeat(65) + "1" + " }".repeat(66);
    var later = "\nbell later { pitch : 3 }";
    var files =
        Map.of(
            A,
            new byte[] {(byte) 0xff, '\n', 'x'},
            B,
            (tooDeep + later).getBytes(UTF_8),
            "main/c.ae",
            later.getBytes(UTF_8));
    assertEquals(
        List.of(
            "AE1001 invalid_encoding main/a.ae 1:1",
            "AE1001 nested_too_deep main/b.ae 1:405",
            "AE1001 unexpected_character main/c.ae 2:20"),
        points(refused(files)));
  }

  @Test
  void libraryDesignsKeepTheirPathsAndUnselectedAssembliesStayOutsideTheCheck() throws IOException {
    var library = TemplateFixtures.LIBRARY + "/design.ae";
    var broken = "bell one { pitch : 1 }\nbell two { pitch : 2 }".getBytes(UTF_8);
    assertEquals(
        List.of(
            "AE1001 unexpected_character " + library + " 1:18",
            "AE1001 unexpected_character " + library + " 2:18"),
        points(refused(Map.of(library, broken, "other/design.ae", broken))));
  }

  @Test
  void legacyFilesAndDirectReadsStillStopAtTheFirstGrammarFailure() {
    var bytes = "bell one { pitch : 1 }\nbell two { pitch : 2 }".getBytes(UTF_8);
    var first = List.of("AE1001 unexpected_character design.ae 1:18");
    assertEquals(
        first,
        points(
            SiteCheck.inspect(Map.of("design.ae", bytes), Kinds.NONE, path -> false).findings()));
    assertEquals(
        SourceReader.read("design.ae", bytes), SourceReader.readDesign("design.ae", bytes));
  }
}
