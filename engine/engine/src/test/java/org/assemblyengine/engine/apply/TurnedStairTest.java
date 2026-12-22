package org.assemblyengine.engine.apply;

import static org.assemblyengine.engine.apply.RollbackLiveReplies.done;
import static org.assemblyengine.engine.apply.RollbackLiveReplies.queued;
import static org.assemblyengine.engine.apply.RollbackLiveReplies.world;
import static org.assemblyengine.engine.apply.RollbackReceipts.PLAN;
import static org.assemblyengine.engine.apply.RollbackReplies.keyOf;
import static org.assemblyengine.engine.apply.RollbackReplies.lookupRoute;
import static org.assemblyengine.engine.apply.StairGame.stair;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import org.assemblyengine.engine.apply.fidelity.Fidelity;
import org.assemblyengine.engine.command.RollbackOutcome;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.receipt.ReceiptStore;
import org.assemblyengine.engine.receipt.StoredReceipt;
import org.assemblyengine.engine.registry.ComponentRegistry;
import org.assemblyengine.engine.registry.Families;
import org.assemblyengine.sync.protocol.Cell;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Mask;
import org.assemblyengine.sync.protocol.Parsed;
import org.assemblyengine.sync.protocol.Position;
import org.assemblyengine.sync.protocol.TransactionRequest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Pins which requests mask a stair's shape, with the vanilla pack: each apply and rollback is run
/// against a world that reworks stairs as the game does ([StairGame]).
class TurnedStairTest {
  private static final Content AIR = new Content.Plain("minecraft:air", Map.of());
  private static final Content STONE = new Content.Plain("minecraft:stone", Map.of());
  private static final String OAK = "minecraft:oak_stairs";
  private static final String BIRCH = "minecraft:birch_stairs";

  // A stair facing west and one south of it facing north, which the game turns into a corner.
  private static final Position BASE = new Position(5, 1, 5);
  private static final Position CORNER = new Position(5, 1, 6);

  @TempDir Path site;
  private RollbackReceipts receiptFiles;
  private RollbackSite siteFiles;

  @BeforeEach
  void lockThePack() throws IOException {
    receiptFiles = new RollbackReceipts(site);
    siteFiles = new RollbackSite(site);
    siteFiles.lockVanilla();
  }

  private static Position east(Position position, int by) {
    return new Position(position.x() + by, position.y(), position.z());
  }

  private static Map<Position, Content> standingCorner(int eastward) {
    return Map.of(
        east(BASE, eastward), stair("oak", "west", "bottom", "straight"),
        east(CORNER, eastward), stair("oak", "north", "bottom", "outer_left"));
  }

  // An outer corner of the kind, on cells that hold air: the base faces south and takes the shape
  // from the stair in front of it.
  private static List<Cell> cornerOnAir(String kind) {
    return List.of(
        new Cell(BASE, AIR, stair(kind, "south", "bottom", "outer_right")),
        new Cell(CORNER, AIR, stair(kind, "west", "bottom", "straight")));
  }

  private Families families() throws IOException {
    return ((Outcome.Done<Families>) ComponentRegistry.read(site)).value();
  }

  // Each cell as a unit of its own, as the planner makes them.
  private static List<List<Cell>> units(List<Cell> cells) {
    return cells.stream().map(List::of).toList();
  }

  // The receipt of an apply of the cells, with the masks the engine gives that request.
  private StoredReceipt apply(List<Cell> cells) throws IOException {
    Map<String, Mask> masks = Fidelity.masks(families().families(), units(cells));

    return receiptFiles.appliedReceipt(
        id ->
            new TransactionRequest(
                PLAN + ":" + id, "minecraft:overworld", 1728600, masks, units(cells)),
        "stairs");
  }

  private TransactionRequest request(StoredReceipt receipt) throws IOException {
    return new ReceiptStore(site).request(receipt);
  }

  private static TransactionRequest sent(ScriptedMod server) {
    assertEquals(1, server.posted().size());

    return ((Parsed.Accepted<TransactionRequest>) TransactionRequest.read(server.posted().get(0)))
        .value();
  }

  // Rolls the apply back on a sandbox and returns the request the engine sent for it.
  private TransactionRequest rollback(int cells) throws IOException {
    try (var sandbox = siteFiles.doneSandbox("r-000000000002", cells)) {
      assertInstanceOf(RollbackOutcome.RolledBack.class, siteFiles.rollBack("r-000000000001"));

      return sent(sandbox);
    }
  }

  private static Map<Position, Content> written(Map<Position, Content> held, List<Cell> cells) {
    var after = new LinkedHashMap<>(held);
    cells.forEach(cell -> after.put(cell.at(), cell.write()));

    return after;
  }

