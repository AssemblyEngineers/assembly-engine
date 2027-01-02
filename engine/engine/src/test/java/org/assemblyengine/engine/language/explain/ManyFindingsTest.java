package org.assemblyengine.engine.language.explain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.editor.Explanation;
import org.assemblyengine.engine.language.explain.EditorSyntax.Block;
import org.assemblyengine.engine.language.explain.EditorSyntax.Document;
import org.assemblyengine.engine.language.explain.EditorSyntax.Member;
import org.assemblyengine.engine.language.syntax.SourceText;
import org.assemblyengine.engine.language.syntax.Tokens.Token;
import org.junit.jupiter.api.Test;

/// A design can have as many findings as it has lines, and each is looked up in its file.
class ManyFindingsTest {
  private static final String SITE = "site test { uses = [\"example.seams\"] }";
  private static final int MANY = 200_000;
  private static final EditorResult.Status NOTHING_RAN =
      new EditorResult.Status(
          new EditorResult.Stored.Unselected(), new EditorResult.Stored.Unselected(), List.of());

  /// Every offset of this text is checked: tokens that touch, gaps, comments, a block that ends
  /// where the next starts, members that touch, a member without a value, an unfinished string and
  /// a last block that is still open.
  private static final String RAGGED =
      """
      cells a{box=[1,2]b=3}# a { b\r
      road r { x =\s
      road s { y = [1]z = }

        stray = ] "😀" cells t { w = "open
      u = 1 # end\
      """;

  @Test
  void theTokenAtAnOffsetIsTheOneThatHoldsIt() {
    Document document = EditorSyntax.read("a.ae", RAGGED.getBytes(StandardCharsets.UTF_8));
    for (int offset = -1; offset <= document.source().length() + 1; offset++) {
      int at = offset;
      Optional<Token> holding =
          document.tokens().stream()
              .filter(token -> token.start() <= at && at < token.end())
              .findFirst();
      assertEquals(holding, EditorQueries.tokenAt(document, offset), "offset " + offset);
    }
  }

  @Test
  void theBlockAndMemberOfAFindingAreTheFirstThatReachItsPlace() {
    var explainer = new Explainer(result(RAGGED, List.of()));
    Document document = explainer.queries().documents().get("a.ae");
    for (int offset = 0; offset <= document.source().length(); offset++) {
      int at = offset;
      Optional<Block> block =
          document.blocks().stream()
              .filter(b -> b.kind().start() <= at && at <= b.end())
              .findFirst();
      Optional<Member> member =
          block.flatMap(b ->
              b.members().stream()
                  .filter(m -> m.name().start() <= at && at <= Explainer.memberEnd(m))
                  .findFirst());
      SourceText.LineColumn place = document.source().lineColumn(offset);

      Explainer.Located located =
          explainer.locate(
              finding(Code.BLOCK_TYPE, Cause.NOT_ACCEPTED, place.line(), place.column()));

      assertEquals(block, located.block(), "offset " + offset);
      assertEquals(member, located.member(), "offset " + offset);
    }
  }

  /// The findings are at the end of a long file, so a walk from the start for the token or the
  /// block of each takes minutes.
  @Test
  void findingsLateAmongManyBlocksAreExplainedWithoutAWalk() {
    Finding late = finding(Code.BLOCK_TYPE, Cause.NOT_ACCEPTED, MANY, 1);

    explainsInTime(result("a b { }\n".repeat(MANY), Collections.nCopies(MANY, late)));
  }

  /// The findings are at the last member of one long block.
  @Test
  void findingsLateAmongManyMembersAreExplainedWithoutAWalk() {
    Finding late = finding(Code.MEMBER, Cause.UNKNOWN, MANY + 1, 1);

    explainsInTime(
        result("cells c {\n" + "m = 1\n".repeat(MANY) + "}\n", Collections.nCopies(MANY, late)));
  }

