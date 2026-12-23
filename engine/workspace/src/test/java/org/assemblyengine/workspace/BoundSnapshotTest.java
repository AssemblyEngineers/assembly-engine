package org.assemblyengine.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.editor.DesignCells;
import org.assemblyengine.engine.editor.DesignRecipe;
import org.assemblyengine.engine.editor.EditorResult.BlockStates;
import org.assemblyengine.engine.editor.EditorResult.Bound;
import org.assemblyengine.engine.editor.EditorResult.Cell;
import org.assemblyengine.engine.editor.EditorResult.Element;
import org.assemblyengine.engine.editor.EditorResult.Input;
import org.assemblyengine.engine.editor.EditorResult.Metadata;
import org.assemblyengine.engine.editor.EditorResult.Role;
import org.assemblyengine.engine.editor.EditorResult.Source;
import org.assemblyengine.engine.editor.LazyDesign;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.Test;

/// Tests the immutable binding checkpoint and its distinction between empty and refused lowering.
class BoundSnapshotTest {
  private static final int CHANGED_SITE_VERSION = 9;

  @Test
  void captureAvailabilityAndNumbering() {
    DesignRecipe recipe =
        new DesignRecipe() {
          @Override
          public DesignCells get() {
            return DesignCells.NONE;
          }

          @Override
          public Map<Position, BlockState> endless(Map<Position, BlockState> section) {
            return section;
          }
        };
    var lazy = recipe.design();
    var ready = new Bound(List.of(), List.of(), Optional.of(lazy));
    var unknown = new Bound(List.of(), List.of(), Optional.of(LazyDesign.of(DesignCells.NONE)));
    var unlowered = new Bound(List.of(), List.of());
    var metadata = new Metadata(List.of(), Map.of(), List.of(), List.of());

    for (var captured :
        List.of(
            BoundSnapshot.capture(ready, Map.of(), Map.of()),
            BoundSnapshot.capture(ready, Map.of(), Map.of(), metadata))) {
      assertEquals(new BoundSnapshot.Ready(recipe), captured.availability());
      assertEquals(captured.availability(), captured.numbered(7).availability());
    }
    assertFalse(lazy.isWorkedOut());
    assertEquals(
        new BoundSnapshot.Unknown(),
        BoundSnapshot.capture(unknown, Map.of(), Map.of()).availability());
    assertEquals(
        new BoundSnapshot.Unknown(),
        BoundSnapshot.capture(unknown, Map.of(), Map.of(), metadata).numbered(7).availability());
    assertEquals(
        new BoundSnapshot.Unlowered(),
        BoundSnapshot.capture(unlowered, Map.of(), Map.of(), metadata).availability());
    assertEquals(
        new BoundSnapshot.Unlowered(),
        BoundSnapshot.capture(unlowered, Map.of(), Map.of()).numbered(7).availability());
    assertEquals(
        new BoundSnapshot.Unknown(),
        new BoundSnapshot("id", Map.of(), Map.of(), List.of()).availability());
  }

  @Test
  void theCellsKindHasFourMembersAndTheStatesSurviveCapture() {
    var states =
        new BlockStates(Map.of("minecraft:grass_block", Map.of("snowy", List.of("true", "false"))));
    var metadata = new Metadata(List.of(), Map.of(), List.of(), List.of(), states);

    var captured =
        BoundSnapshot.capture(new Bound(List.of(), List.of()), Map.of(), Map.of(), metadata)
            .metadata()
            .orElseThrow();

    var cells = captured.kinds().getLast();
    assertEquals(
        List.of("box", "block", "adopt", "properties"), List.copyOf(cells.members().keySet()));
    assertEquals("PROPERTIES", cells.members().get("properties"));
    assertEquals(java.util.Set.of("adopt", "properties"), cells.optional());
    assertEquals(states, captured.blockStates());
  }

  @Test
  void capturesVersionsAndRunsIndependentlyOfLaterInputs() {
    var start = new Place.Position("site.ae", 1, 1);
    var cells = new ArrayList<Cell>();
    cells.add(new Cell(1, 2, 3, Role.CLEAR, Optional.of("minecraft:air")));
    var element = element(start, cells);
    var versions = new LinkedHashMap<String, Integer>();
    versions.put("site.ae", 4);

    var snapshot =
        BoundSnapshot.capture(new Bound(List.of(), List.of(element)), versions, Map.of());
    versions.put("site.ae", 5);
    cells.clear();

    assertEquals(Map.of("site.ae", 4), snapshot.versions());
    assertEquals(1, snapshot.find(start).orElseThrow().runs().orElseThrow().size());
    assertTrue(snapshot.find(new Place.Position("other.ae", 1, 1)).isEmpty());
  }

  @Test
  void retainsEmptyLoweringAndRefusalAsDifferentStates() {
    var empty = new Place.Position("site.ae", 1, 1);
    var refused = new Place.Position("site.ae", 2, 1);
    var refusedElement =
        new Element(
            "name",
            "cells",
            "kernel",
            refused,
            refused,
            refused,
            refused,
            Optional.empty(),
            Optional.empty());
    var bound = new Bound(List.of(), List.of(element(empty, List.of()), refusedElement));

    var snapshot = BoundSnapshot.capture(bound, Map.of(), Map.of());

    assertEquals(List.of(), snapshot.find(empty).orElseThrow().runs().orElseThrow());
    assertFalse(snapshot.find(refused).orElseThrow().runs().isPresent());
  }

  @Test
  void identityChecksEffectiveUnsavedBytesIndependentlyOfDiskAndId() {
    byte[] effective = "unsaved".getBytes(StandardCharsets.UTF_8);
    byte[] disk = "old disk".getBytes(StandardCharsets.UTF_8);
    var inputs =
        List.of(
            new Input("design", "site.ae", Optional.of(Fingerprint.of(effective).digits())),
            new Input("disk", "site.ae", Optional.of(Fingerprint.of(disk).digits())));
    var versions = Map.of("site.ae", CHANGED_SITE_VERSION);
    var source = Map.of("site.ae", new Source(effective));
    var snapshot = BoundSnapshot.capture(new Bound(inputs, List.of()), versions, source);

    assertTrue(snapshot.hasCapturedIdentity());
    assertFalse(
        new BoundSnapshot(
                "wrong",
                versions,
                source,
                List.of(),
                Optional.empty(),
                Optional.empty(),
                List.of(),
                Optional.of(inputs))
            .hasCapturedIdentity());
    assertFalse(
        new BoundSnapshot(
                snapshot.id(),
                versions,
                Map.of("site.ae", new Source(disk)),
                List.of(),
                Optional.empty(),
                Optional.empty(),
                List.of(),
                Optional.of(inputs))
            .hasCapturedIdentity());
    assertFalse(
        new BoundSnapshot(snapshot.id(), versions, source, List.of()).hasCapturedIdentity());
  }

  private static Element element(Place.Position start, List<Cell> cells) {
    return new Element(
        "name",
        "cells",
        "kernel",
        start,
        start,
        start,
        start,
        Optional.empty(),
        Optional.of(cells));
  }
}
