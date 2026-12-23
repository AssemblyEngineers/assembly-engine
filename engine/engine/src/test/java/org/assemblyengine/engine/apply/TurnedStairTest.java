package org.assemblyengine.engine.apply;

import static org.assemblyengine.engine.apply.RollbackLiveReplies.done;
import static org.assemblyengine.engine.apply.RollbackLiveReplies.queued;
import static org.assemblyengine.engine.apply.RollbackLiveReplies.world;
import static org.assemblyengine.engine.apply.RollbackReceipts.PLAN;
import static org.assemblyengine.engine.apply.RollbackReplies.keyOf;
import static org.assemblyengine.engine.apply.RollbackReplies.lookupRoute;
import static org.assemblyengine.engine.apply.ShapingGame.restoresAFaultAfterAnyUnit;
import static org.assemblyengine.engine.apply.ShapingGame.stair;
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
import java.util.Set;
import java.util.TreeMap;
import org.assemblyengine.engine.apply.fidelity.Fidelity;
import org.assemblyengine.engine.command.RollbackOutcome;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.receipt.ReceiptStore;
import org.assemblyengine.engine.receipt.RequestMasks;
import org.assemblyengine.engine.receipt.StoredReceipt;
import org.assemblyengine.engine.registry.ComponentRegistry;
import org.assemblyengine.engine.registry.Families;
import org.assemblyengine.sync.protocol.Cell;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Info;
import org.assemblyengine.sync.protocol.Mask;
import org.assemblyengine.sync.protocol.Parsed;
import org.assemblyengine.sync.protocol.Position;
import org.assemblyengine.sync.protocol.TransactionRequest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Pins how requests mask a stair's shape for each protocol, with the vanilla pack: each apply and
/// rollback is run against a world that reworks stairs as the game does ([ShapingGame]). A case
/// that names no protocol is one of a mod that takes no `predicted`.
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

  private ReceiptStore.RequestBuilder sending(List<Cell> cells, RequestMasks.Form form)
      throws IOException {
    Map<String, Mask> masks = Fidelity.masks(families().families(), units(cells), form);

    return id ->
        new TransactionRequest(
            PLAN + ":" + id, "minecraft:overworld", 1728600, masks, units(cells));
  }

  // The receipt of an apply of the cells, with the masks the engine gives that request.
  private StoredReceipt apply(List<Cell> cells) throws IOException {
    return receiptFiles.appliedReceipt(
        sending(cells, RequestMasks.Form.WITHOUT_PREDICTED), "stairs");
  }

  private StoredReceipt applyPredicting(List<Cell> cells) throws IOException {
    return receiptFiles.appliedReceipt(sending(cells, RequestMasks.Form.PREDICTING), "stairs");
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
    return rollback(cells, Info.PROTOCOL_WITHOUT_PREDICTED);
  }

  private TransactionRequest rollback(int cells, String protocol) throws IOException {
    try (var sandbox = siteFiles.doneSandbox("r-000000000002", cells, protocol)) {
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
    var game = new ShapingGame(held);
    assertEquals(Optional.empty(), game.run(request(apply(cells))));
    assertEquals(written(held, cells), game.world());

    assertEquals(Optional.empty(), game.run(rollback(cells.size())));
    assertEquals(held, game.world());
  }

  @Test
  void buildsACornerOnAirAndRollsItBack() throws IOException {
    var game = new ShapingGame(Map.of());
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
    var game = new ShapingGame(Map.of());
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

    var game = new ShapingGame(held);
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
  // one unit at a time, and each turn changes the shape a later unit expects. Putting one stair
  // back
  // reshapes another that is still to be put back, which the restore then takes for changed by
  // someone else.
  @Test
  void failsARequestThatTurnsStairsBesideTheirOwnKind() throws IOException {
    Map<Position, Content> held = ring("bottom");
    Map<Position, Content> planned = ring("top");
    var cells = held.keySet().stream().map(at -> new Cell(at, held.get(at), planned.get(at)));

    var game = new ShapingGame(held);
    TransactionRequest request = request(apply(cells.toList()));

    assertTrue(game.run(request).isPresent());
    Position northwest = new Position(4, 1, 4);
    Position northeast = new Position(6, 1, 4);
    assertEquals(Set.of(northwest, northeast), Set.copyOf(game.skipped()));
    var left = new LinkedHashMap<>(held);
    left.put(northwest, stair("oak", "south", "top", "straight"));
    left.put(northeast, stair("oak", "south", "top", "straight"));
    assertEquals(left, game.world());
  }

  // The same limit in a rollback: it takes down a corner of the kind it also turns a stair of.
  @Test
  void failsTheRollbackOfACornerBuiltBesideATurnOfItsKind() throws IOException {
    Position apart = new Position(12, 1, 12);
    Content before = stair("oak", "north", "bottom", "straight");
    var cells = new ArrayList<>(cornerOnAir("oak"));
    cells.add(new Cell(apart, before, stair("oak", "east", "bottom", "straight")));

    var game = new ShapingGame(Map.of(apart, before));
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
    var game = new ShapingGame(now);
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
    var game = new ShapingGame(now);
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

  // With a mod that takes `predicted`, the ring is set upside down, and turned a quarter, each in
  // one request, and rolled back.
  @Test
  void flipsAndTurnsARingOfStairsInOneRequestEachAndRollsItBack() throws IOException {
    Map<Position, Content> held = ring("bottom");
    for (Map<Position, Content> planned : List.of(ring("top"), turned(held))) {
      List<Cell> cells = changes(held, planned);
      var game = new ShapingGame(held);
      TransactionRequest request = request(applyPredicting(cells));

      assertEquals(Optional.empty(), game.run(request));
      assertEquals(planned, game.world());

      TransactionRequest rollback = predictedRollback(cells, request);

      assertEquals(Optional.empty(), game.run(rollback));
      assertEquals(held, game.world());
      restoresAFaultAfterAnyUnit(held, request);
      restoresAFaultAfterAnyUnit(planned, rollback);
    }
  }

  @Test
  void rollsBackACornerBuiltBesideATurnOfItsKindOnASandboxAndLive() throws IOException {
    Position apart = new Position(12, 1, 12);
    Content before = stair("oak", "north", "bottom", "straight");
    var cells = new ArrayList<>(cornerOnAir("oak"));
    cells.add(new Cell(apart, before, stair("oak", "east", "bottom", "straight")));
    Map<Position, Content> held = Map.of(apart, before);
    var game = new ShapingGame(held);
    StoredReceipt applied = applyPredicting(cells);
    assertEquals(Optional.empty(), game.run(request(applied)));
    Map<Position, Content> built = game.world();

    TransactionRequest sandbox = rollback(3, Info.PROTOCOL);

    assertEquals(Optional.empty(), game.run(sandbox));
    assertEquals(held, game.world());
    restoresAFaultAfterAnyUnit(built, sandbox);
  }

  @Test
  void leavesNothingOfACornerBuiltBesideATurnOfItsKindWhenRolledBackLive() throws IOException {
    Position apart = new Position(12, 1, 12);
    Content before = stair("oak", "north", "bottom", "straight");
    var cells = new ArrayList<>(cornerOnAir("oak"));
    cells.add(new Cell(apart, before, stair("oak", "east", "bottom", "straight")));
    var game = new ShapingGame(Map.of(apart, before));
    assertEquals(Optional.empty(), game.run(request(applyPredicting(cells))));
    siteFiles.liveRecord();
    // In ascending order, as a snapshot's palette lists them.
    var now = new LinkedHashMap<Position, Content>();
    cells.forEach(cell -> now.put(cell.at(), cell.write()));
    String key = keyOf("r-000000000002");

    try (var live = siteFiles.liveMod(Info.PROTOCOL)) {
      live.on("GET /v1/snapshot", world(json(now)));
      live.on("POST /v1/transactions", queued(key, 3));
      live.on(lookupRoute(key), done(key, 3));

      RollbackOutcome outcome = siteFiles.rollBack("r-000000000001");
      assertInstanceOf(RollbackOutcome.RolledBack.class, outcome, outcome.toString());

      assertEquals(Optional.empty(), game.run(sent(live)));
    }

    assertEquals(Map.of(apart, before), game.world());
    receiptFiles.assertStoreReads();
  }

  // Stage 0 turns a stair to face south in the shape it will have, an outer corner for the birch
  // stair that stage 1 builds in front of it, so taking the birch stair down straightens it.
  @Test
  void rollsBackStagesWhoseShapeComesFromTheLaterOne() throws IOException {
    Position birch = CORNER;
    Content before = stair("oak", "north", "bottom", "straight");
    var first = List.of(new Cell(BASE, before, stair("oak", "south", "bottom", "outer_left")));
    var second = List.of(new Cell(birch, AIR, stair("birch", "east", "bottom", "straight")));
    var store = new ReceiptStore(site);
    StoredReceipt stageZero =
        receiptFiles.doneReceipt(sending(first, RequestMasks.Form.PREDICTING));
    StoredReceipt stageOne =
        receiptFiles.doneReceipt(sending(second, RequestMasks.Form.PREDICTING));
    var game = new ShapingGame(Map.of(BASE, before));
    assertEquals(Optional.empty(), game.run(request(stageZero)));
    assertEquals(Optional.empty(), game.run(request(stageOne)));
    Map<Position, Content> built = game.world();
    assertEquals(first.get(0).write(), built.get(BASE));

    TransactionRequest later = request(rollbackOf(store, stageOne));
    assertEquals(Optional.empty(), game.run(later));
    assertEquals(Map.of(BASE, stair("oak", "south", "bottom", "straight")), game.world());
    TransactionRequest earlier = request(rollbackOf(store, stageZero));
    assertEquals(Optional.empty(), game.run(earlier));

    assertEquals(Map.of(BASE, before), game.world());
    restoresAFaultAfterAnyUnit(built, later);
  }

  private TransactionRequest predictedRollback(List<Cell> cells, TransactionRequest applied)
      throws IOException {
    var store = new ReceiptStore(site);
    StoredReceipt done = receiptFiles.doneReceipt(sending(cells, RequestMasks.Form.PREDICTING));
    TransactionRequest rollback = request(rollbackOf(store, done));
    assertEquals(applied.masks().get(OAK), rollback.masks().get(OAK));

    return rollback;
  }

  private StoredReceipt rollbackOf(ReceiptStore store, StoredReceipt applied) throws IOException {
    return store.prepareRollback(
        applied,
        "sandbox",
        1728600,
        Fidelity.posts(families().families()),
        Fidelity.corners(families().families()),
        RequestMasks.Form.PREDICTING,
        new ReceiptStore.RollbackExtras(List.of(), new ReceiptStore.Review(Optional.empty())));
  }

  private static List<Cell> changes(Map<Position, Content> held, Map<Position, Content> planned) {
    return held.keySet().stream().map(at -> new Cell(at, held.get(at), planned.get(at))).toList();
  }

  // The stairs of the ring, each turned to face a quarter further round.
  private static Map<Position, Content> turned(Map<Position, Content> held) {
    var quarter = Map.of("north", "east", "east", "south", "south", "west", "west", "north");
    var stairs = new LinkedHashMap<Position, Content>();
    held.forEach((at, content) ->
        stairs.put(
            at,
            stair("oak", quarter.get(content.properties().get("facing")), "bottom", "straight")));

    return new LinkedHashMap<>(new ShapingGame(stairs).settle().world());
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

    return new LinkedHashMap<>(new ShapingGame(stairs).settle().world());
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
