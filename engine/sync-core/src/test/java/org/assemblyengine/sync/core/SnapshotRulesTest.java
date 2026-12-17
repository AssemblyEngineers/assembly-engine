package org.assemblyengine.sync.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.assemblyengine.sync.core.game.ChunkRecord;
import org.assemblyengine.sync.protocol.Biomes;
import org.assemblyengine.sync.protocol.ChunkPos;
import org.assemblyengine.sync.protocol.ChunkStatus;
import org.assemblyengine.sync.protocol.Place;
import org.assemblyengine.sync.protocol.Refusal;
import org.assemblyengine.sync.protocol.RefusalCode;
import org.assemblyengine.sync.protocol.Route;
import org.assemblyengine.sync.protocol.Snapshot;
import org.assemblyengine.sync.protocol.SnapshotChunk;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;

/// Pins the snapshot route and the chunk rules, with a fake game: which chunks are `ok`, which are
/// `ungenerated`, `unreadable` or `unsafe`, that a chunk that is not `ok` is never read, the order
/// and the tick.
class SnapshotRulesTest {
  private static final String BOX_ONE =
      "dimension=minecraft:overworld&cx=0&cz=0&count_x=1&count_z=1";

  private static SyncRoutes routesOver(FakeGame game) {
    return Fixtures.routes(game);
  }

  private static String box(int cx, int cz, int countX, int countZ) {
    return "/v1/snapshot?dimension=minecraft:overworld&cx="
        + cx
        + "&cz="
        + cz
        + "&count_x="
        + countX
        + "&count_z="
        + countZ;
  }

  /// Every offset of the eight neighbors of a chunk.
  static Stream<Arguments> neighborsAndTheirRecords() {
    var cases = new ArrayList<Arguments>();
    for (int dz = -1; dz <= 1; dz++) {
      for (int dx = -1; dx <= 1; dx++) {
        for (ChunkRecord record :
            List.of(ChunkRecord.ABSENT, ChunkRecord.UNREADABLE, ChunkRecord.BELOW_FULL)) {
          if (dx != 0 || dz != 0) {
            cases.add(Arguments.of(dx, dz, record));
          }
        }
      }
    }
    return cases.stream();
  }

  private static List<String> statuses(Snapshot snapshot) {
    var statuses = new ArrayList<String>();
    for (SnapshotChunk chunk : snapshot.chunks()) {
      statuses.add(chunk instanceof SnapshotChunk.Missing missing ? missing.status().name() : "OK");
    }
    return statuses;
  }

  @Test
  void aChunkIsOkWhenItsRecordDecodesAndAllEightNeighborsAreFull() {
    var game = new FakeGame().full(FakeGame.OVERWORLD, -1, -1, 1, 1);

    Reply reply = routesOver(game).handle(Fixtures.get("/v1/snapshot?" + BOX_ONE));

    // The lower half of the cells is stone and the upper half air: 8,192 cells in all, and the
    // 128 biome cells of a chunk of 32 layers are plains.
    var expected =
        new SnapshotChunk.Ok(
            new ChunkPos(0, 0),
            List.of(FakeGame.STONE, FakeGame.AIR),
            List.of(new SnapshotChunk.Run(0, 4096), new SnapshotChunk.Run(1, 4096)),
            new Biomes(List.of(FakeGame.PLAINS), List.of(new SnapshotChunk.Run(0, 128))));
    Snapshot snapshot = Fixtures.snapshot(reply);
    assertEquals(200, reply.status());
    assertEquals(List.of(expected), snapshot.chunks());
  }

  @Test
  void theBiomesOfAChunkAreThoseOfItsBiomeCellsInTheOrderTheGameGivesThem() {
    var cells = new ArrayList<String>();
    for (int cell = 0; cell < FakeGame.BIOME_CELLS_PER_CHUNK; cell++) {
      cells.add(
          cell == 0 ? "minecraft:swamp" : cell < 20 ? "minecraft:desert" : "minecraft:plains");
    }
    var game = new FakeGame().full(FakeGame.OVERWORLD, -1, -1, 1, 1).biomes(0, 0, cells);

    Reply reply = routesOver(game).handle(Fixtures.get("/v1/snapshot?" + BOX_ONE));

    var chunk = (SnapshotChunk.Ok) Fixtures.snapshot(reply).chunks().get(0);
    assertEquals(
        new Biomes(
            List.of("minecraft:swamp", "minecraft:desert", "minecraft:plains"),
            List.of(
                new SnapshotChunk.Run(0, 1),
                new SnapshotChunk.Run(1, 19),
                new SnapshotChunk.Run(2, 108))),
        chunk.biomes().orElseThrow());
  }

