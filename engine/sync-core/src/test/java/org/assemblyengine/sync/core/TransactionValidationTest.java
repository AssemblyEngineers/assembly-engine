package org.assemblyengine.sync.core;

import static org.assemblyengine.sync.core.TransactionTestSupport.unit;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import org.assemblyengine.sync.core.game.ChunkRecord;
import org.assemblyengine.sync.protocol.Box;
import org.assemblyengine.sync.protocol.Cell;
import org.assemblyengine.sync.protocol.ChunkPos;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Info;
import org.assemblyengine.sync.protocol.Place;
import org.assemblyengine.sync.protocol.Position;
import org.assemblyengine.sync.protocol.Progress;
import org.assemblyengine.sync.protocol.Refusal;
import org.assemblyengine.sync.protocol.RefusalCode;
import org.assemblyengine.sync.protocol.Route;
import org.assemblyengine.sync.protocol.ScratchBox;
import org.assemblyengine.sync.protocol.TransactionRequest;
import org.assemblyengine.sync.protocol.TransactionState;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/// Pins the validation of `POST /v1/transactions` before the first write: every refusal, its code,
/// its places and the order the contract lists them in, and that a refusal changes nothing and
/// reserves no key. It also pins the acceptance that follows: the 202, and the 500 and the free key
/// when the request cannot be made durable.
class TransactionValidationTest {
  private static final String KEY = "site-a:apply:0001";

  private static Refusal refusalOf(Reply reply) {
    return Fixtures.refusal(reply, Route.CREATE_TRANSACTION);
  }

  private static TransactionRequest oneCell(long x, long y, long z) {
    return TxFixtures.request(KEY, List.of(unit(TxFixtures.over(x, y, z, TxFixtures.DIRT))));
  }

  private static TransactionRequest withCells(Cell... cells) {
    return TxFixtures.request(KEY, List.of(unit(cells)));
  }

  private static List<Place> cells(long... coordinates) {
    var places = new ArrayList<Place>();
    for (int i = 0; i < coordinates.length; i += 3) {
      places.add(
          new Place.AtCell(new Position(coordinates[i], coordinates[i + 1], coordinates[i + 2])));
    }
    return places;
  }

  /// The 202 with the queued state.
  @Test
  void acceptsAValidRequestWith202AndTheQueuedState() {
    try (var mod = Harness.over(TxFixtures.game())) {
      TransactionRequest request =
          TxFixtures.request(
              KEY,
              List.of(
                  unit(
                      TxFixtures.over(1, 2, 3, TxFixtures.DIRT),
                      TxFixtures.over(2, 2, 3, TxFixtures.DIRT)),
                  unit(TxFixtures.over(3, 2, 3, TxFixtures.DIRT))));

      Reply reply = mod.post(request);

      var queued =
          new TransactionState(KEY, TxFixtures.recorded(request), 3, 0, new Progress.Queued());
      assertEquals(202, reply.status());
      assertEquals(new String(queued.toBytes(), StandardCharsets.UTF_8), reply.body());
      assertEquals(queued, mod.state(KEY));
    }
  }

  @Test
  void validationUsesTheFirstMatchingDimensionInServerOrder() {
    var game =
        TxFixtures.game()
            .withDimensions(
                new Info.Dimension(TxFixtures.WORLD, 0, 16),
                new Info.Dimension(TxFixtures.WORLD, 16, 16));
    try (var mod = Harness.over(game)) {
      Reply reply = mod.post(withCells(TxFixtures.over(1, 20, 1, TxFixtures.DIRT)));

      Refusal refusal = refusalOf(reply);
      assertEquals(422, reply.status());
      assertEquals(RefusalCode.INVALID_CELLS, refusal.code());
      assertEquals(cells(1, 20, 1), refusal.places());
    }
  }

  @Test
  void aBodyOverTheLimitIsRefusedBeforeItIsRead() {
    try (var mod = Harness.over(TxFixtures.game())) {
      byte[] body = new byte[TransactionRoutes.MAX_BODY_BYTES + 1];

      Reply reply = mod.post(body);

      assertEquals(413, reply.status());
      assertEquals(RefusalCode.BODY_TOO_LARGE, refusalOf(reply).code());
    }
  }

  /// 64 MiB is not too large.
  @Test
  void aBodyOfExactlyTheLimitIsReadAndRefusedForWhatItHolds() {
    try (var mod = Harness.over(TxFixtures.game())) {
      byte[] body = new byte[TransactionRoutes.MAX_BODY_BYTES];
      Arrays.fill(body, (byte) ' ');

      Reply reply = mod.post(body);

      assertEquals(400, reply.status());
      assertEquals(RefusalCode.INVALID_JSON, refusalOf(reply).code());
    }
  }

  @Test
  void aBodyThatIsNotCanonicalJsonIsRefusedInvalidJson() {
    try (var mod = Harness.over(TxFixtures.game())) {
      byte[] body =
          (new String(oneCell(1, 1, 1).toBytes(), StandardCharsets.UTF_8) + "\n")
              .getBytes(StandardCharsets.UTF_8);

      Reply reply = mod.post(body);

      assertEquals(400, reply.status());
      assertEquals(RefusalCode.INVALID_JSON, refusalOf(reply).code());
    }
  }

