package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.OptionalLong;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.engine.command.BoxQuery;
import org.assemblyengine.engine.command.DigestPrefix;
import org.assemblyengine.engine.command.Queried;
import org.assemblyengine.engine.command.ServerInfo;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.FindingCells;
import org.assemblyengine.engine.core.Place;
import org.junit.jupiter.api.Test;

/// Pins the cells of a finding in an event and the finding line, which shows none.
class EventJsonTest {
  private static final Place PLACE = new Place.Position("a.ae", 1, 7);

  @Test
  void standaloneSolveEventsIncludeResultAndUnknownProgressTotal() {
    var start = new Event.SolveStarted("route3", "example.transport", "route");
    var progress = new Event.SolveProgress(2, OptionalLong.empty());
    var finding = new Finding.Named(Code.SOLVE, Cause.CANCELLED, Place.NONE, "route3");
    var refused = new Event.SolveRefused(List.of(finding), Optional.empty());
    var finished = new Event.SolveFinished(new JsonObject(Map.of()));

    assertEquals(
        "{\"command\":\"solve\",\"component\":\"example.transport\",\"element\":\"route3\","
            + "\"event\":\"started\",\"solver\":\"route\"}",
        new String(CanonicalJson.write(EventJson.of(start)), StandardCharsets.UTF_8));
    assertEquals(
        "{\"done\":2,\"event\":\"progress\",\"total\":null}",
        new String(CanonicalJson.write(EventJson.of(progress)), StandardCharsets.UTF_8));
    assertEquals(
        "{\"event\":\"refused\",\"findings\":[{\"cause\":\"cancelled\",\"code\":\"AE8026\","
            + "\"message\":\"The solve for route3 cannot finish: cancelled.\",\"name\":\"route3\"}],"
            + "\"result\":null}",
        new String(CanonicalJson.write(EventJson.of(refused)), StandardCharsets.UTF_8));
    assertEquals(
        "{\"event\":\"finished\",\"result\":{}}",
        new String(CanonicalJson.write(EventJson.of(finished)), StandardCharsets.UTF_8));
  }

  private static String json(Finding... findings) {
    return new String(
        CanonicalJson.write(EventJson.of(new Event.Refused(List.of(findings)))),
        StandardCharsets.UTF_8);
  }

  @Test
  void aFindingWithCellsHasThemAsArraysOfThreeIntegersInAscendingOrder() {
    var cells =
        FindingCells.of(List.of(new FindingCells.Cell(3, 1, 1), new FindingCells.Cell(-3, 0, 1)));
    var finding = new Finding.Named(Code.PHYSICAL_FALLING, Cause.FALLING, PLACE, "dune", cells);

    assertEquals(
        "{\"event\":\"refused\",\"findings\":[{\"cause\":\"falling\",\"cells\":[[-3,0,1],[3,1,1]],"
            + "\"code\":\"AE4160\",\"column\":7,\"line\":1,\"message\":\"The cells of dune leave a"
            + " falling block with nothing under it.\",\"name\":\"dune\",\"path\":\"a.ae\"}]}",
        json(finding));
  }

  @Test
  void theCountOfCellsLeftOutIsAMemberExactlyWhenThereAreSome() {
    var found = new ArrayList<FindingCells.Cell>();
    for (int x = 0; x < 20; x++) {
      found.add(new FindingCells.Cell(x, 0, 0));
    }
    var capped =
        new Finding.Named(
            Code.PHYSICAL_LEAF, Cause.DECAYING, PLACE, "crown", FindingCells.of(found));
    var full =
        new Finding.Named(
            Code.PHYSICAL_LEAF,
            Cause.DECAYING,
            PLACE,
            "crown",
            FindingCells.of(found.subList(0, 16)));

    assertTrue(json(capped).contains("\"cells_omitted\":4"));
    assertTrue(json(capped).contains("\"cells\":[[0,0,0],"));
    assertFalse(json(full).contains("cells_omitted"));
    assertTrue(json(full).contains("\"cells\":[[0,0,0],"));
  }

  @Test
  void aSingleCellLeftOutIsStillCounted() {
    var found = new ArrayList<FindingCells.Cell>();
    for (int x = 0; x <= FindingCells.CAP; x++) {
      found.add(new FindingCells.Cell(x, 0, 0));
    }
    var oneLeftOut =
        new Finding.Named(
            Code.PHYSICAL_LEAF, Cause.DECAYING, PLACE, "crown", FindingCells.of(found));

    assertTrue(json(oneLeftOut).contains("\"cells_omitted\":1"));
    assertTrue(json(oneLeftOut).contains("\"cells\":[[0,0,0],"));
  }

  @Test
  void aFindingWithNoCellHasNeitherMember() {
    var finding = new Finding.Named(Code.PHYSICAL_COMPONENT, Cause.NEWLY_FLOATING, PLACE, "d");

    assertFalse(json(finding).contains("\"cells\""));
    assertFalse(json(finding).contains("cells_omitted"));
  }

