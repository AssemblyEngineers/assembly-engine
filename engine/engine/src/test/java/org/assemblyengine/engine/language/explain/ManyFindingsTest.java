package org.assemblyengine.engine.language.explain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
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
    var sources = new LinkedHashMap<String, EditorResult.Source>();
    Map.of("site.ae", SITE, "a.ae", design).entrySet().stream()
        .sorted(Map.Entry.comparingByKey())
        .forEach(file ->
            sources.put(
                file.getKey(),
                new EditorResult.Source(file.getValue().getBytes(StandardCharsets.UTF_8))));
    return new EditorResult(
        findings.stream()
            .map(found -> new EditorResult.Diagnostic(found, Finding.Standing.ERROR))
            .toList(),
        sources,
        List.of(),
        Optional.empty(),
        Optional.of(metadata),
        Optional.empty(),
        NOTHING_RAN);
  }
}