  @Test
  void aBodyThatBreaksTheSchemasIsRefusedInvalidMembersAndNamesTheMember() {
    try (var mod = Harness.over(TxFixtures.game())) {
      String body = new String(oneCell(1, 1, 1).toBytes(), StandardCharsets.UTF_8);
      byte[] spaced = body.replace("site-a:apply:0001", "site a").getBytes(StandardCharsets.UTF_8);

      Reply reply = mod.post(spaced);

      Refusal refusal = refusalOf(reply);
      assertEquals(400, reply.status());
      assertEquals(RefusalCode.INVALID_MEMBERS, refusal.code());
      assertEquals(List.of(new Place.Member("/key")), refusal.places());
    }
  }

  /// An unknown parameter.
  @Test
  void aRequestWithAParameterIsRefusedInvalidMembers() {
    try (var mod = Harness.over(TxFixtures.game())) {
      var request =
          new Request(
              "POST",
              "/v1/transactions",
              "x=1",
              "Bearer " + Fixtures.KEY,
              ByteBuffer.wrap(oneCell(1, 1, 1).toBytes()));

      Reply reply = mod.routes.handle(request);

      assertEquals(RefusalCode.INVALID_MEMBERS, refusalOf(reply).code());
      assertEquals(List.of(new Place.Parameter("x")), refusalOf(reply).places());
    }
  }

  @Test
  void aRequestWithoutTheKeyIsRefusedAndReadsNothing() {
    var game = TxFixtures.game();
    try (var mod = Harness.over(game)) {
      var request =
          new Request(
              "POST", "/v1/transactions", "", "", ByteBuffer.wrap(oneCell(1, 1, 1).toBytes()));

      Reply reply = mod.routes.handle(request);

      assertEquals(401, reply.status());
      assertEquals(List.of(), game.questions());
      assertEquals(404, mod.get(Harness.idOf(KEY)).status());
    }
  }

  @Test
  void aRequestOfMoreCellsThanATransactionMayHoldIsRefusedAndNamesTheUnits() {
    // The same cell is shared, so the request is built in a moment; it is refused for its count
    // alone, before anything else about it is looked at.
    Cell cell = TxFixtures.over(0, 0, 0, TxFixtures.DIRT);
    List<Cell> full = Collections.nCopies(4096, cell);
    var units = new ArrayList<List<Cell>>();
    long cells = 0;
    while (cells + 4096 <= Validation.MAX_CELLS) {
      units.add(full);
      cells += 4096;
    }
    units.add(Collections.nCopies((int) (Validation.MAX_CELLS - cells), cell));
    TransactionRequest atTheLimit = TxFixtures.request(KEY, units);
    units.add(List.of(cell));
    TransactionRequest overTheLimit = TxFixtures.request(KEY, units);

    assertEquals(2_000_000, atTheLimit.cellCount());
    assertTrue(Validation.tooManyCells(atTheLimit).isEmpty());
    Reply reply = Validation.tooManyCells(overTheLimit).orElseThrow();
    assertEquals(422, reply.status());
    assertEquals(RefusalCode.TOO_MANY_CELLS, refusalOf(reply).code());
    assertEquals(List.of(new Place.Member("/units")), refusalOf(reply).places());
  }

  // A unit of one cell in each of its chunks, the first at block x `from`, one chunk apart in x.
  // Its reach is two chunks deep in z and one chunk longer in x than the row of its cells.
  private static List<Cell> spread(long from, int chunks) {
    var unit = new ArrayList<Cell>();
    for (int i = 0; i < chunks; i++) {
      unit.add(TxFixtures.over(from + 16L * i, 64, 8, TxFixtures.DIRT));
    }
    return unit;
  }

  // A unit of cells at the centers of a grid of chunks, `across` in x from chunk `cx` and
  // `along` in z from chunk 0, at two heights. A cell at a chunk's center reaches that chunk and
  // the next one in x and in z, so the reach is a grid one wider each way.
  private static List<Cell> centers(long cx, int across, int along) {
    var unit = new ArrayList<Cell>();
    for (int y = 64; y <= 65; y++) {
      for (int j = 0; j < along; j++) {
        for (int i = 0; i < across; i++) {
          unit.add(TxFixtures.over(16 * (cx + i) + 8, y, 16L * j + 8, TxFixtures.DIRT));
        }
      }
    }
    return unit;
  }

