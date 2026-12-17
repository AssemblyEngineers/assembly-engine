package org.assemblyengine.engine.apply;

import static org.assemblyengine.engine.apply.ApplyPlans.FLOOR;
import static org.assemblyengine.engine.apply.ApplyPlans.SITE;
import static org.assemblyengine.engine.apply.ApplyReplies.answer;
import static org.assemblyengine.engine.apply.ApplyReplies.id;
import static org.assemblyengine.engine.apply.ApplyReplies.lookupRoute;
import static org.assemblyengine.engine.apply.ApplyReplies.refusal;
import static org.assemblyengine.engine.apply.ApplySnapshots.AIR;
import static org.assemblyengine.engine.apply.ApplySnapshots.STONE;
import static org.assemblyengine.engine.apply.ApplySnapshots.layered;
import static org.assemblyengine.engine.apply.ApplySnapshots.snapshotOf;
import static org.assemblyengine.engine.apply.ApplySnapshots.snapshotRoute;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.assemblyengine.engine.apply.ScriptedMod.Reply;
import org.assemblyengine.engine.command.ApplyMode;
import org.assemblyengine.engine.command.ApplyOutcome;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.sync.protocol.ChunkPos;
import org.assemblyengine.sync.protocol.ChunkStatus;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Progress;
import org.assemblyengine.sync.protocol.RefusalCode;
import org.assemblyengine.sync.protocol.Snapshot;
import org.assemblyengine.sync.protocol.SnapshotChunk;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Pins adoption snapshot validation, confirm-region request order, and receipt dependencies.
class ApplyAdoptionTest {
  @TempDir Path site;

  private String planId;
  private ApplyFiles files;
  private ApplyPlans plans;
  private ApplyServers servers;

  @BeforeEach
  void planTheFloor() throws IOException {
    files = new ApplyFiles(site);
    plans = new ApplyPlans(files);
    servers = new ApplyServers(files);

    planId = plans.plan("minecraft:stone");
  }

  @Test
  void readsTheConfirmCellsFromTheSandboxAfterItsRegistryAndBeforeTheSubmission()
      throws IOException {
    try (var sandbox = new ScriptedMod();
        var live = new ScriptedMod()) {
      planId = plans.planAdoptingFloor();

      servers.agreeing(
          plans.registry,
          sandbox,
          live,
          ApplyReplies.state(planId + ":" + id(1), 1, 202, 0, new Progress.Queued()));
      sandbox
          .on(
              "GET /v1/snapshot",
              answer(
                  snapshotOf(
                      new Snapshot.Area(0, 0, 1, 1), List.of(layered(new ChunkPos(0, 0), STONE)))))
          .on(
              lookupRoute(planId + ":" + id(1)),
              ApplyReplies.state(planId + ":" + id(1), 1, 200, 1, new Progress.Done(1728003)));

      ApplyOutcome outcome = ApplyRequests.apply(site, planId, "sandbox", ApplyMode.APPLY);

      // Once for the one region, to the target only, over the chunk of
      // the confirm cell, after step 5 and before the protection list of step 8 and the receipt;
      // the confirm cell is not written.
      assertEquals(
          new ApplyOutcome.Applied(planId, "r-000000000001", "receipts/r-000000000001", 1),
          assertInstanceOf(ApplyOutcome.Applied.class, outcome));
      assertEquals(
          List.of(
              "GET /v1/info Bearer sandbox-key",
              "GET /v1/registry Bearer sandbox-key",
              snapshotRoute(0, 0, 1, 1),
              "PUT /v1/protections Bearer sandbox-key",
              "POST /v1/transactions Bearer sandbox-key",
              lookupRoute(planId + ":" + id(1)) + " Bearer sandbox-key"),
          sandbox.requests());
      assertEquals(List.of("GET /v1/info Bearer live-key"), live.requests());
    }
  }

