package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.engine.command.ComponentsAdded.LibraryChange;
import org.assemblyengine.engine.command.ComponentsAdded.LockedJar;
import org.assemblyengine.engine.command.ComponentsRemoved;
import org.assemblyengine.engine.command.ConversionOutcome;
import org.assemblyengine.engine.command.RollbackOutcome;
import org.assemblyengine.engine.command.RollbackOutcome.LeftCause;
import org.assemblyengine.engine.command.RollbackOutcome.LeftCell;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Place;
import org.junit.jupiter.api.Test;

/// Pins the lifecycle and output order where the JSON stream and terminal render the same events.
class EventOutputTest {
  @Test
  void reportsEveryBlockingPositionAndTheLatestReceiptToUndoFirst() {
    var declared =
        new RollbackOutcome.Declined(
            "r-000000000001",
            RollbackOutcome.Reason.CLAIMED,
            "r-000000000001",
            Optional.empty(),
            ".ae-world/history/entries",
            List.of(
                new RollbackOutcome.Blocker(
                    "r-000000000002",
                    "bay",
                    "minecraft:overworld",
                    -1,
                    0,
                    2,
                    RollbackOutcome.Reason.CLAIMED),
                new RollbackOutcome.Blocker(
                    "r-000000000003",
                    "bay",
                    "minecraft:overworld",
                    0,
                    1,
                    2,
                    RollbackOutcome.Reason.DEPENDENT)));
    var events = List.<Event>of(new Event.RollbackBlocked(declared));
    var text = emit(Rendering.TEXT, events).stdout();
    assertTrue(
        text.endsWith(
            """
            r-000000000002 bay minecraft:overworld [-1,0,2] claimed
            r-000000000003 bay minecraft:overworld [0,1,2] dependent
            Undo r-000000000003 first.
            """));
    var json = emit(Rendering.JSON, events).stdout();
    assertEquals(1L, json.lines().count());
    assertTrue(json.contains("\"event\":\"refused\""));
    assertTrue(json.contains("\"undo_first\":\"r-000000000003\""));
    assertTrue(
        json.contains(
            "\"blockers\":["
                + "{\"assembly\":\"bay\",\"at\":[-1,0,2],\"cause\":\"claimed\","
                + "\"dimension\":\"minecraft:overworld\",\"owners\":[],"
                + "\"receipt_id\":\"r-000000000002\",\"retained\":false},"
                + "{\"assembly\":\"bay\",\"at\":[0,1,2],\"cause\":\"dependent\","
                + "\"dimension\":\"minecraft:overworld\",\"owners\":[],"
                + "\"receipt_id\":\"r-000000000003\",\"retained\":false}]"));
  }

  @Test
  void reportsRetainedOwnersWithoutRecommendingASecondUndo() {
    var blocker =
        new RollbackOutcome.Blocker(
            "r-000000000002",
            "bay",
            "minecraft:overworld",
            1,
            2,
            3,
            RollbackOutcome.Reason.CLAIMED,
            List.of("bay.first", "bay.second"),
            true);
    var decline =
        new RollbackOutcome.Declined(
            "r-000000000001",
            blocker.reason(),
            blocker.receiptId(),
            Optional.empty(),
            ".ae-world/history/entries",
            List.of(blocker));
    var events = List.<Event>of(new Event.RollbackBlocked(decline));
    assertTrue(
        emit(Rendering.TEXT, events)
            .stdout()
            .endsWith("claimed bay.first, bay.second (retained after rollback)\n"));
    var json = emit(Rendering.JSON, events).stdout();
    assertTrue(json.contains("\"owners\":[\"bay.first\",\"bay.second\"]"));
    assertTrue(json.contains("\"retained\":true"));
    assertTrue(json.contains("\"undo_first\":null"));
  }

  @Test
  void emitsTheConversionResultAsOneCanonicalObjectOrAStatusLine() {
    var result =
        new JsonObject(
            Map.of(
                "status",
                new JsonString("settled"),
                "reason",
                new JsonString("No interrupted conversion or undo.")));
    var events =
        List.<Event>of(new Event.WorldConversion(new ConversionOutcome(result, Optional.empty())));
    var expected =
        new Output(
            "{\"reason\":\"No interrupted conversion or undo.\",\"status\":\"settled\"}\n", "");
    assertEquals(expected, emit(Rendering.JSON, events));
    assertEquals(
        new Output("settled. No interrupted conversion or undo.\n", ""),
        emit(Rendering.TEXT, events));
  }