  @Test
  void aFindingLineShowsNoCell() {
    var cells = FindingCells.of(List.of(new FindingCells.Cell(3, 1, 1)));
    var finding =
        new Finding.Named(Code.PHYSICAL_COMPONENT, Cause.NEWLY_FLOATING, PLACE, "d", cells);

    assertEquals(
        "AE4090 newly_floating at a.ae:1:7: The cells of d leave a component of blocks with no"
            + " support.",
        Lines.finding(finding));
  }

  @Test
  void aRefusedFindingsReasonIsInItsMessageInTheEventAndTheLine() {
    var finding = Finding.Named.refused(PLACE, "lintel", "span must be at least 2 cells");

    assertTrue(
        json(finding).contains("lintel cannot be lowered: refused: span must be at least 2 cells"));
    assertEquals(
        "AE3003 refused at a.ae:1:7: lintel cannot be lowered: refused: span must be at least 2 cells",
        Lines.finding(finding));
  }

  // A refusal of `ae component add` names its part as every named finding does.
  @Test
  void aRefusalOfTheDistributionCodesCarriesTheNameOfItsPart() {
    var index = new Finding.Named(Code.DISTRIBUTION_INDEX, Cause.UNSIGNED, Place.NONE, "http://h/");
    var component =
        new Finding.Named(Code.DISTRIBUTION_COMPONENT, Cause.LOCKED, Place.NONE, "example.a");

    assertEquals(
        "{\"event\":\"refused\",\"findings\":[{\"cause\":\"locked\",\"code\":\"AE8020\","
            + "\"message\":\"The component example.a cannot be added: locked.\","
            + "\"name\":\"example.a\"}]}",
        json(component));
    assertTrue(json(index).contains("\"name\":\"http://h/\""));
  }

  @Test
  void aQueryAnswerHasAPayloadOnlyWhereTheContentHasOneAndNullForAnUnknownRun() {
    var answer =
        new Queried(
            "minecraft:overworld",
            "sha256:" + "a".repeat(64),
            1000,
            3,
            1,
            List.of(
                new Queried.Content("minecraft:stone", Map.of(), Optional.empty()),
                new Queried.Content(
                    "minecraft:chest", Map.of("type", "single"), Optional.of("CgAA"))),
            List.of(
                new Queried.Run(OptionalInt.of(0), 0, 0, 1, 2),
                new Queried.Run(OptionalInt.of(1), 1, 1, 1, 2),
                new Queried.Run(OptionalInt.empty(), 2, 2, 1, 2)));

    assertEquals(
        "{\"cells\":3,\"dimension\":\"minecraft:overworld\",\"event\":\"finished\","
            + "\"palette\":[{\"block\":\"minecraft:stone\",\"properties\":{}},"
            + "{\"block\":\"minecraft:chest\",\"payload\":\"CgAA\","
            + "\"properties\":{\"type\":\"single\"}}],"
            + "\"runs\":[{\"content\":0,\"from\":[0,1,2],\"to\":[0,1,2]},"
            + "{\"content\":1,\"from\":[1,1,2],\"to\":[1,1,2]},"
            + "{\"content\":null,\"from\":[2,1,2],\"to\":[2,1,2]}],"
            + "\"snapshot\":\"sha256:"
            + "a".repeat(64)
            + "\",\"tick\":1000,\"unknown\":1}",
        new String(
            CanonicalJson.write(EventJson.of(new Event.QueryAnswered(answer))),
            StandardCharsets.UTF_8));
  }

  @Test
  void aQueryStartsWithTheSelectorAsWrittenAndTheCornersAsArrays() {
    var started =
        new Event.QueryStarted(
            new Form.Written("sha256:a04f", new DigestPrefix("a04f")),
            new BoxQuery.Corner(-1, 0, 2),
            new BoxQuery.Corner(3, 4, 5));

    assertEquals(
        "{\"command\":\"query\",\"event\":\"started\",\"max\":[3,4,5],\"min\":[-1,0,2],"
            + "\"snapshot\":\"sha256:a04f\"}",
        new String(CanonicalJson.write(EventJson.of(started)), StandardCharsets.UTF_8));
  }

  @Test
  void anInfoAnswerKeepsTheDimensionsInTheOrderGiven() {
    var info =
        new ServerInfo(
            "1.20.1",
            "0.1.0",
            "0.2.0",
            List.of(
                new ServerInfo.Dimension("b:z", -64, 384),
                new ServerInfo.Dimension("a:y", 0, 256)));

    String json =
        new String(
            CanonicalJson.write(EventJson.of(new Event.Informed(info))), StandardCharsets.UTF_8);

    assertTrue(json.indexOf("b:z") < json.indexOf("a:y"), json);
    assertTrue(json.contains("\"min_y\":-64"), json);
  }
}