  /// A unit's reach may hold 1,024 chunks, however many cells it has, and not 1,025. The reach
  /// counts the neighbor chunks: 31 by 31 chunks of cells reach 32 by 32, and 24 by 40 reach 25 by
  /// 41, which is 1,025. A reach is clipped to the range of `ChunkCoordinate`, so 32 by 31 chunks
  /// of cells at the edge of that range reach only 32 by 32, and cells that all lie beyond it reach
  /// none, before they are checked against the dimension.
  @Test
  void aUnitWhoseReachHoldsMoreChunksThanATransactionRetainsIsRefusedAndNamed() {
    List<Cell> atTheLimit = centers(0, 31, 31);
    List<Cell> atTheEdge = centers(SnapshotReader.MAX_COORDINATE - 31, 32, 31);
    List<Cell> beyond = spread(40_000_000, 1025);
    List<Cell> narrow = unit(TxFixtures.over(0, 66, 0, TxFixtures.DIRT));
    TransactionRequest accepted =
        TxFixtures.request(KEY, List.of(narrow, atTheLimit, atTheEdge, beyond));
    TransactionRequest request =
        TxFixtures.request(
            KEY, List.of(narrow, atTheLimit, centers(0, 24, 40), centers(0, 32, 32)));

    assertEquals(1024, Chunks.countReachOfUnit(atTheLimit));
    assertEquals(1024, Chunks.countReachOfUnit(atTheEdge));
    assertEquals(0, Chunks.countReachOfUnit(beyond));
    assertEquals(1025, Chunks.countReachOfUnit(centers(0, 24, 40)));
    assertTrue(Validation.tooManyChunks(accepted).isEmpty());
    Reply reply = Validation.tooManyChunks(request).orElseThrow();
    assertEquals(422, reply.status());
    assertEquals(RefusalCode.TOO_MANY_CHUNKS, refusalOf(reply).code());
    assertEquals(
        List.of(new Place.Member("/units/2"), new Place.Member("/units/3")),
        refusalOf(reply).places());
  }

  /// The reach of `TransactionRequest`: a cell in the lower half of its chunk along x or z reaches
  /// the chunk before it along that axis, and one in the upper half the chunk after it, so a cell
  /// reaches 4 chunks and 256 cells at most 1,024, which validation need not count.
  @Test
  void aCellReachesTheChunksWithin8OfItAlongXAndZ() {
    assertEquals(
        List.of(new ChunkPos(-1, -1), new ChunkPos(0, -1), new ChunkPos(-1, 0), new ChunkPos(0, 0)),
        List.copyOf(Chunks.reachOfUnit(unit(TxFixtures.over(0, 64, 0, TxFixtures.DIRT)))));
    assertEquals(
        List.of(new ChunkPos(-1, -1), new ChunkPos(0, -1), new ChunkPos(-1, 0), new ChunkPos(0, 0)),
        List.copyOf(Chunks.reachOfUnit(unit(TxFixtures.over(7, 64, 7, TxFixtures.DIRT)))));
    assertEquals(
        List.of(new ChunkPos(0, 0), new ChunkPos(1, 0), new ChunkPos(0, 1), new ChunkPos(1, 1)),
        List.copyOf(Chunks.reachOfUnit(unit(TxFixtures.over(8, 64, 8, TxFixtures.DIRT)))));
    assertEquals(
        List.of(new ChunkPos(0, 0), new ChunkPos(1, 0), new ChunkPos(0, 1), new ChunkPos(1, 1)),
        List.copyOf(Chunks.reachOfUnit(unit(TxFixtures.over(15, 64, 15, TxFixtures.DIRT)))));
    assertEquals(
        List.of(
            new ChunkPos(-2, -2), new ChunkPos(-1, -2), new ChunkPos(-2, -1), new ChunkPos(-1, -1)),
        List.copyOf(Chunks.reachOfUnit(unit(TxFixtures.over(-16, 64, -16, TxFixtures.DIRT)))));
    var apart = new ArrayList<Cell>();
    for (int i = 0; i < 256; i++) {
      apart.add(TxFixtures.over(64L * i, 64, 64L * i, TxFixtures.DIRT));
    }
    assertEquals(1024, Chunks.countReachOfUnit(apart));
    assertTrue(Validation.tooManyChunks(TxFixtures.request(KEY, List.of(apart))).isEmpty());
    apart.add(TxFixtures.over(64L * 256, 64, 64L * 256, TxFixtures.DIRT));
    Reply reply = Validation.tooManyChunks(TxFixtures.request(KEY, List.of(apart))).orElseThrow();
    assertEquals(List.of(new Place.Member("/units/0")), refusalOf(reply).places());
  }

  /// The route refuses the unit before it asks the server anything, and the refusal reserves no
  /// key.
  @Test
  void theRouteRefusesAUnitInTooManyChunksWithoutAskingTheServer() {
    var game = TxFixtures.game();
    try (var mod = Harness.over(game)) {
      Reply reply = mod.post(TxFixtures.request(KEY, List.of(spread(0, 1025))));

      assertEquals(422, reply.status());
      assertEquals(RefusalCode.TOO_MANY_CHUNKS, refusalOf(reply).code());
      assertEquals(List.of(new Place.Member("/units/0")), refusalOf(reply).places());
      assertEquals(List.of(), game.questions());
      assertEquals(404, mod.get(Harness.idOf(KEY)).status());
    }
  }