  @Test
  void refusesAPlanWhoseConfirmCellDiffersOrIsUnknownNamingItsElementAtThePlan()
      throws IOException {
    var answers =
        Map.of(
            "AE8009 differs",
            layered(new ChunkPos(0, 0), AIR),
            "AE8009 unknown_content",
            new SnapshotChunk.Missing(new ChunkPos(0, 0), ChunkStatus.UNSAFE));
    for (var expected : new TreeMap<>(answers).entrySet()) {
      try (var sandbox = new ScriptedMod();
          var live = new ScriptedMod()) {
        planId = plans.planAdoptingFloor();

        servers.agreeing(
            plans.registry,
            sandbox,
            live,
            ApplyReplies.state(planId + ":" + id(1), 1, 202, 0, new Progress.Queued()));
        sandbox.on(
            "GET /v1/snapshot",
            answer(snapshotOf(new Snapshot.Area(0, 0, 1, 1), List.of(expected.getValue()))));

        ApplyOutcome outcome = ApplyRequests.apply(site, planId, "sandbox", ApplyMode.APPLY);

        assertEquals(List.of(expected.getKey()), refusal(outcome), expected.getKey());
        Finding finding =
            assertInstanceOf(ApplyOutcome.Refused.class, outcome).findings().getFirst();
        assertEquals("floor", ((Finding.Named) finding).name());
        assertEquals(
            new org.assemblyengine.engine.core.Place.WholeFile(".ae/plans/" + planId),
            finding.place());
        assertEquals(
            List.of(
                "GET /v1/info Bearer sandbox-key",
                "GET /v1/registry Bearer sandbox-key",
                snapshotRoute(0, 0, 1, 1)),
            sandbox.requests());
        assertFalse(Files.exists(site.resolve("receipts")));
      }
    }
  }

  @Test
  void refusesAPlanWhoseConfirmCellIsAboveTheHeightTheAnswerGives() throws IOException {
    try (var sandbox = new ScriptedMod();
        var live = new ScriptedMod()) {
      planId = plans.planAdoptingFloor();
      servers.agreeing(
          plans.registry,
          sandbox,
          live,
          ApplyReplies.state(planId + ":" + id(1), 1, 202, 0, new Progress.Queued()));
      // The answer's cells are from y -16 and 16 high, so they stop below the confirm cell at
      // [0, 0, 0], although its chunk is `ok` and all stone.
      var below =
          new SnapshotChunk.Ok(
              new ChunkPos(0, 0), List.of(STONE), List.of(new SnapshotChunk.Run(0, 256 * 16)));
      sandbox.on(
          "GET /v1/snapshot",
          answer(
              new Snapshot(
                  "minecraft:overworld",
                  1728100,
                  -16,
                  16,
                  new Snapshot.Area(0, 0, 1, 1),
                  List.of(below))));

      ApplyOutcome outcome = ApplyRequests.apply(site, planId, "sandbox", ApplyMode.APPLY);

      // The answer gives no content to a cell at or above its `min_y` plus `height`,
      // so the cell is unknown, not the stone of the chunk.
      assertEquals(List.of("AE8009 unknown_content"), refusal(outcome));
      assertEquals(
          "floor",
          ((Finding.Named)
                  assertInstanceOf(ApplyOutcome.Refused.class, outcome).findings().getFirst())
              .name());
      assertFalse(Files.exists(site.resolve("receipts")));
    }
  }

  @Test
  void refusesWhenTheSandboxRefusesTheSnapshotOrAnswersWithAnotherBoxDimensionOrBody()
      throws IOException {
    var otherBox =
        snapshotOf(
            new Snapshot.Area(0, 0, 2, 1),
            List.of(layered(new ChunkPos(0, 0), STONE), layered(new ChunkPos(1, 0), STONE)));
    var otherDimension =
        new Snapshot(
            "minecraft:the_nether",
            1728100,
            0,
            16,
            new Snapshot.Area(0, 0, 1, 1),
            List.of(layered(new ChunkPos(0, 0), STONE)));
    var answers =
        List.of(
            Map.entry(
                "AE6001 fault", refusal(500, RefusalCode.FAULT, "The chunk could not be read.")),
            Map.entry(
                "AE6001 unknown_dimension",
                refusal(422, RefusalCode.UNKNOWN_DIMENSION, "No dimension has this id.")),
            Map.entry("AE6005 invalid_members", new Reply(200, "{}")),
            Map.entry("AE6005 invalid_members", answer(otherBox)),
            Map.entry("AE6005 invalid_members", answer(otherDimension)),
            Map.entry(
                "AE6005 unexpected_status",
                refusal(404, RefusalCode.TRANSACTION_UNKNOWN, "No transaction has this id.")));
    for (var expected : answers) {
      try (var sandbox = new ScriptedMod();
          var live = new ScriptedMod()) {
        planId = plans.planAdoptingFloor();

        servers.agreeing(
            plans.registry,
            sandbox,
            live,
            ApplyReplies.state(planId + ":" + id(1), 1, 202, 0, new Progress.Queued()));
        sandbox.on("GET /v1/snapshot", expected.getValue());

        assertEquals(
            List.of(expected.getKey()),
            refusal(ApplyRequests.apply(site, planId, "sandbox", ApplyMode.APPLY)),
            expected.getKey());

        assertEquals(3, sandbox.requests().size(), expected.getKey());
        assertFalse(Files.exists(site.resolve("receipts")));
      }
    }
  }