  @Test
  void stagedRollbackKeepsReceiptOrderAndEmitsItsTotalOnlyInJson() {
    List<Event> events =
        List.of(
            new Event.RollbackStarted("original", "sandbox"),
            new Event.StageRolledBack(
                1,
                "undo-1",
                "apply-1",
                "receipts/undo-1",
                4,
                List.of(
                    new LeftCell(2, 5, 0, LeftCause.SUPPORT),
                    new LeftCell(-1, 5, 0, LeftCause.CHANGED))),
            new Event.StageRolledBack(0, "undo-0", "apply-0", "receipts/undo-0", 3, List.of()),
            new Event.StagesRolledBack("original", 7));

    assertEquals(
        new Output(
            "{\"command\":\"rollback\",\"event\":\"started\",\"receipt_id\":\"original\","
                + "\"server\":\"sandbox\"}\n"
                + "{\"cells\":4,\"event\":\"stage_finished\",\"left\":["
                + "{\"at\":[2,5,0],\"cause\":\"support\"},{\"at\":[-1,5,0],\"cause\":\"changed\"}],"
                + "\"path\":\"receipts/undo-1\",\"receipt_id\":\"undo-1\","
                + "\"rolls_back\":\"apply-1\",\"stage\":1}\n"
                + "{\"cells\":3,\"event\":\"stage_finished\",\"path\":\"receipts/undo-0\","
                + "\"receipt_id\":\"undo-0\",\"rolls_back\":\"apply-0\",\"stage\":0}\n"
                + "{\"cells\":7,\"event\":\"finished\",\"rolls_back\":\"original\"}\n",
            ""),
        emit(Rendering.JSON, events));
    assertEquals(
        new Output(
            """
            rolled back: receipts/undo-1
            left: 2 5 0 support
            left: -1 5 0 changed
            rolled back: receipts/undo-0
            """,
            ""),
        emit(Rendering.TEXT, events));
  }

  @Test
  void bothSolveRefusalsRetainTheirResultInJsonAndOnlyStandaloneShowsItInText() {
    var result = new JsonObject(Map.of("job", new JsonString("route-job")));
    var first = new Finding.Named(Code.SOLVE, Cause.CANCELLED, Place.NONE, "route");
    var second = new Finding.Named(Code.SOLVE, Cause.UNKNOWN_SOLVER, Place.NONE, "road");
    List<Finding> findings = List.of(first, second);
    var standalone = new Event.SolveRefused(findings, Optional.of(result));
    var stale = new Event.StaleSolveRefused(findings, Optional.of(result), List.of());

    String json =
        "{\"event\":\"refused\",\"findings\":["
            + "{\"cause\":\"cancelled\",\"code\":\"AE8026\","
            + "\"message\":\"The solve for route cannot finish: cancelled.\",\"name\":\"route\"},"
            + "{\"cause\":\"unknown_solver\",\"code\":\"AE8026\","
            + "\"message\":\"The solve for road cannot finish: unknown_solver.\",\"name\":\"road\"}],"
            + "\"result\":{\"job\":\"route-job\"}}\n";
    assertEquals(new Output(json + json, ""), emit(Rendering.JSON, List.of(standalone, stale)));

    String text =
        """
        AE8026 cancelled: The solve for route cannot finish: cancelled.
        AE8026 unknown_solver: The solve for road cannot finish: unknown_solver.
        """;
    assertEquals(
        new Output("result: {\"job\":\"route-job\"}\n" + text, ""),
        emit(Rendering.TEXT, List.of(standalone)));
    assertEquals(new Output(text, ""), emit(Rendering.TEXT, List.of(stale)));
  }

  @Test
  void aFailedJobNamesItsResultAndRepeatsItsWholeReasonInText() {
    var subject =
        new JsonObject(
            Map.of(
                "element", new JsonString("bay.lattice_a"),
                "member", new JsonString("guides"),
                "row", new JsonInteger(2),
                "field", new JsonString("width")));
    var box = new JsonObject(Map.of("min", position(-1, 0, 2), "max", position(3, 4, 5)));
    var stop =
        new JsonObject(
            Map.of("box", box, "reason", new JsonString("too narrow"), "subject", subject));
    var result =
        new JsonObject(
            Map.of(
                "job",
                new JsonString("j1"),
                "outcome",
                new JsonString("failed"),
                "report",
                new JsonObject(
                    Map.of(
                        "summary",
                        new JsonString("first line\nsecond\tline\n"),
                        "stops",
                        new JsonArray(List.of(stop))))));
    var finding = new Finding.Named(Code.SOLVE, Cause.SOLVER_FAILED, Place.NONE, "bay.lattice_a");

    assertEquals(
        new Output(
            """
            AE8026 solver_failed: The solve for bay.lattice_a cannot finish: solver_failed.
            failed: bay.lattice_a, job j1, result in .ae-world/jobs/j1/result.json
              first line
              second\\tline
              too narrow at -1 0 2 to 3 4 5, in bay.lattice_a.guides row 2 field width
            """,
            ""),
        emit(
            Rendering.TEXT,
            List.of(
                new Event.StaleSolveRefused(List.of(finding), Optional.of(result), List.of()))));
  }

