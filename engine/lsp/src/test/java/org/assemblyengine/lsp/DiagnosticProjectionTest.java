package org.assemblyengine.lsp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.engine.FindingContext;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.FindingCells;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.editor.EditorQuery;
import org.assemblyengine.engine.editor.EditorResult.Diagnostic;
import org.assemblyengine.engine.editor.Explanation;
import org.assemblyengine.lsp.SourcePositions.Encoding;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/// Tests diagnostic messages, evidence, related places, grouping, severity and clearing.
class DiagnosticProjectionTest {
  private static final JsonObject RANGE = range(0, 2);

  @ParameterizedTest
  @EnumSource(Encoding.class)
  void projectsTheWholeValueAcrossLinesInTheNegotiatedEncoding(Encoding encoding) {
    String text = "cells amber { block = \"😀\" box = [\r\n  1, 2\r\n] }\n";
    var result = FindingContext.sources(Map.of("a.ae", text.getBytes(StandardCharsets.UTF_8)));
    var finding =
        new Finding.Named(Code.VALUE, Cause.WRONG_TYPE, new Place.Position("a.ae", 1, 33), "box");
    var explanation = new FindingContext(result).explain(finding);
    var spans = new EditorProjection(result.sources(), path -> "file:///site/" + path, encoding);
    var projection =
        new DiagnosticProjection(
            path -> "file:///site/" + path,
            _ -> RANGE,
            spans::range,
            new DiagnosticProjection.Stamp(7, 2),
            DiagnosticProjection.FixConfidence.OMIT);
    var publications =
        projection.project(
            List.of(new Diagnostic(finding, Finding.Standing.ERROR)),
            List.of(explanation),
            Map.of(),
            Set.of());
    var diagnostic = first(publications.getFirst());
    assertEquals(
        new JsonObject(
            Map.of(
                "start",
                EditorWorkspace.position(
                    new SourcePositions.Position(0, encoding == Encoding.UTF16 ? 33 : 32)),
                "end",
                EditorWorkspace.position(new SourcePositions.Position(2, 1)))),
        diagnostic.members().get("range"));
    var data = (JsonObject) diagnostic.members().get("data");
    assertEquals(new JsonString(explanation.summary()), data.members().get("primaryLabel"));
  }

  @Test
  void groupsFindingsAndClearsPreviouslyPublishedPaths() {
    var named =
        new Finding.Named(Code.MEMBER, Cause.MISSING, new Place.Position("b.ae", 1, 3), "box");
    var whole = new Finding.Plain(Code.SYNTAX, Cause.INVALID_ENCODING, Place.NONE);

    var result =
        projection()
            .project(
                List.of(
                    new Diagnostic(named, Finding.Standing.WARNING),
                    new Diagnostic(whole, Finding.Standing.ERROR)),
                List.of(bare(named), bare(whole)),
                Map.of("b.ae", 4),
                Set.of("a.ae"));

    assertEquals(
        List.of("a.ae", "b.ae", "world.ae"),
        result.stream().map(DiagnosticProjection.Publication::path).toList());
    assertEquals(
        "{\"diagnostics\":[],\"uri\":\"file:///site/a.ae\"}", json(result.get(0).params()));
    JsonObject missing = first(result.get(1));
    assertEquals(new JsonInteger(2), missing.members().get("severity"));
    assertEquals(new JsonInteger(4), result.get(1).params().members().get("version"));
    JsonObject encoding = first(result.get(2));
    assertEquals(range(0, 0), encoding.members().get("range"), "no place covers the start");
    assertFalse(result.get(2).params().members().containsKey("version"));
  }