  @Test
  void refusesAPlanThatOnlyConfirmsAsEmptyBeforeAnyRequest() throws IOException {
    try (var sandbox = new ScriptedMod();
        var live = new ScriptedMod()) {
      servers.servers(sandbox, true, live, false, plans.registry);
      files.write("floor.ae", FLOOR.replace("BLOCK\"", "minecraft:stone\"\n  adopt = in_place"));
      planId = plans.publish("minecraft:stone");

      var plan = files.readPlan(planId);

      assertEquals(2, plan.cells().confirms().size());

      // No unit, so no request and no receipt.
      assertEquals(
          List.of("AE5002 empty"),
          refusal(ApplyRequests.apply(site, planId, "sandbox", ApplyMode.APPLY)));

      assertEquals(List.of(), sandbox.requests());
      assertEquals(List.of(), live.requests());
      assertFalse(Files.exists(site.resolve("receipts")));
    }
  }

  @Test
  void sendsNoSnapshotRequestForAnAdoptingPlanTheRegistryRefuses() throws IOException {
    try (var sandbox = new ScriptedMod();
        var live = new ScriptedMod()) {
      planId = plans.planAdoptingFloor();

      // `applyAgainst` checks that only the info and the registry were asked for.
      assertEquals(
          List.of("AE8004 unlisted_block"),
          refusal(
              servers.applyAgainst(
                  plans.registry, planId, sandbox, live, plans.without("minecraft:stone"))));
    }
  }

  @Test
  void refusesAPlanWhoseBlockOnlyAConfirmCellNamesTheSandboxDoesNotRegister() throws IOException {
    try (var sandbox = new ScriptedMod();
        var live = new ScriptedMod()) {
      // The floor adopts the stone at [0, 0, 0] and [1, 0, 0], and the wall clears the chest at
      // [0, 1, 0], so stone is the `from` of the confirm cells and no unit names it.
      files.write("floor.ae", FLOOR.replace("BLOCK\"", "minecraft:stone\"\n  adopt = in_place"));
      files.write(
          "wall.ae",
          FLOOR
              .replace("floor", "wall")
              .replace("BLOCK", "minecraft:air")
              .replace("[0, 0, 0]", "[0, 1, 0]")
              .replace("[1, 0, 0]", "[0, 1, 0]"));

      var chunk =
          new SnapshotChunk.Ok(
              new ChunkPos(0, 0),
              List.of(STONE, AIR, new Content.Plain("minecraft:chest", Map.of())),
              List.of(
                  new SnapshotChunk.Run(0, 2),
                  new SnapshotChunk.Run(1, 254),
                  new SnapshotChunk.Run(2, 1),
                  new SnapshotChunk.Run(1, 256 * 15 - 1)));
      planId = plans.publish(snapshotOf(new Snapshot.Area(0, 0, 1, 1), List.of(chunk)));

      var plan = files.readPlan(planId);

      assertEquals(2, plan.cells().confirms().size());
      assertFalse(
          plan.cells().units().stream()
              .flatMap(List::stream)
              .anyMatch(cell ->
                  cell.expect().block().equals("minecraft:stone")
                      || cell.write().block().equals("minecraft:stone")));

      ApplyOutcome outcome =
          servers.applyAgainst(
              plans.registry, planId, sandbox, live, plans.without("minecraft:stone"));

      // For a block that only a confirm cell's `from` names.
      assertEquals(List.of("AE8004 unlisted_block"), refusal(outcome));
      assertEquals(
          List.of("minecraft:stone"),
          assertInstanceOf(ApplyOutcome.Refused.class, outcome).findings().stream()
              .map(finding -> ((Finding.Named) finding).name())
              .toList());
    }
  }