  @Test
  void aChunkThatIsNotOkHasNoBiomes() {
    var game =
        new FakeGame()
            .full(FakeGame.OVERWORLD, -1, -1, 1, 1)
            .chunk(FakeGame.OVERWORLD, 0, 0, ChunkRecord.BELOW_FULL);

    Reply reply = routesOver(game).handle(Fixtures.get("/v1/snapshot?" + BOX_ONE));

    assertFalse(reply.body().contains("biomes"), reply.body());
  }

  @ParameterizedTest
  @MethodSource("neighborsAndTheirRecords")
  void aChunkIsUnsafeWhenAnyNeighborIsNotFull(int dx, int dz, ChunkRecord neighbor) {
    var game =
        new FakeGame()
            .full(FakeGame.OVERWORLD, -1, -1, 1, 1)
            .chunk(FakeGame.OVERWORLD, dx, dz, neighbor);

    Reply reply = routesOver(game).handle(Fixtures.get("/v1/snapshot?" + BOX_ONE));

    assertEquals(List.of("UNSAFE"), statuses(Fixtures.snapshot(reply)));
  }

  @Test
  void aChunkWithNoSavedRecordIsUngeneratedWhateverItsNeighbors() {
    var game =
        new FakeGame()
            .full(FakeGame.OVERWORLD, -1, -1, 1, 1)
            .chunk(FakeGame.OVERWORLD, 0, 0, ChunkRecord.ABSENT);

    Reply reply = routesOver(game).handle(Fixtures.get("/v1/snapshot?" + BOX_ONE));

    assertEquals(List.of("UNGENERATED"), statuses(Fixtures.snapshot(reply)));
  }

  @Test
  void aChunkWhoseRecordCannotBeReadAtAllIsUnreadable() {
    var game =
        new FakeGame()
            .full(FakeGame.OVERWORLD, -1, -1, 1, 1)
            .chunk(FakeGame.OVERWORLD, 0, 0, ChunkRecord.UNREADABLE);

    Reply reply = routesOver(game).handle(Fixtures.get("/v1/snapshot?" + BOX_ONE));

    assertEquals(List.of("UNREADABLE"), statuses(Fixtures.snapshot(reply)));
  }

  @Test
  void aChunkWhoseCellsDoNotDecodeIsUnreadable() {
    var game = new FakeGame().full(FakeGame.OVERWORLD, -1, -1, 1, 1).undecodable(0, 0);

    Reply reply = routesOver(game).handle(Fixtures.get("/v1/snapshot?" + BOX_ONE));

    assertEquals(List.of("UNREADABLE"), statuses(Fixtures.snapshot(reply)));
  }

  @Test
  void aChunkStillBeingGeneratedIsUnsafeNotOk() {
    var game =
        new FakeGame()
            .full(FakeGame.OVERWORLD, -1, -1, 1, 1)
            .chunk(FakeGame.OVERWORLD, 0, 0, ChunkRecord.BELOW_FULL);

    Reply reply = routesOver(game).handle(Fixtures.get("/v1/snapshot?" + BOX_ONE));

    assertEquals(List.of("UNSAFE"), statuses(Fixtures.snapshot(reply)));
  }

  @Test
  void aNeighborInsideTheBoxCountsLikeAnyOther() {
    var game =
        new FakeGame()
            .full(FakeGame.OVERWORLD, -1, -1, 2, 1)
            .chunk(FakeGame.OVERWORLD, 1, 0, ChunkRecord.ABSENT);

    Reply reply = routesOver(game).handle(Fixtures.get(box(0, 0, 2, 1)));

    assertEquals(List.of("UNSAFE", "UNGENERATED"), statuses(Fixtures.snapshot(reply)));
  }

  @Test
  void aChunkThatIsNotOkIsNeverReadAndNothingIsAskedBeyondTheRecords() {
    var game =
        new FakeGame()
            .full(FakeGame.OVERWORLD, -1, -1, 3, 1)
            .chunk(FakeGame.OVERWORLD, 0, 0, ChunkRecord.ABSENT)
            .chunk(FakeGame.OVERWORLD, 1, 0, ChunkRecord.UNREADABLE)
            .chunk(FakeGame.OVERWORLD, 2, 0, ChunkRecord.BELOW_FULL);

    routesOver(game).handle(Fixtures.get(box(0, 0, 4, 1)));

    // Chunks 0 to 2 are ungenerated, unreadable or below full; chunk 3 has neighbors that are not
    // full, so it is unsafe. None of the four has its cells read.
    assertFalse(game.questions().stream().anyMatch(question -> question.startsWith("readChunk")));
  }

  @Test
  void aSnapshotIsReadOneChunkPerServerThreadTask() {
    var game = new FakeGame().full(FakeGame.OVERWORLD, -1, -1, 3, 1);

    routesOver(game).handle(Fixtures.get(box(0, 0, 3, 1)));

    // One task finds the dimension, then one per chunk, so the server ticks between chunks.
    long tasks = game.questions().stream().filter("task"::equals).count();
    assertEquals(1 + 3, tasks);
  }