  // Applies the cells over the world and rolls them back, each with the request the engine sends.
  private void appliesAndRollsBack(Map<Position, Content> held, List<Cell> cells)
      throws IOException {
    var game = new StairGame(held);
    assertEquals(Optional.empty(), game.run(request(apply(cells))));
    assertEquals(written(held, cells), game.world());

    assertEquals(Optional.empty(), game.run(rollback(cells.size())));
    assertEquals(held, game.world());
  }

  @Test
  void buildsACornerOnAirAndRollsItBack() throws IOException {
    var game = new StairGame(Map.of());
    assertEquals(Optional.empty(), game.run(request(apply(cornerOnAir("oak")))));
    assertEquals(
        Map.of(
            BASE, stair("oak", "south", "bottom", "outer_right"),
            CORNER, stair("oak", "west", "bottom", "straight")),
        game.world());

    assertEquals(Optional.empty(), game.run(rollback(2)));
    assertEquals(Map.of(), game.world());
  }

  // The receipt of an apply whose mask did not list the shape though it wrote no stair over itself,
  // as one made before the pack masked it: the rollback on a sandbox adds it.
  @Test
  void addsTheShapeToAnApplyMaskThatLacksIt() throws IOException {
    var masks = new TreeMap<>(Fidelity.masks(families().families()));
    masks.put(OAK, new Mask(List.of(), List.of(), List.of()));
    List<Cell> cells = cornerOnAir("oak");
    StoredReceipt applied =
        receiptFiles.appliedReceipt(
            id ->
                new TransactionRequest(
                    PLAN + ":" + id, "minecraft:overworld", 1728600, masks, units(cells)),
            "stairs");
    var game = new StairGame(Map.of());
    assertEquals(Optional.empty(), game.run(request(applied)));

    TransactionRequest rollback = rollback(2);

    assertEquals(List.of("shape"), rollback.masks().get(OAK).properties());
    assertEquals(Optional.empty(), game.run(rollback));
    assertEquals(Map.of(), game.world());
  }

  @Test
  void writesStoneOverBothStairsOfAStandingCorner() throws IOException {
    Map<Position, Content> held = standingCorner(0);
    var cells =
        List.of(new Cell(BASE, held.get(BASE), STONE), new Cell(CORNER, held.get(CORNER), STONE));

    var game = new StairGame(held);
    assertEquals(Optional.empty(), game.run(request(apply(cells))));
    assertEquals(Map.of(BASE, STONE, CORNER, STONE), game.world());

    assertEquals(Optional.empty(), game.run(rollback(2)));
    assertEquals(held, game.world());
  }

  @Test
  void turnsOneStairAndFlipsAnotherToThePlannedShapesAndBack() throws IOException {
    var held = new LinkedHashMap<>(standingCorner(0));
    held.putAll(standingCorner(4));
    Position turned = CORNER;
    Position flipped = east(CORNER, 4);
    var cells =
        List.of(
            new Cell(turned, held.get(turned), stair("oak", "east", "bottom", "straight")),
            new Cell(flipped, held.get(flipped), stair("oak", "north", "top", "straight")));

    appliesAndRollsBack(held, cells);
  }

  @Test
  void keepsTheShapeMaskOfAStairKindThatTheRequestWritesOverNoStairOfItsOwn() throws IOException {
    Position apart = new Position(12, 1, 12);
    Content before = stair("oak", "north", "bottom", "straight");
    var cells = new ArrayList<>(cornerOnAir("birch"));
    cells.add(new Cell(apart, before, stair("oak", "east", "bottom", "straight")));

    appliesAndRollsBack(Map.of(apart, before), cells);

    Map<String, Mask> masks = request(apply(cells)).masks();
    assertEquals(List.of(), masks.get(OAK).properties());
    assertEquals(List.of("shape"), masks.get(BIRCH).properties());
  }

  // The limit of the rule. The ring of eight stairs, set upside down over itself, turns its corners
  // one unit at a time, and each turn changes the shape a later unit expects.
  @Test
  void failsAndRestoresARequestThatTurnsStairsBesideTheirOwnKind() throws IOException {
    Map<Position, Content> held = ring("bottom");
    Map<Position, Content> planned = ring("top");
    var cells = held.keySet().stream().map(at -> new Cell(at, held.get(at), planned.get(at)));

    var game = new StairGame(held);
    TransactionRequest request = request(apply(cells.toList()));

    assertTrue(game.run(request).isPresent());
    assertEquals(held, game.world());
  }

  // The same limit in a rollback: it takes down a corner of the kind it also turns a stair of.
  @Test
  void failsTheRollbackOfACornerBuiltBesideATurnOfItsKind() throws IOException {
    Position apart = new Position(12, 1, 12);
    Content before = stair("oak", "north", "bottom", "straight");
    var cells = new ArrayList<>(cornerOnAir("oak"));
    cells.add(new Cell(apart, before, stair("oak", "east", "bottom", "straight")));

    var game = new StairGame(Map.of(apart, before));
    assertEquals(Optional.empty(), game.run(request(apply(cells))));
    Map<Position, Content> applied = game.world();

    assertEquals(Optional.of(BASE), game.run(rollback(3)));
    assertEquals(applied, game.world());
  }