  @Test
  void aRequestIsExpiredOnceTheGameTimeIsPastItsLastTick() {
    TransactionRequest request = TxFixtures.until(oneCell(1, 1, 1), 5000);

    assertTrue(Validation.expired(request, 4999).isEmpty());
    assertTrue(Validation.expired(request, 5000).isEmpty());
    Reply reply = Validation.expired(request, 5001).orElseThrow();
    assertEquals(422, reply.status());
    assertEquals(RefusalCode.REQUEST_EXPIRED, refusalOf(reply).code());
    assertEquals(List.of(new Place.Member("/not_after_tick")), refusalOf(reply).places());
  }

  @Test
  void anExpiredRequestIsRefusedByTheRoute() {
    try (var mod = Harness.over(TxFixtures.game())) {
      Reply reply = mod.post(TxFixtures.until(oneCell(1, 1, 1), 5));

      assertEquals(RefusalCode.REQUEST_EXPIRED, refusalOf(reply).code());
    }
  }

  @Test
  void aDimensionTheServerLacksIsRefusedAndNamesTheMember() {
    try (var mod = Harness.over(TxFixtures.game())) {
      var request =
          new TransactionRequest(
              KEY, "example:moon", TxFixtures.FAR, Map.of(), oneCell(1, 1, 1).units());

      Reply reply = mod.post(request);

      assertEquals(422, reply.status());
      assertEquals(RefusalCode.UNKNOWN_DIMENSION, refusalOf(reply).code());
      assertEquals(List.of(new Place.Member("/dimension")), refusalOf(reply).places());
    }
  }

  static List<Arguments> cellsOutsideTheDimension() {
    return List.of(
        Arguments.of("below the lowest layer", 5L, -1L, 5L),
        Arguments.of("at the height of the dimension", 5L, 256L, 5L),
        Arguments.of("far above", 5L, 4000L, 5L),
        Arguments.of("past the last chunk in x", 30_000_016L, 5L, 5L),
        // -30,000,001 lies in chunk -1,875,001, one past the range, at its column nearest 0.
        Arguments.of("past the first chunk in z", 5L, 5L, -30_000_001L));
  }

  /// A position outside the dimension.
  @ParameterizedTest(name = "{0}")
  @MethodSource("cellsOutsideTheDimension")
  void aCellOutsideTheDimensionIsRefusedInvalidCells(String name, long x, long y, long z) {
    try (var mod = Harness.over(TxFixtures.game())) {
      Reply reply = mod.post(oneCell(x, y, z));

      assertEquals(422, reply.status());
      assertEquals(RefusalCode.INVALID_CELLS, refusalOf(reply).code());
      assertEquals(cells(x, y, z), refusalOf(reply).places());
    }
  }

  /// The height is `min_y` up to, not including, `min_y` and `height` together.
  @Test
  void theFirstAndLastLayerOfTheDimensionAreInside() {
    try (var mod = Harness.over(TxFixtures.game())) {
      Reply reply =
          mod.post(
              withCells(
                  TxFixtures.over(5, 0, 5, TxFixtures.DIRT),
                  TxFixtures.over(5, 255, 5, TxFixtures.DIRT)));

      assertEquals(202, reply.status());
    }
  }

  /// The edge of the chunk coordinates.
  @Test
  void aCellInTheLastChunkThatCanBeNamedIsInsideButItsChunkIsNotAvailable() {
    try (var mod = Harness.over(TxFixtures.game())) {
      Reply reply = mod.post(oneCell(30_000_015, 5, 5));

      Refusal refusal = refusalOf(reply);
      assertEquals(RefusalCode.CHUNK_UNAVAILABLE, refusal.code());
      assertEquals(List.of(new Place.InChunk(new ChunkPos(1_875_000, 0))), refusal.places());
    }
  }

  /// A position that appears twice.
  @Test
  void aPositionTwiceIsRefusedAtItsSecondOccurrenceWhetherInTheUnitOrAnother() {
    try (var mod = Harness.over(TxFixtures.game())) {
      TransactionRequest request =
          TxFixtures.request(
              KEY,
              List.of(
                  unit(
                      TxFixtures.over(1, 1, 1, TxFixtures.DIRT),
                      TxFixtures.over(2, 1, 1, TxFixtures.DIRT),
                      TxFixtures.over(1, 1, 1, new Content.Plain("example:ghost", Map.of()))),
                  unit(TxFixtures.over(2, 1, 1, TxFixtures.AIR))));

      Reply reply = mod.post(request);

      Refusal refusal = refusalOf(reply);
      assertEquals(RefusalCode.INVALID_CELLS, refusal.code());
      assertEquals(cells(1, 1, 1, 2, 1, 1), refusal.places());
      assertEquals("A cell position appears more than once.", refusal.message());
    }
  }