  // Plans a floor at y 1 and two adopting elements over stone at y 0: `east` at [16, 0, 0] in
  // chunk [1, 0] and `south` at [0, 0, 16] in chunk [0, 1]. Ordered by cx and then cz the chunks
  // are [0, 1] and [1, 0]; ordered by cz and then cx they would be the other way round.
  private String planInTwoChunksOffTheDiagonal() throws IOException {
    files.write("site.ae", SITE.replace("max = [15, 15, 15]", "max = [31, 15, 31]"));
    files.write(
        "floor.ae",
        FLOOR
            .replace("BLOCK", "minecraft:stone")
            .replace("[0, 0, 0]", "[0, 1, 0]")
            .replace("[1, 0, 0]", "[1, 1, 0]"));
    String adopting =
        """
        cells NAME {
          box = {
            min = AT
            max = AT
          }
          block = "minecraft:stone"
          adopt = in_place
        }
        """;
    files.write("east.ae", adopting.replace("NAME", "east").replace("AT", "[16, 0, 0]"));
    files.write("south.ae", adopting.replace("NAME", "south").replace("AT", "[0, 0, 16]"));

    var chunks = new ArrayList<SnapshotChunk>();
    for (int cz = 0; cz <= 1; cz++) {
      for (int cx = 0; cx <= 1; cx++) {
        chunks.add(layered(new ChunkPos(cx, cz), STONE));
      }
    }
    return plans.publish(snapshotOf(new Snapshot.Area(0, 0, 2, 2), chunks));
  }

  @Test
  void keepsTheChunksOfTheConfirmCellsInTheReceiptAscendingByCxThenCz() throws IOException {
    try (var sandbox = new ScriptedMod();
        var live = new ScriptedMod()) {
      planId = planInTwoChunksOffTheDiagonal();

      servers.agreeing(
          plans.registry,
          sandbox,
          live,
          ApplyReplies.state(planId + ":" + id(1), 2, 202, 2, new Progress.Done(1728003)));
      var chunks = new ArrayList<SnapshotChunk>();
      for (int cz = 0; cz <= 1; cz++) {
        for (int cx = 0; cx <= 1; cx++) {
          chunks.add(layered(new ChunkPos(cx, cz), STONE));
        }
      }
      sandbox.on("GET /v1/snapshot", answer(snapshotOf(new Snapshot.Area(0, 0, 2, 2), chunks)));

      assertInstanceOf(
          ApplyOutcome.Applied.class,
          ApplyRequests.apply(site, planId, "sandbox", ApplyMode.APPLY));

      // Each chunk once, ascending by `cx` and then `cz`.
      assertTrue(files.receipt("r-000000000001").startsWith("{\"confirm_chunks\":[[0,1],[1,0]],"));
      // None of the plan's blocks has a support, so the receipt has no `supports`.
      assertFalse(files.receipt("r-000000000001").contains("supports"));
    }
  }

  @Test
  void keepsTheSupportsOfThePlansBlocksOutsideItsRequestInTheReceipt() throws IOException {
    // Short grass on the floor's first cell and on the cell past its end, where there is air.
    files.write(
        "grass.ae",
        """
        cells grass {
          box = {
            min = [1, 1, 0]
            max = [2, 1, 0]
          }
          block = "minecraft:grass"
        }
        """);
    planId = plans.publish();

    try (var sandbox = new ScriptedMod();
        var live = new ScriptedMod()) {
      servers.agreeing(
          plans.registry,
          sandbox,
          live,
          ApplyReplies.state(planId + ":" + id(1), 4, 202, 4, new Progress.Done(1728003)));

      assertInstanceOf(
          ApplyOutcome.Applied.class,
          ApplyRequests.apply(site, planId, "sandbox", ApplyMode.APPLY));

      // The floor's cell under the first block is in the request, so only the cell
      // under the second is a support.
      assertTrue(
          files.receipt("r-000000000001").endsWith(",\"state\":\"done\",\"supports\":[[2,0,0]]}"),
          files.receipt("r-000000000001"));
    }
  }

