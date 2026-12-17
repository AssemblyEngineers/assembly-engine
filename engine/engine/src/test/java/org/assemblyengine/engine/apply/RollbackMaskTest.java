package org.assemblyengine.engine.apply;

import static org.assemblyengine.engine.apply.RollbackReceipts.PLAN;
import static org.assemblyengine.engine.apply.RollbackReplies.info;
import static org.assemblyengine.engine.apply.RollbackReplies.keyOf;
import static org.assemblyengine.engine.apply.RollbackReplies.refusal;
import static org.assemblyengine.engine.apply.RollbackReplies.reply;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import org.assemblyengine.engine.apply.RollbackSite.Sandbox;
import org.assemblyengine.engine.command.RollbackOutcome;
import org.assemblyengine.engine.receipt.ReceiptStore;
import org.assemblyengine.engine.receipt.StoredReceipt;
import org.assemblyengine.sync.protocol.Cell;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Mask;
import org.assemblyengine.sync.protocol.Parsed;
import org.assemblyengine.sync.protocol.Position;
import org.assemblyengine.sync.protocol.Progress;
import org.assemblyengine.sync.protocol.TransactionRequest;
import org.assemblyengine.sync.protocol.TransactionState;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Pins rollback masks and wall resettling against a scripted sync mod.
class RollbackMaskTest {
  @TempDir Path site;
  private RollbackReceipts receiptFiles;
  private RollbackSite siteFiles;

  @BeforeEach
  void fixtures() {
    receiptFiles = new RollbackReceipts(site);
    siteFiles = new RollbackSite(site);
  }

  private static final String WALL = "minecraft:cobblestone_wall";
  private static final String TORCH = "minecraft:torch";
  // The masks of the vanilla pack for a wall, which leave its post out, and for a torch.
  private static final Mask WALL_MASK =
      new Mask(List.of("east", "north", "south", "west"), List.of(), List.of());
  private static final Mask WALL_AND_POST_MASK =
      new Mask(List.of("east", "north", "south", "west", "up"), List.of(), List.of());
  private static final Mask TORCH_MASK = new Mask(List.of(), List.of(), List.of());
  // A lock of a component the site holds no file of, which the block pack read refuses.
  private static final String MISSING_LOCK =
      "{\"components\":{\"fixture.walls\":\"sha256:" + "0".repeat(64) + "\"},\"libraries\":{}}";

  // A wall with its sides along x and the post, and no connection to the north or the south.
  private static Content.Plain wall(String east, String west, String up) {
    return new Content.Plain(
        WALL, Map.of("east", east, "north", "none", "south", "none", "west", west, "up", up));
  }

  // The request of an apply of four walls in a row along x, from one end to the other, in the
  // state the plan tells: the ends have their post up and the two between them have it down. Each
  // wall is a unit of its own, as the planner makes them (`applied-vanilla-lines` has 17 units of
  // one cell).
  private static ReceiptStore.RequestBuilder wallRun(Map<String, Mask> masks) {
    var air = new Content.Plain("minecraft:air", Map.of());
    return id ->
        new TransactionRequest(
            PLAN + ":" + id,
            "minecraft:overworld",
            1728600,
            masks,
            List.of(
                List.of(new Cell(new Position(0, 0, 0), air, wall("low", "none", "true"))),
                List.of(new Cell(new Position(1, 0, 0), air, wall("low", "low", "false"))),
                List.of(new Cell(new Position(2, 0, 0), air, wall("low", "low", "false"))),
                List.of(new Cell(new Position(3, 0, 0), air, wall("none", "low", "true")))));
  }

  // The one transaction the sandbox was sent.
  private static TransactionRequest sent(ScriptedMod sandbox) {
    assertEquals(1, sandbox.posted().size());

    return switch (TransactionRequest.read(sandbox.posted().get(0))) {
      case Parsed.Accepted<TransactionRequest> accepted -> accepted.value();
      case Parsed<TransactionRequest> other -> throw new AssertionError(other.toString());
    };
  }