  /// A warning needs only its own block. Every typo uses the same two candidate indexes.
  @Test
  void repeatedOpenAndTargetTyposReuseTheSpellingIndexes() {
    var board =
        new EditorResult.Kind(
            "example.seams",
            "board",
            Map.of("from", "NAME", "source", "ELEMENT"),
            List.of(),
            List.of(),
            Optional.empty(),
            Set.of(),
            Map.of(),
            Map.of(),
            Optional.empty(),
            Map.of(),
            EditorResult.Presentation.EMPTY,
            Map.of("from", new EditorResult.LocalNames("role", EditorResult.NameUse.OPEN)),
            Set.of(),
            Optional.empty(),
            Optional.empty(),
            List.of(),
            Map.of(
                "from",
                new EditorResult.NameRule(Optional.empty(), true),
                "source",
                new EditorResult.NameRule(Optional.of(List.of("bell")), false)));
    var metadata =
        new EditorResult.Metadata(
                List.of(board, kind("bell", Map.of(), List.of())), Map.of(), List.of())
            .withKitNames(Map.of("role", List.of("amber")));
    var design = new StringBuilder();
    var findings = new ArrayList<Finding>();
    for (int i = 0; i < MANY / 20; i++) {
      String line = "board b" + i + " { from = ambr source = pealx }\n";
      design.append(line);
      findings.add(
          new Finding.Named(
              Code.OPEN_NAME,
              Cause.UNDEFINED_NAME,
              new Place.Position("a.ae", i + 1, line.indexOf("ambr") + 1),
              "ambr"));
      findings.add(
          new Finding.Named(
              Code.ELEMENT_REFERENCE,
              Cause.UNKNOWN_ELEMENT,
              new Place.Position("a.ae", i + 1, line.indexOf("pealx") + 1),
              "pealx"));
    }
    design.append("bell peal {}\n");
    for (int i = 0; i < MANY / 20; i++) design.append("bell c").append(i).append(" {}\n");
    var explained = explainsInTime(result(design.toString(), findings, metadata));
    assertEquals("Write `amber`.", explained.getFirst().steps().getFirst().text());
    assertEquals("Write `peal`.", explained.getLast().steps().getFirst().text());
  }

  /// Every pair of blocks here shares a name, and each block has a finding that says where the
  /// other one is. Reading every declaration again for each takes minutes.
  @Test
  void manyRepeatedNamesAreExplainedWithoutReadingTheDeclarationsForEach() {
    var design = new StringBuilder();
    var findings = new ArrayList<Finding>();
    for (int i = 0; i < MANY / 8; i++) {
      for (int copy = 0; copy < 2; copy++) {
        design.append("cells e").append(i).append(" { }\n");
        findings.add(
            new Finding.Named(
                Code.DUPLICATE_ELEMENT,
                Cause.DUPLICATE_NAME,
                new Place.Position("a.ae", 2 * i + copy + 1, 7),
                "e" + i));
      }
    }

    explainsInTime(result(design.toString(), findings));
  }

  /// A file has a finding for each of its integers out of range, so reading the tokens before each
  /// takes minutes.
  @Test
  void manyIntegersOutOfRangeAreExplainedWithoutReadingWhatIsBeforeEach() {
    Finding late =
        new Finding.Plain(
            Code.SYNTAX, Cause.INTEGER_OUT_OF_RANGE, new Place.Position("a.ae", MANY, 1));

    explainsInTime(result("a b { }\n".repeat(MANY), Collections.nCopies(MANY, late)));
  }

  /// The example for a missing member quotes its block. One character outside Latin-1 anywhere in
  /// the file makes counting to the block read the whole file, once for each block.
  @Test
  void manyBlocksAreQuotedWithoutReadingTheFileForEach() {
    var findings = new ArrayList<Finding>();
    for (int line = 0; line < MANY; line++) {
      findings.add(
          new Finding.Named(
              Code.MEMBER, Cause.MISSING, new Place.Position("a.ae", line + 2, 9), "block"));
    }

    List<Explanation> explained =
        explainsInTime(result("# \uD83D\uDE00\n" + "cells a { }\n".repeat(MANY), findings));

    // The quoted block is counted in code points, past a character of two chars.
    assertEquals(
        Optional.of("cells a {\n  block = \"<namespace>:<block>\"\n}"),
        explained.getLast().steps().getFirst().example());
  }

