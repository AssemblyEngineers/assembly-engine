package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.engine.command.BuildCheck;
import org.assemblyengine.engine.command.RollbackOutcome;
import org.assemblyengine.engine.command.Verification;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.Test;

/// Pins the two event forms and the text of check and rollback reports.
class CheckReportTest {
  private static Event.Checked checked(Verification verdict) {
    return new Event.Checked("r-000000000001", new BuildCheck(verdict, Optional.empty()));
  }

  private static String text(Event event) {
    var bytes = new ByteArrayOutputStream();
    try (var out = new PrintStream(bytes, true, StandardCharsets.UTF_8)) {
      new EventSink(Rendering.TEXT, InputStream.nullInputStream(), out, out).emit(event);
    }
    return bytes.toString(StandardCharsets.UTF_8);
  }

  @Test
  void reportsGameChangesOnLandingWithoutChangingTheFirstForm() {
    var event =
        checked(
            new Verification.Landed(
                "p-fa33de085ac59a25",
                List.of(),
                Optional.empty(),
                new Verification.GameChanges(252, 20)));
    assertEquals(
        "landed: r-000000000001, plan p-fa33de085ac59a25, "
            + "272 cells changed by the game itself (leaves 252, soil 20)\n",
        text(event));
    assertEquals(
        "{\"event\":\"finished\",\"not_checked\":[],\"plan_id\":\"p-fa33de085ac59a25\","
            + "\"receipt_id\":\"r-000000000001\",\"verdict\":\"landed\"}",
        new String(CanonicalJson.write(EventJson.of(event)), StandardCharsets.UTF_8));
    assertEquals(
        "{\"cells\":[],\"cells_omitted\":0,\"event\":\"finished\","
            + "\"game_changes\":{\"leaves\":252,\"soil\":20},\"groups\":[],\"groups_omitted\":0,"
            + "\"not_checked\":[],\"plan_id\":\"p-fa33de085ac59a25\","
            + "\"receipt_id\":\"r-000000000001\",\"verdict\":\"landed\"}",
        new String(
            CanonicalJson.write(EventJson.of(event, EventForm.SECOND)), StandardCharsets.UTF_8));
  }

  @Test
  void countOnlyVerdictPreservesItsOriginalTextAndFirstForm() {
    var event = checked(new Verification.Differs("p-fa33de085ac59a25", 5));
    assertEquals(
        "differs: r-000000000001, plan p-fa33de085ac59a25, cells differing: 5\n", text(event));
    assertEquals(
        "{\"cells_differing\":5,\"event\":\"finished\",\"plan_id\":\"p-fa33de085ac59a25\","
            + "\"receipt_id\":\"r-000000000001\",\"verdict\":\"differs\"}",
        new String(CanonicalJson.write(EventJson.of(event)), StandardCharsets.UTF_8));
  }

  @Test
  void ordinaryMismatchesCarryBothStatesWithoutTheDataFlag() {
    var expected = new Verification.State("minecraft:stone", Map.of());
    var found = new Verification.State("minecraft:air", Map.of());
    var pair = new Verification.Difference(expected, found);
    var at = new Position(1, 2, 3);
    var event =
        checked(
            new Verification.Differs(
                "p-fa33de085ac59a25",
                17,
                List.of(new Verification.Group(pair, 1, at)),
                16,
                List.of(new Verification.Cell(pair, at)),
                new Verification.GameChanges(0, 2)));
    var report = EventJson.checkedSecond(event).members();
    for (String name : List.of("groups", "cells")) {
      var entries = assertInstanceOf(JsonArray.class, report.get(name));
      var entry = assertInstanceOf(JsonObject.class, entries.elements().getFirst()).members();
      assertFalse(entry.containsKey("data_differs"));
      assertEquals(
          "{\"block\":\"minecraft:stone\",\"properties\":{}}",
          new String(CanonicalJson.write(entry.get("expected")), StandardCharsets.UTF_8));
      assertEquals(
          "{\"block\":\"minecraft:air\",\"properties\":{}}",
          new String(CanonicalJson.write(entry.get("found")), StandardCharsets.UTF_8));
    }
    assertEquals(new JsonInteger(16), report.get("groups_omitted"));
    assertEquals(new JsonInteger(16), report.get("cells_omitted"));
    assertEquals(
        """
        differs: r-000000000001, plan p-fa33de085ac59a25, cells differing: 17, 2 cells changed by the game itself (leaves 0, soil 2)
        1 x minecraft:stone expected, minecraft:air found, first at 1, 2, 3
        16 more groups omitted
        """,
        text(event));
  }