  // A sandbox that answers the rollback of the four walls done.
  private ScriptedMod wallsSandbox() throws IOException {
    var sandbox = new ScriptedMod();
    siteFiles.servers(sandbox, Sandbox.YES);

    String key = keyOf("r-000000000002");
    var request = new TransactionState.Request.Recorded(ScriptedMod.LAST_POSTED);
    var done = new TransactionState(key, request, 4, 4, new Progress.Done(1728005));
    sandbox.on("GET /v1/info", info(1728000)).on("POST /v1/transactions", reply(202, done));

    return sandbox;
  }

  /// A world of walls as the sync mod writes it and the game settles it: a cell is written only
  /// where its content equals the one the request expects under the request's masks, and after each
  /// write every wall's sides and post follow its neighbors along x, as the game's shape updates do
  /// as a neighbor changes. A post is down only between two connected sides.
  private static final class Game {
    private final Map<Position, Content.Plain> world = new LinkedHashMap<>();

    // The cells the apply wrote, as the plan told them.
    Game(TransactionRequest applied) {
      for (List<Cell> unit : applied.units()) {
        for (Cell cell : unit) {
          world.put(cell.at(), (Content.Plain) cell.write());
        }
      }
    }

    // The position of the first cell whose expectation fails, or none when every cell is written.
    // A unit is checked whole before any of its cells is written, as `Execution.writeUnit` reads
    // and compares every cell of a unit first, and the game settles after its writes.
    Optional<Position> run(TransactionRequest request) {
      for (List<Cell> unit : request.units()) {
        for (Cell cell : unit) {
          Content.Plain found =
              world.getOrDefault(cell.at(), new Content.Plain("minecraft:air", Map.of()));

          if (!equal(request.masks(), found, (Content.Plain) cell.expect())) {
            return Optional.of(cell.at());
          }
        }

        for (Cell cell : unit) {
          world.put(cell.at(), (Content.Plain) cell.write());
        }

        settle();
      }

      return Optional.empty();
    }

    private static boolean equal(Map<String, Mask> masks, Content.Plain left, Content.Plain right) {
      if (!left.block().equals(right.block())) {
        return false;
      }

      Mask mask = masks.getOrDefault(left.block(), new Mask(List.of(), List.of(), List.of()));
      var one = new TreeMap<>(left.properties());
      var other = new TreeMap<>(right.properties());
      mask.properties().forEach(one::remove);
      mask.properties().forEach(other::remove);

      return one.equals(other);
    }

    private void settle() {
      for (Position at : List.copyOf(world.keySet())) {
        if (!world.get(at).block().equals(WALL)) {
          continue;
        }

        String east = isWall(new Position(at.x() + 1, at.y(), at.z())) ? "low" : "none";
        String west = isWall(new Position(at.x() - 1, at.y(), at.z())) ? "low" : "none";
        String up = east.equals("low") && west.equals("low") ? "false" : "true";

        world.put(at, wall(east, west, up));
      }
    }

    private boolean isWall(Position at) {
      Content.Plain found = world.get(at);

      return found != null && found.block().equals(WALL);
    }
  }