  /// Each name of this list is of no element. Reading the list for each takes minutes, whether to
  /// leave its names out of the candidates or to find the name to remove.
  @Test
  void manyUnknownNamesOfOneListAreExplainedWithoutReadingItForEach() {
    var findings = new ArrayList<Finding>();
    for (int line = 0; line < MANY; line++) {
      findings.add(
          new Finding.Named(
              Code.PROTECTION,
              Cause.UNKNOWN_ELEMENT,
              new Place.Position("a.ae", line + 3, 1),
              "p"));
    }
    String design = "protection p {\nallows = [\n" + "n,\n".repeat(MANY) + "z\n]\n}\n";

    List<Explanation> explained = explainsInTime(result(design, findings));

    assertEquals(1, explained.getLast().fixes().size());
  }

  /// Every element here reads one that was refused. Looking through every finding for the one it
  /// reads takes minutes.
  @Test
  void manyElementsThatReadARefusedOneAreExplainedWithoutReadingEveryFindingForEach() {
    var findings = new ArrayList<Finding>();
    findings.add(
        new Finding.Named(Code.LOWERING, Cause.REFUSED, new Place.Position("a.ae", 1, 1), "r"));
    var design = new StringBuilder("deck r { }\n");
    for (int i = 0; i < MANY / 2; i++) {
      design.append("ramp d").append(i).append(" { on = r }\n");
      findings.add(
          new Finding.Named(
              Code.LOWERING, Cause.DEPENDENCY, new Place.Position("a.ae", i + 2, 1), "d" + i));
    }

    List<Explanation> explained =
        explainsInTime(
            result(
                design.toString(),
                findings,
                new EditorResult.Metadata(
                    List.of(
                        kind("deck", Map.of(), List.of()),
                        kind(
                            "ramp",
                            Map.of("on", "ELEMENT"),
                            List.of(
                                new EditorResult.KindRead(
                                    "on", EditorResult.ReadKind.DIGEST, "digest")))),
                    Map.of(),
                    List.of())));

    assertEquals(Optional.of(findings.getFirst()), explained.getLast().root());
  }

  /// A finding in a locked library's file of a code with no advice about another side. Looking
  /// through every finding for one takes minutes.
  @Test
  void manyFindingsOfALibrarysFileAreExplainedWithoutReadingEveryFindingForEach() {
    String path = ".ae/libraries/locked/a.ae";
    Finding found =
        new Finding.Named(Code.BLOCK_TYPE, Cause.NOT_ACCEPTED, new Place.Position(path, 1, 1), "a");
    var metadata =
        new EditorResult.Metadata(List.of(), Map.of(".ae/libraries/locked", List.of()), List.of());

    explainsInTime(result("a b { }\n", Collections.nCopies(MANY, found), metadata));
  }

  /// Each protection lets the same missing name through. A set of the other declared names kept for
  /// each list would be hundreds of millions of entries, far more than a test is given to hold.
  @Test
  void unknownNamesOfManyListsTakeNoMemoryForEachListAndElement() {
    int each = MANY / 10;
    var design = new StringBuilder();
    for (int i = 0; i < each; i++) design.append("cells e").append(i).append(" { }\n");
    var findings = new ArrayList<Finding>();
    for (int i = 0; i < each; i++) {
      design.append("protection p").append(i).append(" {\nallows = [\ngone, e0\n]\n}\n");
      findings.add(
          new Finding.Named(
              Code.PROTECTION,
              Cause.UNKNOWN_ELEMENT,
              new Place.Position("a.ae", each + 5 * i + 3, 1),
              "p" + i));
    }

    List<Explanation> explained = explainsInTime(result(design.toString(), findings));

    assertEquals("Remove `gone` from `allows`", explained.getLast().fixes().getLast().title());
  }