  // Plans three adopting elements in three regions, each over stone at y 0 except the cells at
  // y 1 that `wall` writes: `north` at [0, 0, -16] in region [0, -1], `footing` at [0, 0, 0] in
  // region [0, 0] and `east` from [512, 0, 0] to [512, 0, 16] in region [1, 0].
  private String planInThreeRegions() throws IOException {
    files.write(
        "site.ae",
        SITE.replace("min = [0, 0, 0]", "min = [0, 0, -16]")
            .replace("max = [15, 15, 15]", "max = [527, 15, 31]"));
    Files.delete(site.resolve("floor.ae"));
    String adopting =
        """
        cells NAME {
          box = {
            min = MIN
            max = MAX
          }
          block = "minecraft:stone"
          adopt = in_place
        }
        """;
    files.write(
        "north.ae",
        adopting
            .replace("NAME", "north")
            .replace("MIN", "[0, 0, -16]")
            .replace("MAX", "[0, 0, -16]"));
    files.write(
        "footing.ae",
        adopting
            .replace("NAME", "footing")
            .replace("MIN", "[0, 0, 0]")
            .replace("MAX", "[0, 0, 0]"));
    files.write(
        "east.ae",
        adopting
            .replace("NAME", "east")
            .replace("MIN", "[512, 0, 0]")
            .replace("MAX", "[512, 0, 16]"));
    files.write(
        "wall.ae",
        FLOOR
            .replace("floor", "wall")
            .replace("BLOCK", "minecraft:stone")
            .replace("[0, 0, 0]", "[0, 1, 0]")
            .replace("[1, 0, 0]", "[0, 1, 0]"));

    var chunks = new ArrayList<SnapshotChunk>();
    for (int cz = -1; cz <= 1; cz++) {
      for (int cx = 0; cx <= 32; cx++) {
        chunks.add(layered(new ChunkPos(cx, cz), STONE));
      }
    }
    return plans.publish(snapshotOf(new Snapshot.Area(0, -1, 33, 3), chunks));
  }

  @Test
  void readsEachRegionOnceByZThenXAndNamesEachElementAndCauseInCodePointOrder() throws IOException {
    try (var sandbox = new ScriptedMod();
        var live = new ScriptedMod()) {
      planId = planInThreeRegions();

      servers.agreeing(
          plans.registry,
          sandbox,
          live,
          ApplyReplies.state(planId + ":" + id(1), 1, 202, 0, new Progress.Queued()));
      sandbox.on(
          "GET /v1/snapshot",
          answer(
              snapshotOf(
                  new Snapshot.Area(0, -1, 1, 1), List.of(layered(new ChunkPos(0, -1), STONE)))),
          answer(
              snapshotOf(new Snapshot.Area(0, 0, 1, 1), List.of(layered(new ChunkPos(0, 0), AIR)))),
          answer(
              snapshotOf(
                  new Snapshot.Area(32, 0, 1, 2),
                  List.of(
                      layered(new ChunkPos(32, 0), AIR),
                      new SnapshotChunk.Missing(new ChunkPos(32, 1), ChunkStatus.UNGENERATED)))));

      ApplyOutcome outcome = ApplyRequests.apply(site, planId, "sandbox", ApplyMode.APPLY);

      // `east` both differs and is unknown, `footing`
      // differs, and `north` holds its `from`.
      assertEquals(
          List.of("AE8009 differs", "AE8009 unknown_content", "AE8009 differs"), refusal(outcome));
      assertEquals(
          List.of("east", "east", "footing"),
          assertInstanceOf(ApplyOutcome.Refused.class, outcome).findings().stream()
              .map(finding -> ((Finding.Named) finding).name())
              .toList());
      assertEquals(
          List.of(
              "GET /v1/info Bearer sandbox-key",
              "GET /v1/registry Bearer sandbox-key",
              snapshotRoute(0, -1, 1, 1),
              snapshotRoute(0, 0, 1, 1),
              snapshotRoute(32, 0, 1, 2)),
          sandbox.requests());
      assertFalse(Files.exists(site.resolve("receipts")));
    }
  }

  @Test
  void sendsNoFurtherSnapshotRequestAfterAnAnswerItCannotUse() throws IOException {
    try (var sandbox = new ScriptedMod();
        var live = new ScriptedMod()) {
      planId = planInThreeRegions();

      servers.agreeing(
          plans.registry,
          sandbox,
          live,
          ApplyReplies.state(planId + ":" + id(1), 1, 202, 0, new Progress.Queued()));
      sandbox.on(
          "GET /v1/snapshot",
          answer(
              snapshotOf(
                  new Snapshot.Area(0, -1, 1, 1), List.of(layered(new ChunkPos(0, -1), AIR)))),
          refusal(500, RefusalCode.FAULT, "The chunk could not be read."));

      // The second answer refuses the plan alone, though `north` differs, and the
      // third region is not read.
      assertEquals(
          List.of("AE6001 fault"),
          refusal(ApplyRequests.apply(site, planId, "sandbox", ApplyMode.APPLY)));

      assertEquals(
          List.of(
              "GET /v1/info Bearer sandbox-key",
              "GET /v1/registry Bearer sandbox-key",
              snapshotRoute(0, -1, 1, 1),
              snapshotRoute(0, 0, 1, 1)),
          sandbox.requests());
      assertFalse(Files.exists(site.resolve("receipts")));
    }
  }
}