  static List<Arguments> contentsTheRegistryDoesNotHold() {
    String empty = new TxFixtures.Payload().build();
    String rooted = new TxFixtures.Payload().number("x", 1).build();
    var stairsMissing = new Content.Plain("minecraft:oak_stairs", Map.of("facing", "north"));
    var stairsExtra =
        new Content.Plain(
            "minecraft:oak_stairs",
            Map.of("facing", "north", "half", "top", "waterlogged", "true"));
    return List.of(
        Arguments.of("a block the registry lacks", new Content.Plain("example:ghost", Map.of())),
        Arguments.of("a property missing", stairsMissing),
        Arguments.of("a property the block lacks", stairsExtra),
        Arguments.of("a value the property lacks", TxFixtures.grass("maybe")),
        Arguments.of(
            "a payload on a block with no block entity",
            new Content.WithPayload("minecraft:stone", Map.of(), empty)),
        Arguments.of(
            "no payload on a block with a block entity",
            new Content.Plain("minecraft:chest", Map.of("facing", "north"))),
        Arguments.of("a payload that is not NBT", TxFixtures.chest("AAAA")),
        Arguments.of(
            "a payload with a tag at the root that a payload lacks", TxFixtures.chest(rooted)));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("contentsTheRegistryDoesNotHold")
  void aContentThatDoesNotHoldForTheRegistryIsRefusedInWriteAndInExpect(
      String name, Content content) {
    try (var mod = Harness.over(TxFixtures.game())) {
      Reply inWrite = mod.post(withCells(TxFixtures.over(1, 1, 1, content)));
      Reply inExpect = mod.post(withCells(TxFixtures.cell(1, 1, 1, content, TxFixtures.DIRT)));

      assertEquals(RefusalCode.INVALID_CELLS, refusalOf(inWrite).code());
      assertEquals(cells(1, 1, 1), refusalOf(inWrite).places());
      assertEquals(RefusalCode.INVALID_CELLS, refusalOf(inExpect).code());
      assertEquals(cells(1, 1, 1), refusalOf(inExpect).places());
    }
  }

  @Test
  void aChestWithAWellFormedPayloadHoldsForTheRegistry() {
    try (var mod = Harness.over(TxFixtures.game())) {
      String payload = new TxFixtures.Payload().number("Lock", 1).build();

      Reply reply = mod.post(withCells(TxFixtures.over(1, 1, 1, TxFixtures.chest(payload))));

      assertEquals(202, reply.status());
    }
  }

  @Test
  void everyInvalidCellIsAPlaceOnceInTheOrderTheRequestNamesThem() {
    try (var mod = Harness.over(TxFixtures.game())) {
      Content ghost = new Content.Plain("example:ghost", Map.of());
      TransactionRequest request =
          TxFixtures.request(
              KEY,
              List.of(
                  unit(
                      TxFixtures.over(9, 1, 1, TxFixtures.DIRT),
                      // Two things wrong with this cell, yet one place.
                      TxFixtures.over(1, 999, 1, ghost),
                      TxFixtures.over(3, 1, 1, ghost)),
                  unit(TxFixtures.over(2, 1, 1, ghost))));

      Reply reply = mod.post(request);

      assertEquals(RefusalCode.INVALID_CELLS, refusalOf(reply).code());
      assertEquals(cells(1, 999, 1, 3, 1, 1, 2, 1, 1), refusalOf(reply).places());
      assertEquals("A cell is outside the dimension.", refusalOf(reply).message());
    }
  }

  @Test
  void aRefusalListsTheFirst64PlacesAndCountsTheRest() {
    try (var mod = Harness.over(TxFixtures.game())) {
      var bad = new ArrayList<Cell>();
      for (int i = 0; i < 70; i++) {
        bad.add(TxFixtures.over(i, 300, 0, TxFixtures.DIRT));
      }

      Reply reply = mod.post(TxFixtures.request(KEY, List.of(bad)));

      Refusal refusal = refusalOf(reply);
      assertEquals(64, refusal.places().size());
      assertEquals(new Place.AtCell(new Position(0, 300, 0)), refusal.places().get(0));
      assertEquals(new Place.AtCell(new Position(63, 300, 0)), refusal.places().get(63));
      assertEquals(6, refusal.unlisted());
    }
  }

  private static Guards protecting(long x1, long y1, long z1, long x2, long y2, long z2) {
    var box = new Box(TxFixtures.WORLD, new Position(x1, y1, z1), new Position(x2, y2, z2));
    return new Guards(List.of(box), ScratchBox.Absent.NONE);
  }

  @Test
  void aCellInAProtectionIsRefusedAndEveryProtectedCellIsAPlace() {
    var guards = protecting(10, 64, 10, 11, 65, 10);
    try (var mod = Harness.over(TxFixtures.game(), guards, Transactions.STALL)) {
      TransactionRequest request =
          withCells(
              TxFixtures.over(9, 64, 10, TxFixtures.DIRT),
              TxFixtures.over(10, 64, 10, TxFixtures.DIRT),
              TxFixtures.over(11, 65, 10, TxFixtures.DIRT),
              TxFixtures.over(12, 64, 10, TxFixtures.DIRT),
              TxFixtures.over(10, 66, 10, TxFixtures.DIRT),
              TxFixtures.over(10, 64, 11, TxFixtures.DIRT));

      Reply reply = mod.post(request);

      assertEquals(422, reply.status());
      assertEquals(RefusalCode.PROTECTED, refusalOf(reply).code());
      assertEquals(cells(10, 64, 10, 11, 65, 10), refusalOf(reply).places());
    }
  }

  @Test
  void aProtectionOfAnotherDimensionProtectsNothingHere() {
    var box = new Box(FakeGame.NETHER, new Position(0, 0, 0), new Position(100, 100, 100));
    var guards = new Guards(List.of(box), ScratchBox.Absent.NONE);
    FakeGame game =
        TxFixtures.game()
            .withDimensions(TxFixtures.overworld(), new Info.Dimension(FakeGame.NETHER, 0, 256));
    try (var mod = Harness.over(game, guards, Transactions.STALL)) {
      Reply reply = mod.post(oneCell(10, 64, 10));

      assertEquals(202, reply.status());
    }
  }

  /// A plan transaction with cells in the scratch box.
  @Test
  void aCellInTheScratchBoxIsRefusedScratchRegion() {
    var scratch = new Box(TxFixtures.WORLD, new Position(0, 0, 0), new Position(15, 15, 15));
    var guards = new Guards(List.of(), scratch);
    try (var mod = Harness.over(TxFixtures.game(), guards, Transactions.STALL)) {
      Reply reply =
          mod.post(
              withCells(
                  TxFixtures.over(16, 5, 5, TxFixtures.DIRT),
                  TxFixtures.over(15, 15, 15, TxFixtures.DIRT),
                  TxFixtures.over(0, 0, 0, TxFixtures.DIRT)));

      assertEquals(422, reply.status());
      assertEquals(RefusalCode.SCRATCH_REGION, refusalOf(reply).code());
      assertEquals(cells(15, 15, 15, 0, 0, 0), refusalOf(reply).places());
    }
  }

  /// The info names the box the server refuses a plan transaction.
  @Test
  void theInfoReportsTheScratchBoxTheServerRefuses() {
    var scratch = new Box(TxFixtures.WORLD, new Position(0, 0, 0), new Position(15, 15, 15));
    var guards = new Guards(List.of(), scratch);
    try (var mod = Harness.over(TxFixtures.game(), guards, Transactions.STALL)) {
      Reply reply = mod.routes.handle(Fixtures.get("/v1/info"));

      assertTrue(
          reply
              .body()
              .contains(
                  "\"scratch_box\":{\"dimension\":\"minecraft:overworld\",\"max\":[15,15,15],\"min\":[0,0,0]}"),
          reply.body());
    }
  }

  @Test
  void aChunkWithAnUnreadyNeighborIsRefusedChunkUnavailable() {
    var game = TxFixtures.game().chunk(TxFixtures.WORLD, 1, 0, ChunkRecord.ABSENT);
    try (var mod = Harness.over(game)) {
      Reply reply = mod.post(oneCell(5, 5, 5));

      assertEquals(422, reply.status());
      assertEquals(RefusalCode.CHUNK_UNAVAILABLE, refusalOf(reply).code());
      assertEquals(List.of(new Place.InChunk(new ChunkPos(0, 0))), refusalOf(reply).places());
    }
  }

  @Test
  void aChunkWhoseCellsDoNotDecodeIsRefusedAndTheChunksComeInTheOrderTheRequestNamesThem() {
    var game = TxFixtures.game().undecodable(2, 2).undecodable(0, 0);
    try (var mod = Harness.over(game)) {
      Reply reply =
          mod.post(
              withCells(
                  TxFixtures.over(2 * 16, 5, 2 * 16, TxFixtures.DIRT),
                  TxFixtures.over(5, 5, 5, TxFixtures.DIRT),
                  TxFixtures.over(2 * 16 + 1, 5, 2 * 16, TxFixtures.DIRT)));

      assertEquals(
          List.of(new Place.InChunk(new ChunkPos(2, 2)), new Place.InChunk(new ChunkPos(0, 0))),
          refusalOf(reply).places());
    }
  }

  @Test
  void aChunkWithNoSavedRecordIsRefusedToo() {
    try (var mod = Harness.over(TxFixtures.game())) {
      Reply reply = mod.post(oneCell(10 * 16, 5, 10 * 16));

      assertEquals(RefusalCode.CHUNK_UNAVAILABLE, refusalOf(reply).code());
      assertEquals(List.of(new Place.InChunk(new ChunkPos(10, 10))), refusalOf(reply).places());
    }
  }

  @Test
  void aSecondTransactionWhileOneIsActiveIsRefused409AndNamesNoPlace() {
    try (var mod = Harness.over(TxFixtures.game())) {
      mod.post(
          TxFixtures.request(
              "site-a:apply:0001", List.of(unit(TxFixtures.over(1, 1, 1, TxFixtures.DIRT)))));

      Reply reply =
          mod.post(
              TxFixtures.request(
                  "site-a:apply:0002", List.of(unit(TxFixtures.over(2, 1, 1, TxFixtures.DIRT)))));

      assertEquals(409, reply.status());
      assertEquals(RefusalCode.TRANSACTION_ACTIVE, refusalOf(reply).code());
      assertEquals(List.of(), refusalOf(reply).places());
      assertEquals(404, mod.get(Harness.idOf("site-a:apply:0002")).status());
    }
  }

  @Test
  void aKeyThatWasAcceptedIsRefusedKeyUsedAndNamesTheMember() {
    try (var mod = Harness.over(TxFixtures.game())) {
      TransactionRequest request = oneCell(1, 1, 1);
      mod.post(request);

      Reply reply = mod.post(request);

      assertEquals(409, reply.status());
      assertEquals(RefusalCode.KEY_USED, refusalOf(reply).code());
      assertEquals(List.of(new Place.Member("/key")), refusalOf(reply).places());
    }
  }

  /// The order is the mod's own choice, as the contract gives none.
  @Test
  void aKeyUsedIsRefusedBeforeTheBusyOneAndBeforeAnythingAboutTheCells() {
    try (var mod = Harness.over(TxFixtures.game())) {
      mod.post(oneCell(1, 1, 1));

      Reply sameKeyBadCell = mod.post(oneCell(1, 9999, 1));

      assertEquals(RefusalCode.KEY_USED, refusalOf(sameKeyBadCell).code());
    }
  }

  @Test
  void aRequestIsAcceptedInTheLastTickItNames() {
    var game = TxFixtures.game();
    try (var mod = Harness.over(game)) {
      TransactionRequest request = TxFixtures.until(oneCell(1, 1, 1), 5000);
      // Each server task is a tick, so the acceptance runs in tick 5000.
      game.at(4999);

      Transactions.Acceptance acceptance =
          game.onServerThread(() ->
              mod.transactions.accept(
                  request, TxFixtures.fingerprint(request), Execution.cellsOf(request)));

      assertTrue(acceptance instanceof Transactions.Accepted, String.valueOf(acceptance));
    }
  }

  @Test
  void acceptanceChecksTheKeyAndTheServerAgainInTheTaskThatReservesTheKey() {
    var game = TxFixtures.game();
    try (var mod = Harness.over(game)) {
      TransactionRequest first = oneCell(1, 1, 1);
      TransactionRequest other =
          TxFixtures.request(
              "site-a:apply:0002", List.of(unit(TxFixtures.over(2, 1, 1, TxFixtures.DIRT))));

      // Two requests that both passed the checks before either was accepted: the first wins.
      String firstBody = TxFixtures.fingerprint(first);
      var firstCells = Execution.cellsOf(first);
      var accepted =
          game.onServerThread(() -> mod.transactions.accept(first, firstBody, firstCells));
      var again = game.onServerThread(() -> mod.transactions.accept(first, firstBody, firstCells));
      var second =
          game.onServerThread(() ->
              mod.transactions.accept(
                  other, TxFixtures.fingerprint(other), Execution.cellsOf(other)));

      assertTrue(accepted instanceof Transactions.Accepted, String.valueOf(accepted));
      assertEquals(RefusalCode.KEY_USED, refusalOf(((Transactions.Refused) again).reply()).code());
      assertEquals(
          RefusalCode.TRANSACTION_ACTIVE,
          refusalOf(((Transactions.Refused) second).reply()).code());
    }
  }

  @Test
  void aRequestThatCannotBeMadeDurableIsAnsweredFaultAndAcceptedWhenSentAgain() {
    try (var mod = Harness.over(TxFixtures.game())) {
      mod.flush.failNext();

      Reply failed = mod.post(oneCell(1, 1, 1));
      Reply again = mod.post(oneCell(1, 1, 1));

      assertEquals(500, failed.status());
      assertEquals(RefusalCode.FAULT, refusalOf(failed).code());
      assertEquals(202, again.status());
    }
  }

  /// A journal that cannot cut a failed line off its file takes no more lines, so the server shuts
  /// down instead of answering every later request 500.
  @Test
  void aRequestWhoseLineCannotBeCutOffTheJournalIsAnsweredFaultAndShutsTheServerDown() {
    var game = TxFixtures.game();
    try (var mod = Harness.over(game)) {
      // The request's file takes its line and its directory entry; the queued line fails, and so
      // does the flush that would cut it off.
      mod.flush.failFlushes(false, false, true, true);

      Reply reply = mod.post(oneCell(1, 1, 1));

      assertEquals(500, reply.status());
      assertEquals(RefusalCode.FAULT, refusalOf(reply).code());
      assertTrue(game.shutDownRequested());
      assertEquals(404, mod.get(Harness.idOf(KEY)).status());
    }
  }

  @Test
  void aRequestWhoseJournalStallsIsAnsweredFaultAndShutsTheServerDown() {
    var game = TxFixtures.game();
    try (var mod = Harness.stallingAfter(game, Duration.ofMillis(100))) {
      mod.flush.holdNext();

      Reply reply = mod.post(oneCell(1, 1, 1));

      assertEquals(500, reply.status());
      assertTrue(game.shutDownRequested());
      assertEquals(404, mod.get(Harness.idOf(KEY)).status());
    }
  }

  @Test
  void aRequestIsRefusedAndReservesNoKeyWhenTheTickItIsAcceptedInIsPastItsLastTick() {
    var game = TxFixtures.game();
    try (var mod = Harness.over(game)) {
      TransactionRequest request = TxFixtures.until(oneCell(1, 1, 1), 5000);
      // The acceptance runs in tick 5001, though the validation before it passed.
      game.at(5000);

      Transactions.Acceptance acceptance =
          game.onServerThread(() ->
              mod.transactions.accept(
                  request, TxFixtures.fingerprint(request), Execution.cellsOf(request)));

      assertTrue(acceptance instanceof Transactions.Refused, String.valueOf(acceptance));
      assertEquals(
          RefusalCode.REQUEST_EXPIRED,
          refusalOf(((Transactions.Refused) acceptance).reply()).code());
      assertEquals(404, mod.get(Harness.idOf(KEY)).status());
    }
  }

  static List<Arguments> twoFaultsInTheContractsOrder() {
    Content ghost = new Content.Plain("example:ghost", Map.of());
    var protectedBox = protecting(0, 0, 0, 1000, 255, 1000);
    var scratchBox =
        new Guards(
            List.of(),
            new Box(TxFixtures.WORLD, new Position(0, 0, 0), new Position(1000, 255, 1000)));
    var both =
        new Guards(
            protectedBox.protections(),
            new Box(TxFixtures.WORLD, new Position(0, 0, 0), new Position(1000, 255, 1000)));
    return List.of(
        Arguments.of(
            "expired before unknown dimension",
            new TransactionRequest(KEY, "example:moon", 0, Map.of(), oneCell(1, 1, 1).units()),
            Guards.NONE,
            RefusalCode.REQUEST_EXPIRED),
        Arguments.of(
            "unknown dimension before invalid cells",
            new TransactionRequest(
                KEY,
                "example:moon",
                TxFixtures.FAR,
                Map.of(),
                withCells(TxFixtures.over(1, 999, 1, ghost)).units()),
            Guards.NONE,
            RefusalCode.UNKNOWN_DIMENSION),
        Arguments.of(
            "invalid cells before protected",
            withCells(
                TxFixtures.over(1, 999, 1, TxFixtures.DIRT),
                TxFixtures.over(5, 5, 5, TxFixtures.DIRT)),
            protectedBox,
            RefusalCode.INVALID_CELLS),
        Arguments.of(
            "protected before the scratch box", oneCell(5, 5, 5), both, RefusalCode.PROTECTED),
        Arguments.of(
            "scratch box before chunk unavailable",
            oneCell(5, 5, 5),
            scratchBox,
            RefusalCode.SCRATCH_REGION));
  }

  /// The order of the refusals the contract lists.
  @ParameterizedTest(name = "{0}")
  @MethodSource("twoFaultsInTheContractsOrder")
  void aRequestThatBreaksTwoRulesIsRefusedForTheFirstTheContractLists(
      String name, TransactionRequest request, Guards guards, RefusalCode expected) {
    // Every case's chunks are unavailable too, so the later rules would also refuse it.
    var game = TxFixtures.game().chunk(TxFixtures.WORLD, 1, 0, ChunkRecord.ABSENT);
    try (var mod = Harness.over(game, guards, Transactions.STALL)) {
      Reply reply = mod.post(request);

      assertEquals(expected, refusalOf(reply).code());
    }
  }

  @Test
  void aRefusedRequestChangesNothingAndReservesNoKey() {
    var game = TxFixtures.game();
    try (var mod = Harness.over(game)) {
      TransactionRequest bad = oneCell(1, 9999, 1);
      TransactionRequest good = oneCell(1, 5, 1);

      Reply refused = mod.post(bad);
      Reply accepted = mod.post(good);

      assertEquals(422, refused.status());
      assertEquals(202, accepted.status());
      assertEquals(List.of(), game.writes());
    }
  }

  @Test
  void aRefusalForAnExpiredRequestAlsoReservesNoKeyAndNoServer() {
    try (var mod = Harness.over(TxFixtures.game())) {
      Reply expired = mod.post(TxFixtures.until(oneCell(1, 5, 1), 1));
      Reply fresh = mod.post(oneCell(1, 5, 1));

      assertEquals(RefusalCode.REQUEST_EXPIRED, refusalOf(expired).code());
      assertEquals(202, fresh.status());
    }
  }

  /// The order is the mod's own choice, as the contract gives none.
  @Test
  void aBusyServerRefusesBeforeItLooksAtTheCells() {
    try (var mod = Harness.over(TxFixtures.game())) {
      mod.post(oneCell(1, 1, 1));
      TransactionRequest other =
          TxFixtures.request(
              "site-a:apply:0002", List.of(unit(TxFixtures.over(1, 9999, 1, TxFixtures.DIRT))));

      Reply reply = mod.post(other);

      assertEquals(RefusalCode.TRANSACTION_ACTIVE, refusalOf(reply).code());
    }
  }
}