  /// Every element reads a feature nobody publishes of an element that is not there, and could read
  /// a facet of any other. Walking every element for each, or listing the facet's candidates, which
  /// are not shown, takes minutes.
  @Test
  void manyElementsThatReadAMissingOneAreExplainedWithoutWalkingEveryElementForEach() {
    var design = new StringBuilder();
    var findings = new ArrayList<Finding>();
    for (int i = 0; i < MANY / 2; i++) {
      design.append("ramp d").append(i).append(" { on = r }\n");
      findings.add(
          new Finding.Named(
              Code.LOWERING, Cause.UNKNOWN_READ, new Place.Position("a.ae", i + 1, 1), "d" + i));
    }
    var reads =
        List.of(
            new EditorResult.KindRead("on", EditorResult.ReadKind.FEATURE, "level"),
            new EditorResult.KindRead("on", EditorResult.ReadKind.FACET, "shapes:body"));
    var metadata =
        new EditorResult.Metadata(
            List.of(kind("ramp", Map.of("on", "ELEMENT"), reads)), Map.of(), List.of());

    List<Explanation> explained = explainsInTime(result(design.toString(), findings, metadata));

    assertTrue(
        explained.getLast().steps().getFirst().text().startsWith("No element of the assembly"),
        explained.getLast().steps().getFirst().text());
  }

  /// Each name is another one that no element has. Copying and sorting the declared names, or
  /// taking them apart, for each takes minutes.
  @Test
  void manyUnknownNamesAreComparedWithElementNamesPreparedOnce() {
    int each = MANY / 10;
    String long_ = "e".repeat(64);
    var design = new StringBuilder();
    var findings = new ArrayList<Finding>();
    for (int i = 0; i < each; i++) {
      design.append("cells ").append(long_).append(i).append(" { }\n");
      findings.add(
          new Finding.Named(
              Code.OWNS, Cause.UNKNOWN_ELEMENT, new Place.Position("a.ae", 1, 1), "wxyz" + i));
    }

    explainsInTime(result(design.toString(), findings));
  }

  /// Each block is another one that the registry does not list.
  @Test
  void manyUnlistedBlocksAreComparedWithARegistryPreparedOnce() {
    int each = MANY / 10;
    String long_ = "minecraft:" + "e".repeat(64);
    var design = new StringBuilder();
    var findings = new ArrayList<Finding>();
    for (int i = 0; i < each; i++) {
      design.append("cells c").append(i).append(" {\nblock = \"wxyz:").append(i).append("\"\n}\n");
      findings.add(
          new Finding.Named(
              Code.PLAN_CELLS,
              Cause.UNLISTED_BLOCK,
              new Place.Position("a.ae", 3 * i + 1, 1),
              "c" + i));
    }
    var metadata =
        new EditorResult.Metadata(
            List.of(), Map.of(), IntStream.range(0, each).mapToObj(i -> long_ + i).toList());

    explainsInTime(result(design.toString(), findings, metadata));
  }

  /// Every record of one long list has a field its member does not declare. Reading the list up to
  /// each takes minutes.
  @Test
  void findingsLateAmongManyRecordsAreExplainedWithoutAWalk() {
    var design = new StringBuilder("board b {\nitems = [\n");
    var findings = new ArrayList<Finding>();
    for (int i = 0; i < MANY / 2; i++) {
      design.append("{ y = 1 },\n");
      findings.add(finding(Code.MEMBER, Cause.UNKNOWN, i + 3, 3));
    }
    design.append("]\n}\n");

    List<Explanation> explained =
        explainsInTime(result(design.toString(), findings, recordsOfOneField()));

    assertTrue(
        explained.getLast().summary().contains("has no field `m`"), explained.getLast().summary());
  }

