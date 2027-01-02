package org.assemblyengine.engine.plan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.function.Function;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.engine.ownership.ElementWrites;
import org.assemblyengine.engine.plan.compose.ConfirmCell;
import org.assemblyengine.engine.plan.compose.PlanCell;
import org.assemblyengine.engine.plan.compose.WriteCell;
import org.assemblyengine.engine.plan.directory.PlanPaths;
import org.assemblyengine.engine.schema.PositionJson;
import org.assemblyengine.engine.solve.WholeOwnership;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Mask;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Whole-element answers use the same history and masks as individual ownership questions.
class WholeOwnershipTest {
  private static final String DIMENSION = OriginalSite.DIMENSION;
  private static final String TARGET = "target";
  private static final Position FIRST = new Position(32, 64, 0);
  private static final Position SECOND = new Position(0, 65, 0);
  @TempDir Path root;

  private ElementWrites store(Function<Position, Optional<Content>> snapshot) {
    return new ElementWrites(
        root,
        ElementWrites.Reads.of(root),
        DIMENSION,
        snapshot,
        Set.of(TARGET, "other"),
        _ -> true);
  }

  private static WriteCell write(Position at, String name) {
    return PlanData.write(at, PlanData.AIR, PlanData.STONE, name);
  }

  @Test
  void ordersTheWholeAnswerAcrossChunksAndRefusesPartialCaptures() throws IOException {
    var site = new OriginalSite(root);
    var plan =
        site.plan(
            DIMENSION,
            List.of(write(SECOND, TARGET), write(FIRST, TARGET)),
            List.of(),
            List.of(),
            0);
    site.apply(plan.request(OptionalInt.empty()).orElseThrow(), Map.of(), 2);
    var full = store(_ -> Optional.of(PlanData.STONE));
    var answer = full.whole(TARGET);
    assertEquals(List.of(FIRST, SECOND), answer.positions());
    assertEquals(Set.of(FIRST, SECOND), full.writers(answer.positions()).orElseThrow().keySet());
    assertThrows(UnsupportedOperationException.class, () -> answer.positions().clear());
    var state =
        new JsonArray(List.of(new JsonString(PlanData.STONE.block()), new JsonObject(Map.of())));
    var rows =
        new JsonArray(
            List.of(
                new JsonArray(List.of(PositionJson.write(FIRST), state)),
                new JsonArray(List.of(PositionJson.write(SECOND), state))));
    assertEquals(
        new WholeOwnership.Complete(TARGET, DIMENSION, 2, Fingerprint.of(rows), 1), answer.saved());
    var partial = store(at -> at.equals(FIRST) ? Optional.of(PlanData.STONE) : Optional.empty());
    var missing = partial.whole(TARGET);
    assertTrue(missing.positions().isEmpty());
    assertEquals(
        new WholeOwnership.Unavailable(
            TARGET,
            Optional.of(DIMENSION),
            WholeOwnership.Reason.OUTSIDE_CAPTURE,
            Optional.of(SECOND)),
        missing.saved());
    assertFalse(partial.matchesWhole(TARGET, answer.saved(), () -> ""));
    assertFalse(full.matchesWhole(TARGET, missing.saved(), () -> ""));
    assertTrue(partial.matchesWhole(TARGET, missing.saved(), () -> ""));
  }

  @Test
  void aCarriedWriteNeedsItsReleasePlanEvenWithAnotherProvedWrite() throws IOException {
    var site = new OriginalSite(root);
    var share =
        new WriteCell(
            FIRST, PlanData.AIR, PlanData.STONE, write(FIRST, TARGET).owner(), List.of("other"));
    var plan = site.plan(DIMENSION, List.of(share, write(SECOND, TARGET)), List.of(), List.of(), 0);
    site.apply(plan.request(OptionalInt.empty()).orElseThrow(), Map.of(), 2);
    var release = site.plan(DIMENSION, List.of(), List.of(), List.of("other"), 0);
    site.apply(release.request(OptionalInt.empty()).orElseThrow(), Map.of(), 0);
    var full = store(_ -> Optional.of(PlanData.STONE));
    var complete = full.whole(TARGET);
    assertEquals(List.of(FIRST, SECOND), complete.positions());
    var manifest = root.resolve(PlanPaths.directory(release.planId())).resolve(PlanPaths.MANIFEST);
    var bytes = Files.readAllBytes(manifest);
    Files.delete(manifest);
    var missing = store(_ -> Optional.of(PlanData.STONE)).whole(TARGET);
    assertEquals(List.of(), missing.positions());
    assertEquals(
        new WholeOwnership.Unavailable(
            TARGET, Optional.of(DIMENSION), WholeOwnership.Reason.EVIDENCE, Optional.of(FIRST)),
        missing.saved());
    Files.writeString(manifest, "broken");
    var damaged = store(_ -> Optional.of(PlanData.STONE));
    assertEquals(missing, damaged.whole(TARGET));
    assertFalse(damaged.matchesWhole(TARGET, complete.saved(), () -> ""));
    Files.write(manifest, bytes);
    assertFalse(
        store(_ -> Optional.of(PlanData.STONE)).matchesWhole(TARGET, missing.saved(), () -> ""));
  }