  @Test
  void aRemovalNamesItsJarsLibrariesElementsAndWhatItLeaves() {
    var done =
        new ComponentsRemoved(
            List.of(
                new ComponentsRemoved.Removed(
                    "sample.chime", new LockedJar(Optional.of("1.2.0"), "sha256:aa")),
                new ComponentsRemoved.Removed(
                    "sample.pulse", new LockedJar(Optional.empty(), "sha256:bb"))),
            List.of(new LibraryChange("sample.chime", "sha256:cc", Optional.empty())),
            List.of("bell", "tower.clock"),
            List.of(".ae-world/components/data/sample.chime", "solution/bay.bell.json"));
    var events = List.<Event>of(new Event.ComponentsGone(done));

    assertEquals(
        new Output(
            """
            removed: sample.chime 1.2.0 sha256:aa
            removed: sample.pulse sha256:bb
            library removed: sample.chime sha256:cc
            blocks stay in the world: bell, tower.clock
            to take them out, roll back the apply that built them before you apply another plan
            left in place: .ae-world/components/data/sample.chime
            left in place: solution/bay.bell.json
            """,
            ""),
        emit(Rendering.TEXT, events));
    assertEquals(
        new Output(
            "{\"event\":\"finished\","
                + "\"left\":[\".ae-world/components/data/sample.chime\",\"solution/bay.bell.json\"],"
                + "\"libraries\":[{\"from\":\"sha256:cc\",\"id\":\"sample.chime\"}],"
                + "\"removed\":[{\"fingerprint\":\"sha256:aa\",\"id\":\"sample.chime\"},"
                + "{\"fingerprint\":\"sha256:bb\",\"id\":\"sample.pulse\"}],"
                + "\"withdrawn\":[\"bell\",\"tower.clock\"]}\n",
            ""),
        emit(Rendering.JSON, events));
  }

  private static JsonArray position(long x, long y, long z) {
    return new JsonArray(List.of(new JsonInteger(x), new JsonInteger(y), new JsonInteger(z)));
  }

  /// The separately captured command streams, including their line endings.
  private record Output(String stdout, String stderr) {}

  @Test
  void aPlanCountsItsFinishedElementsForAPersonAndInTheSecondForm() {
    Finding mistaken = nothingWritten("porch");
    var events = List.<Event>of(planned(List.of(mistaken), 3));

    String text = emit(Rendering.TEXT, events).stdout();
    assertTrue(text.contains("porch"), text);
    assertFalse(text.contains("house"), text);
    assertTrue(text.endsWith("unchanged: 3 elements\nplanned: .ae-world/plans/p-1\n"), text);

    String second = emit(Rendering.JSON, EventForm.SECOND, events).stdout();
    assertTrue(second.contains("\"name\":\"porch\""), second);
    assertFalse(second.contains("house"), second);
    assertTrue(second.contains("\"unchanged\":3"), second);
  }

  @Test
  void theFirstFormKeepsAWarningForEveryFinishedElement() {
    String first = emit(Rendering.JSON, EventForm.FIRST, List.of(planned(List.of(), 2))).stdout();

    assertTrue(first.contains("\"name\":\"house0\""), first);
    assertTrue(first.contains("\"name\":\"house1\""), first);
    assertFalse(first.contains("\"unchanged\""), first);
  }

  @Test
  void aPlanWithoutFinishedElementsSaysSoOnlyToAProgram() {
    var events = List.<Event>of(planned(List.of(), 0));

    assertEquals("planned: .ae-world/plans/p-1\n", emit(Rendering.TEXT, events).stdout());
    assertTrue(emit(Rendering.JSON, EventForm.SECOND, events).stdout().contains("\"unchanged\":0"));
  }

  @Test
  void oneFinishedElementIsCountedInTheSingular() {
    var events = List.<Event>of(planned(List.of(), 1));

    assertEquals(
        "unchanged: 1 element\nplanned: .ae-world/plans/p-1\n",
        emit(Rendering.TEXT, events).stdout());
  }

  private static Finding nothingWritten(String name) {
    return new Finding.Named(Code.PLAN_UNCHANGED, Cause.NOTHING_WRITTEN, Place.NONE, name);
  }

  /// A finished plan with the findings and a number of finished elements, named `house0` and up.
  private static Event.Planned planned(List<Finding> others, int finished) {
    var unchanged = new LinkedHashSet<Finding>();
    for (int i = 0; i < finished; i++) unchanged.add(nothingWritten("house" + i));
    var findings = new ArrayList<Finding>(unchanged);
    findings.addAll(others);
    return new Event.Planned("p-1", ".ae-world/plans/p-1", findings, Optional.empty(), unchanged);
  }

  private static Output emit(Rendering rendering, List<Event> events) {
    return emit(rendering, EventForm.FIRST, events);
  }

  private static Output emit(Rendering rendering, EventForm form, List<Event> events) {
    var stdout = new ByteArrayOutputStream();
    var stderr = new ByteArrayOutputStream();
    try (var out = new PrintStream(stdout, true, StandardCharsets.UTF_8);
        var err = new PrintStream(stderr, true, StandardCharsets.UTF_8)) {
      var sink = new EventSink(rendering, form, InputStream.nullInputStream(), out, err, out);
      events.forEach(sink::emit);
    }
    return new Output(
        stdout.toString(StandardCharsets.UTF_8), stderr.toString(StandardCharsets.UTF_8));
  }
}