  @Test
  void uncheckedAndPhysicalVerdictsKeepEmptyListsAndTheirOwnEvidence() {
    var finding = new Finding.Named(Code.STORED_FILE, Cause.UNKNOWN, Place.NONE, "0".repeat(64));
    var unchecked = checked(new Verification.NotChecked(List.of(finding)));
    var physical =
        checked(
            new Verification.Floating("p-fa33de085ac59a25", 3, new Verification.GameChanges(2, 0)));
    for (var event : List.of(unchecked, physical)) {
      var report = EventJson.checkedSecond(event).members();
      assertEquals(new JsonArray(List.of()), report.get("groups"));
      assertEquals(new JsonArray(List.of()), report.get("cells"));
      assertEquals(new JsonInteger(0), report.get("groups_omitted"));
      assertEquals(new JsonInteger(0), report.get("cells_omitted"));
      assertFalse(report.containsKey("cells_differing"));
    }
    var refusal = EventJson.checkedSecond(unchecked).members();
    assertEquals(1, assertInstanceOf(JsonArray.class, refusal.get("findings")).elements().size());
    assertEquals(
        "{\"leaves\":0,\"soil\":0}",
        new String(CanonicalJson.write(refusal.get("game_changes")), StandardCharsets.UTF_8));
    var floating = EventJson.checkedSecond(physical).members();
    assertEquals(new JsonInteger(3), floating.get("physical_findings"));
    assertEquals(
        "{\"leaves\":2,\"soil\":0}",
        new String(CanonicalJson.write(floating.get("game_changes")), StandardCharsets.UTF_8));
  }

  @Test
  void aStageWithSoilPutsItsReminderAfterTheCellsLeftBehind() {
    var left = List.of(new RollbackOutcome.LeftCell(1, 2, 3, RollbackOutcome.LeftCause.CHANGED));
    var stage =
        new Event.StageRolledBack(
            1, "undo", "apply", "receipts/undo", 4, left, RollbackOutcome.Soil.PRESENT);
    assertEquals(
        """
        rolled back: receipts/undo
        left: 1 2 3 changed
        Soil beside the build may keep turning between dirt, grass and mycelium for a while.
        """,
        text(stage));
    var withoutSoil =
        new Event.StageRolledBack(
            1, "undo", "apply", "receipts/undo", 4, left, RollbackOutcome.Soil.ABSENT);
    assertEquals("rolled back: receipts/undo\nleft: 1 2 3 changed\n", text(withoutSoil));
    assertEquals(EventJson.of(withoutSoil), EventJson.of(stage));
  }

  @Test
  void identifiesADataDifferenceWithoutPrintingTheData() {
    var chest = new Verification.State("minecraft:chest", Map.of("facing", "north"));
    var pair = new Verification.Difference(chest, chest);
    var at = new Position(-2, 4, 9);
    var event =
        checked(
            new Verification.Differs(
                "p-fa33de085ac59a25",
                1,
                List.of(new Verification.Group(pair, 1, at)),
                0,
                List.of(new Verification.Cell(pair, at)),
                Verification.GameChanges.NONE));
    assertEquals(
        """
        differs: r-000000000001, plan p-fa33de085ac59a25, cells differing: 1
        1 x minecraft:chest[facing=north] expected, minecraft:chest[facing=north] found, first at -2, 4, 9 (same block, different contents)
        """,
        text(event));
    String state = "{\"block\":\"minecraft:chest\",\"properties\":{\"facing\":\"north\"}}";
    assertEquals(
        "{\"cells\":[{\"at\":[-2,4,9],\"data_differs\":true,\"expected\":"
            + state
            + ",\"found\":"
            + state
            + "}],\"cells_differing\":1,\"cells_omitted\":0,"
            + "\"event\":\"finished\",\"game_changes\":{\"leaves\":0,\"soil\":0},"
            + "\"groups\":[{\"count\":1,\"data_differs\":true,\"expected\":"
            + state
            + ",\"first\":[-2,4,9],\"found\":"
            + state
            + "}],\"groups_omitted\":0,"
            + "\"plan_id\":\"p-fa33de085ac59a25\",\"receipt_id\":\"r-000000000001\","
            + "\"verdict\":\"differs\"}",
        new String(
            CanonicalJson.write(EventJson.of(event, EventForm.SECOND)), StandardCharsets.UTF_8));
  }
}