  @Test
  void chunksComeAscendingByZThenByX() {
    var game = new FakeGame();

    Reply reply = routesOver(game).handle(Fixtures.get(box(-1, -1, 3, 2)));

    List<ChunkPos> order =
        Fixtures.snapshot(reply).chunks().stream().map(SnapshotChunk::chunk).toList();
    assertEquals(
        List.of(
            new ChunkPos(-1, -1),
            new ChunkPos(0, -1),
            new ChunkPos(1, -1),
            new ChunkPos(-1, 0),
            new ChunkPos(0, 0),
            new ChunkPos(1, 0)),
        order);
  }

  @Test
  void theTickIsThatOfTheTaskThatReadTheFirstChunk() {
    var game = new FakeGame().full(FakeGame.OVERWORLD, -1, -1, 3, 1);

    Reply reply = routesOver(game).handle(Fixtures.get(box(0, 0, 3, 1)));

    long firstChunk = game.tickOfFirst("recordOf 0,0");
    assertEquals(firstChunk, Fixtures.snapshot(reply).tick());
    assertTrue(
        game.tickOfFirst("recordOf 2,0") > firstChunk, "later chunks were read in later ticks");
  }

  @Test
  void aBoxOfExactlyTheLimitIsAnswered() {
    var game = new FakeGame();

    Reply wide = routesOver(game).handle(Fixtures.get(box(0, 0, 2112, 1)));
    Reply grid = routesOver(game).handle(Fixtures.get(box(0, 0, 48, 44)));

    assertEquals(2112, Fixtures.snapshot(wide).chunks().size());
    assertEquals(2112, Fixtures.snapshot(grid).chunks().size());
  }

  @Test
  void aBoxOfMoreThanTheLimitIsRefusedNamingBothCounts() {
    var game = new FakeGame();

    Reply reply = routesOver(game).handle(Fixtures.get(box(0, 0, 47, 45)));

    Refusal refusal = Fixtures.refusal(reply, Route.SNAPSHOT);
    assertEquals(422, reply.status());
    assertEquals(RefusalCode.TOO_MANY_CHUNKS, refusal.code());
    assertEquals(
        List.of(new Place.Parameter("count_x"), new Place.Parameter("count_z")), refusal.places());
    assertEquals(List.of(), game.questions(), "a refused box reads nothing");
  }

  @Test
  void aDimensionTheServerDoesNotHaveIsRefused() {
    var game = new FakeGame();

    Reply reply =
        routesOver(game)
            .handle(
                Fixtures.get("/v1/snapshot?dimension=example:moon&cx=0&cz=0&count_x=1&count_z=1"));

    Refusal refusal = Fixtures.refusal(reply, Route.SNAPSHOT);
    assertEquals(422, reply.status());
    assertEquals(RefusalCode.UNKNOWN_DIMENSION, refusal.code());
    assertEquals(List.of(new Place.Parameter("dimension")), refusal.places());
    assertEquals(List.of("task"), game.questions(), "only the dimension lookup runs");
  }

  @Test
  void aBoxPastTheLargestChunkCoordinateCannotBeNamedAndIsRefused() {
    var game = new FakeGame();

    Reply reply = routesOver(game).handle(Fixtures.get(box(1_875_000, 1_875_000, 2, 1)));

    Refusal refusal = Fixtures.refusal(reply, Route.SNAPSHOT);
    assertEquals(400, reply.status());
    assertEquals(List.of(new Place.Parameter("count_x")), refusal.places());
  }

  @Test
  void aChunkAtTheEdgeOfTheCoordinatesIsUnsafeBecauseItsNeighborsDoNotExist() {
    // Every neighbor that can exist is full: only the column past the edge is missing.
    var game = new FakeGame().full(FakeGame.OVERWORLD, 1_874_999, -1, 1_875_000, 1);

    Reply reply = routesOver(game).handle(Fixtures.get(box(1_875_000, 0, 1, 1)));

    assertEquals(List.of("UNSAFE"), statuses(Fixtures.snapshot(reply)));
  }

  @ParameterizedTest
  @EnumSource(ChunkStatus.class)
  void everyStatusOfTheContractIsReachable(ChunkStatus wanted) {
    var game = new FakeGame().full(FakeGame.OVERWORLD, -1, -1, 1, 1);
    switch (wanted) {
      case UNGENERATED -> game.chunk(FakeGame.OVERWORLD, 0, 0, ChunkRecord.ABSENT);
      case UNREADABLE -> game.undecodable(0, 0);
      case UNSAFE -> game.chunk(FakeGame.OVERWORLD, 1, 1, ChunkRecord.ABSENT);
    }

    Reply reply = routesOver(game).handle(Fixtures.get("/v1/snapshot?" + BOX_ONE));

    assertEquals(List.of(wanted.name()), statuses(Fixtures.snapshot(reply)));
  }
}