  @Test
  void masksTheShapeAgainWhenALiveRollbackLeavesEveryStairItWouldTurn() throws IOException {
    Position apart = new Position(12, 1, 12);
    var cells = new ArrayList<>(cornerOnAir("oak"));
    cells.add(
        new Cell(
            apart,
            stair("oak", "north", "bottom", "straight"),
            stair("oak", "north", "top", "straight")));
    StoredReceipt applied = apply(cells);
    siteFiles.liveRecord();
    assertEquals(List.of(), request(applied).masks().get(OAK).properties());

    // Someone has put stone where the flipped stair stood, so the live rollback leaves that cell.
    // In ascending order, as a snapshot's palette lists them.
    var now = new LinkedHashMap<Position, Content>();
    now.put(BASE, cells.get(0).write());
    now.put(CORNER, cells.get(1).write());
    now.put(apart, STONE);
    var game = new StairGame(now);
    String key = keyOf("r-000000000002");

    try (var live = siteFiles.liveMod()) {
      live.on("GET /v1/snapshot", world(json(now)));
      live.on("POST /v1/transactions", queued(key, 2));
      live.on(lookupRoute(key), done(key, 2));

      RollbackOutcome outcome = siteFiles.rollBack("r-000000000001");
      assertInstanceOf(RollbackOutcome.RolledBack.class, outcome, outcome.toString());

      TransactionRequest rollback = sent(live);
      assertEquals(List.of("shape"), rollback.masks().get(OAK).properties());
      assertEquals(Optional.empty(), game.run(rollback));
    }

    assertEquals(Map.of(apart, STONE), game.world());
    receiptFiles.assertStoreReads();
  }

  // A live rollback compares the shape of a stair the apply turned, so it leaves one that someone
  // reshaped, where a unit sent for it would fail the whole request.
  @Test
  void leavesATurnedStairThatSomeoneReshapedSinceTheApply() throws IOException {
    Position apart = new Position(12, 1, 12);
    var cells = new ArrayList<>(cornerOnAir("oak"));
    cells.add(
        new Cell(
            apart,
            stair("oak", "north", "bottom", "straight"),
            stair("oak", "east", "bottom", "straight")));
    apply(cells);
    siteFiles.liveRecord();

    var now = new LinkedHashMap<Position, Content>();
    now.put(BASE, cells.get(0).write());
    now.put(CORNER, cells.get(1).write());
    now.put(apart, stair("oak", "east", "bottom", "outer_left"));
    var game = new StairGame(now);
    String key = keyOf("r-000000000002");

    try (var live = siteFiles.liveMod()) {
      live.on("GET /v1/snapshot", world(json(now)));
      live.on("POST /v1/transactions", queued(key, 2));
      live.on(lookupRoute(key), done(key, 2));

      RollbackOutcome outcome = siteFiles.rollBack("r-000000000001");
      assertInstanceOf(RollbackOutcome.RolledBack.class, outcome, outcome.toString());

      TransactionRequest rollback = sent(live);
      assertEquals(
          List.of(CORNER, BASE), rollback.units().stream().map(unit -> unit.get(0).at()).toList());
      assertEquals(Optional.empty(), game.run(rollback));
    }

    assertEquals(Map.of(apart, stair("oak", "east", "bottom", "outer_left")), game.world());
  }

  // Eight stairs around one cell, each facing inward.
  private static Map<Position, Content> ring(String half) {
    var stairs = new LinkedHashMap<Position, Content>();
    for (int z = 4; z <= 6; z++) {
      for (int x = 4; x <= 6; x++) {
        if (x != 5 || z != 5) {
          stairs.put(new Position(x, 1, z), stair("oak", inward(x, z), half, "straight"));
        }
      }
    }

    return new LinkedHashMap<>(new StairGame(stairs).settle().world());
  }

  private static String inward(int x, int z) {
    if (z != 5) {
      return z < 5 ? "south" : "north";
    }

    return x < 5 ? "east" : "west";
  }

  private static Map<Position, String> json(Map<Position, Content> held) {
    var written = new LinkedHashMap<Position, String>();
    held.forEach((at, content) -> {
      var properties =
          content.properties().entrySet().stream()
              .map(entry -> "\"" + entry.getKey() + "\":\"" + entry.getValue() + "\"")
              .toList();
      written.put(
          at,
          "{\"block\":\""
              + content.block()
              + "\",\"properties\":{"
              + String.join(",", properties)
              + "}}");
    });

    return written;
  }
}