  @Test
  void adoptionAndCoOwnershipDoNotGiveWrites() throws IOException {
    var site = new OriginalSite(root);
    var adopted =
        new ConfirmCell(FIRST, PlanData.STONE, new PlanCell.Owner(TARGET, PlanCell.Role.BASE));
    var shared =
        new WriteCell(
            SECOND, PlanData.AIR, PlanData.STONE, write(SECOND, "other").owner(), List.of(TARGET));
    var plan = site.plan(DIMENSION, List.of(shared), List.of(adopted), List.of(), 0);
    site.apply(plan.request(OptionalInt.empty()).orElseThrow(), Map.of(), 1);
    var full = store(_ -> Optional.of(PlanData.STONE));
    var answer = full.whole(TARGET);
    assertEquals(List.of(), answer.positions());
    assertEquals(0, assertInstanceOf(WholeOwnership.Complete.class, answer.saved()).count());
    assertEquals(List.of(SECOND), full.whole("other").positions());
  }

  @Test
  void aCoOwnerAtTheBoundaryCannotExcuseALaterPrimaryWrite() throws IOException {
    var site = new OriginalSite(root);
    var shared =
        new WriteCell(
            FIRST, PlanData.AIR, PlanData.STONE, write(FIRST, "other").owner(), List.of(TARGET));
    var first = site.plan(DIMENSION, List.of(shared), List.of(), List.of(), 0);
    site.apply(first.request(OptionalInt.empty()).orElseThrow(), Map.of(), 1);
    var saved = store(_ -> Optional.of(PlanData.STONE)).whole(TARGET);
    assertEquals(List.of(), saved.positions());

    var replacement = PlanData.write(FIRST, PlanData.STONE, PlanData.DIRT, TARGET);
    var next = site.plan(DIMENSION, List.of(replacement), List.of(), List.of(), 0);
    site.apply(next.request(OptionalInt.empty()).orElseThrow(), Map.of(), 1);
    var later = store(_ -> Optional.of(PlanData.DIRT));
    assertEquals(List.of(FIRST), later.whole(TARGET).positions());
    assertFalse(later.matchesWhole(TARGET, saved.saved(), () -> next.origin().model()));
  }

  @Test
  void rollbackOfAnAdoptionCannotEraseTheShareAtTheBoundary() throws IOException {
    var site = new OriginalSite(root);
    var empty = store(_ -> Optional.of(PlanData.STONE)).whole(TARGET);
    var adopted =
        new ConfirmCell(FIRST, PlanData.STONE, new PlanCell.Owner(TARGET, PlanCell.Role.BASE));
    var first = site.plan(DIMENSION, List.of(), List.of(adopted), List.of(), 0);
    site.apply(first.request(OptionalInt.empty()).orElseThrow(), Map.of(), 0);
    var saved = store(_ -> Optional.of(PlanData.STONE)).whole(TARGET);
    assertEquals(List.of(), saved.positions());
    assertEquals(1, assertInstanceOf(WholeOwnership.Complete.class, saved.saved()).through());

    site.undo(1, List.of());
    var replacement = PlanData.write(FIRST, PlanData.STONE, PlanData.DIRT, TARGET);
    var next = site.plan(DIMENSION, List.of(replacement), List.of(), List.of(), 0);
    site.apply(next.request(OptionalInt.empty()).orElseThrow(), Map.of(), 1);
    var later = store(_ -> Optional.of(PlanData.DIRT));
    assertEquals(List.of(FIRST), later.whole(TARGET).positions());
    assertFalse(later.matchesWhole(TARGET, saved.saved(), () -> next.origin().model()));
    assertTrue(later.matchesWhole(TARGET, empty.saved(), () -> next.origin().model()));
  }

  @Test
  void aMaskedChangeKeepsThePositionButChangesItsObservedState() throws IOException {
    var site = new OriginalSite(root);
    var log = new Content.Plain("minecraft:oak_log", Map.of("axis", "x"));
    var changed = new Content.Plain(log.block(), Map.of("axis", "z"));
    var write = PlanData.write(FIRST, PlanData.AIR, log, TARGET);
    var plan = site.plan(DIMENSION, List.of(write), List.of(), List.of(), 0);
    site.apply(
        plan.request(OptionalInt.empty()).orElseThrow(),
        Map.of(log.block(), new Mask(List.of("axis"), List.of(), List.of())),
        1);
    var saved = store(_ -> Optional.of(log)).whole(TARGET);
    var later = store(_ -> Optional.of(changed));
    assertEquals(List.of(FIRST), saved.positions());
    assertEquals(saved.positions(), later.whole(TARGET).positions());
    assertFalse(later.matchesWhole(TARGET, saved.saved(), () -> ""));
    assertEquals(List.of(), store(_ -> Optional.of(PlanData.STONE)).whole(TARGET).positions());
  }

  @Test
  void rejectsMalformedObservations() {
    var answer = WholeOwnership.withoutSnapshot(TARGET).saved();
    assertEquals(answer, WholeOwnership.read(answer.json()));
    var fields = new LinkedHashMap<>(answer.json().members());
    fields.put("cell", PositionJson.write(FIRST));
    assertThrows(IllegalArgumentException.class, () -> WholeOwnership.read(new JsonObject(fields)));
    fields.put("reason", new JsonString("OUTSIDE_CAPTURE"));
    assertThrows(IllegalArgumentException.class, () -> WholeOwnership.read(new JsonObject(fields)));
    fields.put("dimension", new JsonString(DIMENSION));
    fields.put("count", new JsonInteger(0));
    assertThrows(IllegalArgumentException.class, () -> WholeOwnership.read(new JsonObject(fields)));
  }
}