  /// Nested records and lists, brackets that close nothing and a list still open, on each of which
  /// the answer is that of a walk from the start of the member.
  @Test
  void theRecordOfAFindingIsTheOneAWalkToItFinds() {
    String design =
        "board b {\nitems = [ { x = 1 } { x = { y = [1] } } ] } ] x [ { [ { z = 1\nother = [";
    var explainer = new Explainer(result(design, List.of(), recordsOfOneField()));
    Document document = explainer.queries().documents().get("a.ae");
    var found = new LinkedHashSet<String>();
    for (int offset = 0; offset <= document.source().length(); offset++) {
      SourceText.LineColumn place = document.source().lineColumn(offset);
      Explainer.Located at =
          explainer.locate(finding(Code.MEMBER, Cause.UNKNOWN, place.line(), place.column()));
      var open = new ArrayList<String>();
      for (Token token : at.member().map(Member::value).orElse(List.of())) {
        if (token.start() >= at.offset()) break;
        String text = token.spelling();
        if (text.equals("{") || text.equals("[")) open.add(text);
        if ((text.equals("}") || text.equals("]")) && !open.isEmpty()) open.removeLast();
      }
      boolean records =
          at.member().map(m -> m.name().spelling()).equals(Optional.of("items"))
              && at.offset() >= at.member().orElseThrow().name().end();

      assertEquals(
          records && open.equals(List.of("[")),
          explainer.recordAtBrace(at).isPresent(),
          "offset " + offset);
      assertEquals(
          records && open.equals(List.of("[", "{")),
          explainer.recordAtField(at).isPresent(),
          "offset " + offset);
      found.add(String.join("", open));
    }
    // The text reaches both kinds of place and some that are neither.
    assertTrue(found.containsAll(List.of("", "[", "[{", "[{{")), found.toString());
  }

  /// A value can close a brace that nothing in it opened, which leaves nothing open.
  @Test
  void aBraceThatClosesNothingIsPassedOver() {
    String design = "board b { items = x { items = }";
    var explainer = new Explainer(result(design, List.of(), recordsOfOneField()));
    Document document = explainer.queries().documents().get("a.ae");

    for (int offset = 0; offset <= document.source().length(); offset++) {
      SourceText.LineColumn place = document.source().lineColumn(offset);
      Explainer.Located at =
          explainer.locate(finding(Code.MEMBER, Cause.UNKNOWN, place.line(), place.column()));

      assertFalse(explainer.recordAtBrace(at).isPresent(), "offset " + offset);
      assertFalse(explainer.recordAtField(at).isPresent(), "offset " + offset);
    }
  }

  /// What is kept for a member of records is kept for that member alone: each here has a place at
  /// the same offset as another, where only one is in a record.
  @Test
  void eachMemberOfRecordsKeepsItsOwnBrackets() {
    String inRecord = "board b {\nitems = [ { y = 1 } ]\n}\n";
    String inList = "board c {\nitems = [ [ y = 1 } ]\n}\n";
    var explainer =
        new Explainer(
            result(
                Map.of("site.ae", SITE, "a.ae", inRecord + inList, "b.ae", inList),
                List.of(),
                recordsOfOneField()));

    assertTrue(recordAt(explainer, "a.ae", 2, 13));
    assertFalse(recordAt(explainer, "a.ae", 5, 13));
    assertFalse(recordAt(explainer, "b.ae", 2, 13));
  }