  @Test
  void namesTheWallsPostInTheMaskSoTheRunTheGameResettlesRollsBackEndFirst() throws IOException {
    siteFiles.lockWalls();
    // The apply's masks leave the post out, because the plan tells it.
    var masks = Map.of(WALL, WALL_MASK, TORCH, TORCH_MASK);
    StoredReceipt applied = receiptFiles.appliedReceipt(wallRun(masks), "walls");

    try (var sandbox = wallsSandbox()) {
      assertInstanceOf(RollbackOutcome.RolledBack.class, siteFiles.rollBack("r-000000000001"));

      TransactionRequest rollback = sent(sandbox);

      // The wall's mask names `up`, and the torch, which has no post, is as it
      // was.
      assertEquals(Map.of(WALL, WALL_AND_POST_MASK, TORCH, TORCH_MASK), rollback.masks());
      // The east end goes first, then the wall beside it, which the game has made an end.
      assertEquals(new Position(3, 0, 0), rollback.units().get(0).get(0).at());

      var request = new ReceiptStore(site).request(applied);

      assertEquals(Optional.empty(), new Game(request).run(rollback));
      // The apply's own masks are what they were.
      assertEquals(masks, request.masks());
      // The same rollback with the apply's masks fails as the demo did: the wall beside the east
      // end, which the game now shows with its post up.
      var unnamed =
          new TransactionRequest(
              rollback.key(),
              rollback.dimension(),
              rollback.notAfterTick(),
              masks,
              rollback.units());

      assertEquals(Optional.of(new Position(2, 0, 0)), new Game(request).run(unnamed));
    }
  }

  @Test
  void keepsAMaskThatAlreadyNamesThePost() throws IOException {
    siteFiles.lockWalls();
    receiptFiles.appliedReceipt(wallRun(Map.of(WALL, WALL_AND_POST_MASK)), "walls");

    try (var sandbox = wallsSandbox()) {
      assertInstanceOf(RollbackOutcome.RolledBack.class, siteFiles.rollBack("r-000000000001"));

      assertEquals(Map.of(WALL, WALL_AND_POST_MASK), sent(sandbox).masks());
    }
  }

  @Test
  void addsNoMemberTheApplyDidNotSendAndNoPostForASiteWithoutBlockPackData() throws IOException {
    receiptFiles.appliedReceipt(wallRun(Map.of(WALL, WALL_MASK)), "walls");

    try (var sandbox = wallsSandbox()) {
      assertInstanceOf(RollbackOutcome.RolledBack.class, siteFiles.rollBack("r-000000000001"));

      // A site with no `ae.lock` locks no block pack, so no block has a post to name.
      assertEquals(Map.of(WALL, WALL_MASK), sent(sandbox).masks());
    }
  }

  @Test
  void sendsNoMemberForAFamilyTheApplyHadNoMaskFor() throws IOException {
    siteFiles.lockWalls();
    receiptFiles.appliedReceipt(wallRun(Map.of()), "walls");

    try (var sandbox = wallsSandbox()) {
      assertInstanceOf(RollbackOutcome.RolledBack.class, siteFiles.rollBack("r-000000000001"));

      assertEquals(Map.of(), sent(sandbox).masks());
    }
  }

  @Test
  void refusesWithTheFindingsOfTheBlockPackReadBeforeAnyRequestAndWritesNoReceipt()
      throws IOException {
    receiptFiles.appliedReceipt(wallRun(Map.of(WALL, WALL_MASK)), "walls");
    siteFiles.write("ae.lock", MISSING_LOCK);

    try (var sandbox = wallsSandbox()) {
      // The read comes after the sandbox is chosen and before the first request.
      assertEquals(List.of("AE8006 missing"), refusal(siteFiles.rollBack("r-000000000001")));

      assertEquals(List.of(), sandbox.requests());
      assertEquals(List.of("r-000000000001"), receiptFiles.receipts());
      assertTrue(receiptFiles.receipt("r-000000000001").contains("\"state\":\"done\""));
    }
  }

  @Test
  void refusesALiveServerWithNoRecordBeforeItReadsTheBlockPackData() throws IOException {
    receiptFiles.appliedReceipt(wallRun(Map.of(WALL, WALL_MASK)), "walls");
    siteFiles.write("ae.lock", MISSING_LOCK);

    try (var sandbox = wallsSandbox()) {
      siteFiles.servers(sandbox, Sandbox.NO);

      // The gate of a live server comes first, whatever the read would give.
      assertEquals(List.of("AE6016 no_record"), refusal(siteFiles.rollBack("r-000000000001")));

      assertEquals(List.of(), sandbox.requests());
    }
  }
}