  @Test
  void writesTheSummaryAndFirstStepAndKeepsTheEvidenceInData() {
    var finding =
        new Finding.Named(
            Code.LOWERING, Cause.UNKNOWN_READ, new Place.Position("a.ae", 1, 1), "bust");
    var root =
        new Finding.Named(Code.MEMBER, Cause.UNKNOWN, new Place.Position("b.ae", 2, 3), "blok");
    var explanation =
        new Explanation(
            finding,
            Explanation.Category.SOURCE,
            "`bust` cannot read `floor` through `on`.",
            List.of(new Explanation.Fact("member", "on"), new Explanation.Fact("target", "floor")),
            List.of("Background."),
            List.of(
                new Explanation.Step("Name an element that can be read.", Optional.of("ex")),
                new Explanation.Step("Or change `floor`.", Optional.empty())),
            Optional.of(new Explanation.Related(new EditorQuery.Range("a.ae", 0, 4), "The name.")),
            List.of(
                new Explanation.Related(
                    new EditorQuery.Range("a.ae", 0, 4), "`on` names `floor` here.")),
            List.of(
                new Explanation.Fix(
                    "Rename",
                    "The value moves.",
                    List.of(new Explanation.Edit(new EditorQuery.Range("a.ae", 0, 4), "x")),
                    true)),
            Optional.of(root),
            List.of("contracts/findings.json#AE3003"));

    JsonObject diagnostic =
        projection().diagnostic(new Diagnostic(finding, Finding.Standing.ERROR), explanation);

    assertEquals(
        new JsonString(
            "`bust` cannot read `floor` through `on`.\nName an element that can be read."),
        diagnostic.members().get("message"));
    assertEquals(
        "[{\"location\":{\"range\":"
            + json(RANGE)
            + ",\"uri\":\"file:///site/b.ae\"},\"message\":\"This is the root cause: The member"
            + " blok is unknown.\"},{\"location\":{\"range\":"
            + json(range(0, 4))
            + ",\"uri\":\"file:///site/a.ae\"},\"message\":\"`on` names `floor` here.\"}]",
        json(diagnostic.members().get("relatedInformation")));
    var data = (JsonObject) diagnostic.members().get("data");
    assertEquals(range(0, 4), diagnostic.members().get("range"));
    assertEquals(
        "{\"catalogMessage\":\"bust cannot be lowered: unknown_read.\",\"category\":\"source\","
            + "\"cause\":\"unknown_read\",\"cells\":[],\"cellsOmitted\":0,\"column\":1,"
            + "\"compile\":7,\"context\":2,"
            + "\"details\":[\"Background.\"],\"facts\":[{\"name\":\"member\",\"value\":\"on\"},"
            + "{\"name\":\"target\",\"value\":\"floor\"}],\"fixes\":[{\"effect\":\"The value"
            + " moves.\",\"preferred\":true,\"title\":\"Rename\"}],\"line\":1,\"member\":null,"
            + "\"name\":\"bust\",\"primaryLabel\":\"The name.\","
            + "\"references\":[\"contracts/findings.json#AE3003\"],\"root\":{\"cause\":"
            + "\"unknown\",\"code\":\"AE2003\",\"name\":\"blok\",\"range\":"
            + json(RANGE)
            + ",\"uri\":\"file:///site/b.ae\"},\"steps\":[{\"example\":\"ex\",\"text\":\"Name an"
            + " element that can be read.\"},{\"text\":\"Or change `floor`.\"}]}",
        json(data));
  }

  @Test
  void anExplanationWithoutOptionalPartsStillHasEveryDataMember() {
    var finding = new Finding.Plain(Code.SYNTAX, Cause.INVALID_ENCODING, Place.NONE);

    JsonObject diagnostic =
        projection().diagnostic(new Diagnostic(finding, Finding.Standing.ERROR), bare(finding));

    assertEquals(new JsonString(finding.message()), diagnostic.members().get("message"));
    assertFalse(diagnostic.members().containsKey("relatedInformation"));
    var data = (JsonObject) diagnostic.members().get("data");
    assertEquals(
        List.of(
            "catalogMessage",
            "category",
            "cause",
            "cells",
            "cellsOmitted",
            "column",
            "compile",
            "context",
            "details",
            "facts",
            "fixes",
            "line",
            "member",
            "name",
            "references",
            "root",
            "steps"),
        data.members().keySet().stream().sorted().toList());
  }

  @Test
  void theCellsOfAFindingAreInDataAsArraysAndLeaveTheRestOfTheDiagnosticAlone() {
    var place = new Place.Position("a.ae", 1, 7);
    var cells =
        FindingCells.of(
            List.of(
                new FindingCells.Cell(3, 1, 1),
                new FindingCells.Cell(3, 0, 1),
                new FindingCells.Cell(-2, 0, 1)));
    var with = new Finding.Named(Code.PHYSICAL_COMPONENT, Cause.NEWLY_FLOATING, place, "d", cells);
    var without = new Finding.Named(Code.PHYSICAL_COMPONENT, Cause.NEWLY_FLOATING, place, "d");

    JsonObject listed =
        projection().diagnostic(new Diagnostic(with, Finding.Standing.ERROR), bare(with));
    JsonObject none =
        projection().diagnostic(new Diagnostic(without, Finding.Standing.ERROR), bare(without));

    var data = (JsonObject) listed.members().get("data");
    assertEquals(
        "[[-2,0,1],[3,0,1],[3,1,1]]", json(data.members().get("cells")), "ascending y, z, x");
    assertEquals(new JsonInteger(0), data.members().get("cellsOmitted"));
    assertEquals(none.members().get("range"), listed.members().get("range"));
    assertEquals(none.members().get("message"), listed.members().get("message"));
    assertEquals(none.members().get("severity"), listed.members().get("severity"));
  }