  /// Each list leaves out its own names, though another at the same offsets of another file, or
  /// another of the same file, holds different ones.
  @Test
  void eachListOfAllowedElementsLeavesOutItsOwnNames() {
    String holdsZ = "protection p {\nallows = [\nwalla, wallz\n]\n}\n";
    String holdsS = "protection q {\nallows = [\nwalla, walls\n]\n}\n";
    Map<String, String> files =
        Map.of(
            "site.ae",
            SITE,
            "a.ae",
            holdsZ,
            "b.ae",
            holdsS + holdsZ,
            "c.ae",
            "cells walls { }\ncells wallz { }\n");
    var findings =
        Stream.of(new Place.Position("a.ae", 3, 1), new Place.Position("b.ae", 3, 1))
            .<Finding>map(
                place -> new Finding.Named(Code.PROTECTION, Cause.UNKNOWN_ELEMENT, place, "p"))
            .collect(Collectors.toCollection(ArrayList::new));
    findings.add(
        new Finding.Named(
            Code.PROTECTION, Cause.UNKNOWN_ELEMENT, new Place.Position("b.ae", 8, 1), "p"));

    List<String> offered =
        explainsInTime(
                result(files, findings, new EditorResult.Metadata(List.of(), Map.of(), List.of())))
            .stream()
            .map(explanation -> explanation.fixes().getFirst().title())
            .toList();

    assertEquals(
        List.of(
            "Change `walla` to `walls`", "Change `walla` to `wallz`", "Change `walla` to `walls`"),
        offered);
  }

  private static boolean recordAt(Explainer explainer, String path, int line, int column) {
    Finding found =
        new Finding.Named(Code.MEMBER, Cause.UNKNOWN, new Place.Position(path, line, column), "y");
    return explainer.recordAtField(explainer.locate(found)).isPresent();
  }

  /// A `board` kind whose `items` are records of one field.
  private static EditorResult.Metadata recordsOfOneField() {
    var field = new EditorResult.Field("x", "INTEGER", false, List.of(), Optional.empty());
    var board =
        new EditorResult.Kind(
            "example.seams",
            "board",
            Map.of("items", "RECORDS"),
            List.of(),
            List.of(),
            Optional.empty(),
            Set.of(),
            Map.of(),
            Map.of("items", List.of(field)));
    return new EditorResult.Metadata(List.of(board), Map.of(), List.of());
  }

  private static EditorResult.Kind kind(
      String name, Map<String, String> members, List<EditorResult.KindRead> reads) {
    return new EditorResult.Kind(
        "example.seams",
        name,
        members,
        List.of(),
        reads,
        Optional.empty(),
        Set.of(),
        Map.of(),
        Map.of());
  }

  private static List<Explanation> explainsInTime(EditorResult result) {
    List<Explanation> explained =
        Objects.requireNonNull(
            assertTimeoutPreemptively(
                Duration.ofSeconds(30), () -> new Explainer(result).explainAll()));

    assertEquals(result.diagnostics().size(), explained.size());
    return explained;
  }

  private static Finding finding(Code code, Cause cause, int line, int column) {
    return new Finding.Named(code, cause, new Place.Position("a.ae", line, column), "m");
  }

  private static EditorResult result(String design, List<Finding> findings) {
    return result(design, findings, new EditorResult.Metadata(List.of(), Map.of(), List.of()));
  }

  private static EditorResult result(
      String design, List<Finding> findings, EditorResult.Metadata metadata) {
    return result(Map.of("site.ae", SITE, "a.ae", design), findings, metadata);
  }

  private static EditorResult result(
      Map<String, String> files, List<Finding> findings, EditorResult.Metadata metadata) {
    var sources = new LinkedHashMap<String, EditorResult.Source>();
    files.entrySet().stream()
        .sorted(Map.Entry.comparingByKey())
        .forEach(file ->
            sources.put(
                file.getKey(),
                new EditorResult.Source(file.getValue().getBytes(StandardCharsets.UTF_8))));
    return new EditorResult(
        findings.stream()
            .map(found -> new EditorResult.Diagnostic(found, Finding.Standing.of(found, Set.of())))
            .toList(),
        sources,
        List.of(),
        Optional.empty(),
        Optional.of(metadata),
        Optional.empty(),
        NOTHING_RAN);
  }
}
