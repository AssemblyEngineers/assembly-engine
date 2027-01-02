package org.assemblyengine.engine.apply;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.OptionalInt;
import java.util.TreeMap;
import java.util.TreeSet;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.plan.compose.PlanCell;
import org.assemblyengine.engine.plan.directory.PlanReading;
import org.assemblyengine.engine.sync.Servers;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Position;
import org.junit.jupiter.api.Test;

/// A confirmation records the level observed, while the role describes the air being adopted.
class RunningWaterConfirmTest {
  private static final Position AT = new Position(0, 0, 0);
  private static final String WATER =
      "{\"block\":\"minecraft:water\",\"properties\":{\"level\":\"%s\"}}";

  @Test
  void confirmationAcceptsTurnedSoilAndReportsAnUnrelatedBlock() throws IOException {
    var role = new PlanCell.Role("channel:dry", "body", false);
    var grass = new Content.Plain("minecraft:grass_block", Map.of("snowy", "false"));
    try (var mod = new ScriptedMod()) {
      mod.on(
          "GET /v1/snapshot",
          RollbackLiveReplies.snapshot("{\"block\":\"minecraft:dirt\",\"properties\":{}}"),
          RollbackLiveReplies.snapshot("{\"block\":\"minecraft:stone\",\"properties\":{}}"));
      var target = new Servers.Server(mod.port(), "sandbox-key", true, List.of());
      var plan = plan(role, grass);
      assertTrue(ConfirmRead.check(plan, target, Map.of()).isEmpty());
      var refusal = ConfirmRead.check(plan, target, Map.of()).getFirst();
      assertEquals(Cause.DIFFERS, refusal.cause());
      assertTrue(refusal.message().contains("At [0, 0, 0] the block is minecraft:stone."));
    }
  }

  @Test
  void rereadsRunningWaterAndRefusesASourceOrAnOrdinaryRole() throws IOException {
    var flow = new PlanCell.Role("channel:flow", "body", false, true);
    var dry = new PlanCell.Role("channel:dry", "body", false);
    try (var mod = new ScriptedMod()) {
      mod.on(
          "GET /v1/snapshot",
          RollbackLiveReplies.snapshot(WATER.formatted("8")),
          RollbackLiveReplies.snapshot(RollbackLiveReplies.AIR),
          RollbackLiveReplies.snapshot(WATER.formatted("0")),
          RollbackLiveReplies.snapshot(WATER.formatted("8")));
      var target = new Servers.Server(mod.port(), "sandbox-key", true, List.of());
      assertTrue(ConfirmRead.check(plan(flow), target, Map.of()).isEmpty());
      assertTrue(ConfirmRead.check(plan(flow), target, Map.of()).isEmpty());
      assertEquals(
          Cause.DIFFERS, ConfirmRead.check(plan(flow), target, Map.of()).getFirst().cause());
      assertEquals(
          Cause.DIFFERS, ConfirmRead.check(plan(dry), target, Map.of()).getFirst().cause());
    }
  }

  /// One adopted cell whose snapshot held running water at level 2.
  private static PlanReading.Request plan(PlanCell.Role role) {
    return plan(role, new Content.Plain("minecraft:water", Map.of("level", "2")));
  }

  private static PlanReading.Request plan(PlanCell.Role role, Content observed) {
    var cells =
        new PlanReading.Cells(
            List.of(),
            List.of(new PlanReading.Confirm(AT, observed, "bed")),
            List.of(),
            Map.of(AT, new PlanCell.Owner("bed", role)),
            Map.of());
    return new PlanReading.Request(
        RollbackReceipts.PLAN,
        "minecraft:overworld",
        new PlanReading.Origin("", ""),
        new PlanReading.Declared(
            new TreeSet<>(List.of("bed")), new TreeMap<>(Map.of(role.name(), role))),
        new PlanReading.PlanMetadata(new TreeMap<>(), List.of(), List.of()),
        OptionalInt.empty(),
        cells,
        List.of(),
        new PlanReading.Releases(List.of(), 0));
  }
}
