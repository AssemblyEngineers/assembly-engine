package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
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

  /// The separately captured command streams, including their line endings.
  private record Output(String stdout, String stderr) {}

  private static Output emit(Rendering rendering, List<Event> events) {
    var stdout = new ByteArrayOutputStream();
    var stderr = new ByteArrayOutputStream();
    try (var out = new PrintStream(stdout, true, StandardCharsets.UTF_8);
        var err = new PrintStream(stderr, true, StandardCharsets.UTF_8)) {
      var sink = new EventSink(rendering, InputStream.nullInputStream(), out, err);
      events.forEach(sink::emit);
    }
    return new Output(
        stdout.toString(StandardCharsets.UTF_8), stderr.toString(StandardCharsets.UTF_8));
  }
}