  @Test
  void theCountOfCellsLeftOutIsInData() {
    var found = new java.util.ArrayList<FindingCells.Cell>();
    for (int i = 0; i < 20; i++) {
      found.add(new FindingCells.Cell(i, 0, 0));
    }
    var finding =
        new Finding.Named(
            Code.PHYSICAL_FALLING,
            Cause.FALLING,
            new Place.Position("a.ae", 1, 7),
            "d",
            FindingCells.of(found));

    JsonObject diagnostic =
        projection().diagnostic(new Diagnostic(finding, Finding.Standing.ERROR), bare(finding));

    var data = (JsonObject) diagnostic.members().get("data");
    assertEquals(16, ((JsonArray) data.members().get("cells")).elements().size());
    assertEquals(new JsonInteger(4), data.members().get("cellsOmitted"));
  }

  @Test
  void preservesInterleavedFindingOrderAndPublishesPathsByCodePointOrder() {
    String privateUsePath = ".ae";
    String supplementaryPath = "𐀀.ae";
    var findings =
        List.of(
            diagnostic(supplementaryPath, 9, "supplementary-later"),
            diagnostic(privateUsePath, 8, "private-use-later"),
            diagnostic(supplementaryPath, 1, "supplementary-earlier"),
            diagnostic(privateUsePath, 2, "private-use-earlier"));

    var result =
        projection()
            .project(
                findings,
                findings.stream().map(d -> bare(d.finding())).toList(),
                Map.of(),
                Set.of());

    assertEquals(
        List.of(privateUsePath, supplementaryPath),
        result.stream().map(DiagnosticProjection.Publication::path).toList());
    assertEquals(
        List.of("AE2003:private-use-later", "AE2003:private-use-earlier"),
        diagnosticLabels(result.get(0)));
    assertEquals(
        List.of("AE2003:supplementary-later", "AE2003:supplementary-earlier"),
        diagnosticLabels(result.get(1)));
  }

  @Test
  void confidenceIsIndependentOfPreferenceAndAbsentForSemanticEdits() {
    var projection =
        new DiagnosticProjection(
            path -> "file:///site/" + path,
            _ -> RANGE,
            _ -> RANGE,
            new DiagnosticProjection.Stamp(7, 2),
            DiagnosticProjection.FixConfidence.INCLUDE);
    var edits = List.of(new Explanation.Edit(new EditorQuery.Range("a.ae", 0, 1), ","));
    var syntax = new Explanation.Fix("Separate", "Two items", edits, true, Optional.of("likely"));
    var semantic = new Explanation.Fix("Rename", "New name", edits, true);
    assertEquals(new JsonString("likely"), projection.actionData(syntax).members().get("sure"));
    assertEquals(
        Map.of("effect", new JsonString("New name")), projection.actionData(semantic).members());
  }

  private static DiagnosticProjection projection() {
    return new DiagnosticProjection(
        path -> "file:///site/" + path,
        _ -> RANGE,
        span -> range(span.start(), span.end()),
        new DiagnosticProjection.Stamp(7, 2),
        DiagnosticProjection.FixConfidence.OMIT);
  }

  /// An explanation that adds nothing to the finding.
  private static Explanation bare(Finding finding) {
    return new Explanation(
        finding,
        Explanation.Category.SOURCE,
        finding.message(),
        List.of(),
        List.of(),
        List.of(),
        Optional.empty(),
        List.of(),
        List.of(),
        Optional.empty(),
        List.of());
  }

  private static JsonObject range(int start, int end) {
    return new JsonObject(
        Map.of(
            "start",
            new JsonObject(Map.of("line", new JsonInteger(0), "character", new JsonInteger(start))),
            "end",
            new JsonObject(Map.of("line", new JsonInteger(0), "character", new JsonInteger(end)))));
  }

  private static JsonObject first(DiagnosticProjection.Publication publication) {
    return (JsonObject)
        ((JsonArray) publication.params().members().get("diagnostics")).elements().getFirst();
  }

  private static Diagnostic diagnostic(String path, int line, String member) {
    var finding =
        new Finding.Named(Code.MEMBER, Cause.MISSING, new Place.Position(path, line, 1), member);
    return new Diagnostic(finding, Finding.Standing.ERROR);
  }

  private static List<String> diagnosticLabels(DiagnosticProjection.Publication publication) {
    var diagnostics = (JsonArray) publication.params().members().get("diagnostics");
    return diagnostics.elements().stream()
        .map(value -> {
          var diagnostic = (JsonObject) value;
          var data = (JsonObject) diagnostic.members().get("data");
          var code = (JsonString) diagnostic.members().get("code");
          var member = (JsonString) data.members().get("member");
          return code.value() + ":" + member.value();
        })
        .toList();
  }

  private static String json(Object value) {
    return new String(
        CanonicalJson.write((org.assemblyengine.canonical.json.JsonValue) value),
        StandardCharsets.UTF_8);
  }
}
