package org.assemblyengine.lsp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonBoolean;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.engine.core.EditorResult;
import org.assemblyengine.engine.core.EditorResult.Element;
import org.assemblyengine.engine.core.EditorResult.Source;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.lsp.LspSession.Failure;
import org.assemblyengine.lsp.LspSession.Success;
import org.assemblyengine.lsp.SourcePositions.Encoding;
import org.assemblyengine.lsp.SourcePositions.Position;
import org.assemblyengine.workspace.BoundSnapshot;
import org.assemblyengine.workspace.CompileScheduler.CompileResult;
import org.assemblyengine.workspace.Workspace;
import org.junit.jupiter.api.Test;

/// Tests snapshot selection and element identity in custom requests.
class SnapshotRequestsTest {
  @Test
  void refusesIncompleteRetainedBindingsForMembersAndSettings() {
    var result =
        new EditorResult(
            List.of(),
            Map.of(),
            List.of(),
            Optional.empty(),
            Optional.empty(),
            Optional.empty(),
            new EditorResult.Status(
                new EditorResult.Stored.Unselected(),
                new EditorResult.Stored.Unselected(),
                List.of()));
    var ready = new Workspace.Ready(new CompileResult(result, Map.of(), 0), 1, List.of());
    var metadata = new EditorResult.Metadata(List.of(), Map.of(), List.of());
    for (var snapshot :
        List.of(
            new BoundSnapshot(
                "retained",
                Map.of(),
                Map.of(),
                List.of(),
                Optional.empty(),
                Optional.of(metadata),
                List.of(),
                Optional.empty()),
            new BoundSnapshot(
                "retained",
                Map.of(),
                Map.of(),
                List.of(),
                Optional.of(1),
                Optional.empty(),
                List.of(),
                Optional.empty()))) {
      var view = new Workspace.View(Optional.of(snapshot), ready);
      var failure = new Failure(-32801, "Content modified");
      assertEquals(
          failure,
          SnapshotRequests.settings(
              view, Encoding.UTF32, new QueryParameters.Settings(Optional.empty(), false, true)));
      assertEquals(
          failure,
          SnapshotRequests.members(
              view,
              Encoding.UTF32,
              new QueryParameters.Members("missing", new Position(0, 0), Optional.empty())));
    }

    var at = new Place.Position("road.ae", 1, 1);
    var element =
        new Element("north", "road", "roads", at, at, at, at, Optional.empty(), Optional.empty());
    var kind =
        new EditorResult.Kind(
            "roads",
            "road",
            Map.of("grade", "DATA_FILE"),
            List.of(),
            List.of(),
            Optional.empty(),
            Set.of("grade"),
            Map.of(),
            Map.of(),
            Optional.of(Set.of("grade")));
    var missingFacts =
        new BoundSnapshot(
            "retained",
            Map.of(),
            Map.of("road.ae", new Source("road north {}".getBytes(StandardCharsets.UTF_8))),
            List.of(new BoundSnapshot.Entry(element, Optional.empty())),
            Optional.of(1),
            Optional.of(new EditorResult.Metadata(List.of(kind), Map.of(), List.of())),
            List.of(),
            Optional.empty());
    var query = new QueryParameters.Members("road.ae", new Position(0, 0), Optional.empty());
    assertEquals(
        new Failure(-32801, "Content modified"),
        SnapshotRequests.members(
            new Workspace.View(Optional.of(missingFacts), ready), Encoding.UTF32, query));
  }

  @Test
  void settingsRetainTheBindingNumberAfterALaterFailedCompile() {
    var finding =
        new EditorResult.Diagnostic(
            new org.assemblyengine.engine.core.Finding.Plain(
                org.assemblyengine.engine.core.Code.SYNTAX,
                org.assemblyengine.engine.core.Cause.INVALID_ENCODING,
                Place.NONE),
            org.assemblyengine.engine.core.Finding.Standing.ERROR);
    var result =
        new EditorResult(
            List.of(finding),
            Map.of(),
            List.of(),
            Optional.empty(),
            Optional.empty(),
            Optional.empty(),
            new EditorResult.Status(
                new EditorResult.Stored.Unselected(),
                new EditorResult.Stored.Unselected(),
                List.of()));
    var ready = new Workspace.Ready(new CompileResult(result, Map.of(), 0), 9, List.of());
    var metadata = new EditorResult.Metadata(List.of(), Map.of(), List.of());
    var snapshot =
        new BoundSnapshot(
            "retained",
            Map.of(),
            Map.of(),
            List.of(),
            Optional.of(4),
            Optional.of(metadata),
            List.of(),
            Optional.empty());
    var view = new Workspace.View(Optional.of(snapshot), ready);

    var reply =
        assertInstanceOf(
            Success.class,
            SnapshotRequests.settings(
                view, Encoding.UTF32, new QueryParameters.Settings(Optional.empty(), false, true)));
    var value = (JsonObject) reply.value();
    assertEquals(JsonBoolean.TRUE, value.members().get("stale"));
    assertEquals(new JsonInteger(4), value.members().get("compile"));
    assertFalse(value.members().containsKey("protections"));
    assertEquals(
        new Failure(-32801, "Content modified"),
        SnapshotRequests.settings(
            view, Encoding.UTF32, new QueryParameters.Settings(Optional.of("other"), false, true)));
    assertEquals(
        new Failure(-32801, "Content modified"),
        SnapshotRequests.settings(
            new Workspace.View(Optional.empty(), ready),
            Encoding.UTF32,
            new QueryParameters.Settings(Optional.empty(), false, true)));
    assertEquals(
        new Failure(-32602, "Unknown element"),
        SnapshotRequests.members(
            view,
            Encoding.UTF32,
            new QueryParameters.Members("missing", new Position(0, 0), Optional.empty())));
  }

  @Test
  void handlesMissingSnapshotsAndElementIdentityInTheSelectedEncoding() {
    var result =
        new EditorResult(
            List.of(),
            Map.of(),
            List.of(),
            Optional.empty(),
            Optional.empty(),
            Optional.empty(),
            new EditorResult.Status(
                new EditorResult.Stored.Unselected(),
                new EditorResult.Stored.Unselected(),
                List.of()));
    var ready = new Workspace.Ready(new CompileResult(result, Map.of(), 0), 1, List.of());
    var empty = new Workspace.View(Optional.empty(), ready);
    var emptyResult =
        (JsonObject)
            assertInstanceOf(Success.class, SnapshotRequests.elements(empty, Encoding.UTF16))
                .value();
    assertEquals(new JsonArray(List.of()), emptyResult.members().get("elements"));
    assertEquals(JsonBoolean.TRUE, emptyResult.members().get("stale"));

    var start = new Place.Position("site.ae", 1, 3);
    var element =
        new Element(
            "a",
            "cells",
            "kernel",
            start,
            start,
            start,
            start,
            Optional.empty(),
            Optional.of(List.of()));
    var snapshot =
        new BoundSnapshot(
            "retained",
            Map.of(),
            Map.of("site.ae", new Source("😀 cells".getBytes(StandardCharsets.UTF_8))),
            List.of(new BoundSnapshot.Entry(element, Optional.of(List.of()))));
    var view = new Workspace.View(Optional.of(snapshot), ready);
    var selected = new QueryParameters.ElementCells("site.ae", new Position(0, 3), snapshot.id());
    assertInstanceOf(Success.class, SnapshotRequests.cells(view, Encoding.UTF16, selected));
    assertEquals(
        new Failure(-32602, "Unknown element"),
        SnapshotRequests.cells(view, Encoding.UTF32, selected));
    var missing = new QueryParameters.ElementCells("site.ae", new Position(0, 3), "other");
    assertEquals(
        new Failure(-32801, "Content modified"),
        SnapshotRequests.cells(view, Encoding.UTF16, missing));
  }
}
