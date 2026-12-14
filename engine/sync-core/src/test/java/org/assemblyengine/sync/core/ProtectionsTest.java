package org.assemblyengine.sync.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.assemblyengine.sync.protocol.Box;
import org.assemblyengine.sync.protocol.Info;
import org.assemblyengine.sync.protocol.Parsed;
import org.assemblyengine.sync.protocol.Place;
import org.assemblyengine.sync.protocol.Position;
import org.assemblyengine.sync.protocol.ProtectionList;
import org.assemblyengine.sync.protocol.RefusalCode;
import org.assemblyengine.sync.protocol.Route;
import org.assemblyengine.sync.protocol.TransactionRequest;
import org.junit.jupiter.api.Test;

/// Pins `PUT /v1/protections` beyond its fixtures: that the lists of every site hold across a
/// restart and bind together, that a site's version is judged against its own list, the order in
/// which its refusals are checked, what a failed write leaves, that a transaction is checked
/// against the lists held when it is accepted rather than the ones held when it was validated, and
/// that an acceptance never waits for a list being made durable.
class ProtectionsTest {
  private static final String KEY = "site-a:apply:0001";
  private static final String QUARRY = "quarry";

  private static Box around(long x, long y, long z) {
    return new Box(TxFixtures.WORLD, new Position(x, y, z), new Position(x, y, z));
  }

  private static ProtectionList harbor(long version, Box... boxes) {
    return new ProtectionList(Harness.SITE, List.of(boxes), version);
  }

  private static ProtectionList quarry(long version, Box... boxes) {
    return new ProtectionList(QUARRY, List.of(boxes), version);
  }

  private static TransactionRequest oneCell(long x, long y, long z) {
    return TxFixtures.request(KEY, List.of(List.of(TxFixtures.over(x, y, z, TxFixtures.DIRT))));
  }

  private static RefusalCode refusedPut(Reply reply) {
    return Fixtures.refusal(reply, Route.PUT_PROTECTIONS).code();
  }

  private static RefusalCode refusedPost(Reply reply) {
    return Fixtures.refusal(reply, Route.CREATE_TRANSACTION).code();
  }

  private static long versionOf(Harness mod) {
    Reply reply = mod.routes.handle(Fixtures.get("/v1/info"));
    if (Info.read(reply.bytes()) instanceof Parsed.Accepted<Info> accepted) {
      return accepted.value().protectionVersion();
    }
    throw new AssertionError("the info is not valid: " + reply.body());
  }

  /// A server starts with no list at version 0, and answers a list it accepts with that list.
  @Test
  void aListReplacesTheEmptyOneAndIsAnsweredBack() {
    try (var mod = Harness.over(TxFixtures.game())) {
      var list = harbor(4, around(1, 1, 1));

      assertEquals(0, versionOf(mod));

      Reply reply = mod.put(list);

      assertEquals(200, reply.status());
      assertEquals(new String(list.toBytes(), StandardCharsets.UTF_8), reply.body());
      assertEquals(4, versionOf(mod));
    }
  }

  /// A server that restarts holds the list it last answered 200, and refuses a transaction into it.
  @Test
  void aListHoldsAcrossARestart() throws IOException {
    Path journal;
    try (var mod = Harness.over(TxFixtures.game())) {
      assertEquals(200, mod.put(harbor(7, around(1, 1, 1))).status());
      journal = mod.game.journalDirectory();
    }

    try (var mod = Harness.over(TxFixtures.game().journalIn(journal))) {
      Reply refused = mod.post(oneCell(1, 1, 1));

      assertEquals(7, versionOf(mod));
      assertEquals(422, refused.status());
      assertEquals(RefusalCode.PROTECTED, refusedPost(refused));
    }
  }

  /// A list file the mod did not write stops the mod from starting rather than starting it with
  /// protections it cannot trust.
  @Test
  void aListFileThatIsNotAListStopsTheModFromStarting() throws IOException {
    Path journal = Files.createTempDirectory("assembly-sync-journal");
    Files.writeString(journal.resolve(Protections.FILE), "{\"version\":1}");

    assertThrows(IOException.class, () -> Protections.open(journal, Journal::force));
  }

  /// A file that holds a list for a site twice, or out of order, is not one the mod wrote.
  @Test
  void aListFileWhoseSitesAreNotAscendingStopsTheModFromStarting() throws IOException {
    Path journal = Files.createTempDirectory("assembly-sync-journal");
    String list = "{\"protections\":[],\"site\":\"%s\",\"version\":1}";
    Files.writeString(
        journal.resolve(Protections.FILE),
        "{\"lists\":[" + list.formatted(QUARRY) + "," + list.formatted(Harness.SITE) + "]}");

    assertThrows(IOException.class, () -> Protections.open(journal, Journal::force));
  }

  /// A file that holds an inverted box under a later site is not trusted either.
  @Test
  void aListFileWithAnInvertedBoxOfAnySiteStopsTheModFromStarting() throws IOException {
    Path journal = Files.createTempDirectory("assembly-sync-journal");
    String box = "{\"dimension\":\"minecraft:overworld\",\"max\":[1,1,1],\"min\":[2,2,2]}";
    Files.writeString(
        journal.resolve(Protections.FILE),
        "{\"lists\":[{\"protections\":[],\"site\":\"a\",\"version\":1},"
            + "{\"protections\":["
            + box
            + "],\"site\":\"b\",\"version\":1}]}");

    assertThrows(IOException.class, () -> Protections.open(journal, Journal::force));
  }

  /// A version equal to the one held is stale, and so is a lower one.
  @Test
  void aVersionThatIsNotGreaterIsRefusedStaleVersion() {
    try (var mod = Harness.over(TxFixtures.game())) {
      assertEquals(200, mod.put(harbor(5)).status());

      Reply same = mod.put(harbor(5, around(1, 1, 1)));
      Reply lower = mod.put(harbor(4));

      assertEquals(409, same.status());
      assertEquals(RefusalCode.STALE_VERSION, refusedPut(same));
      assertEquals(
          List.of(new Place.Member("/version")),
          Fixtures.refusal(same, Route.PUT_PROTECTIONS).places());
      assertEquals(RefusalCode.STALE_VERSION, refusedPut(lower));
      assertEquals(5, versionOf(mod));
    }
  }

  /// A site that holds no list is at version 0, whatever version another site holds, so its first
  /// list is accepted below the other's version, and a version is stale only for its own site.
  @Test
  void aSitesVersionIsJudgedAgainstItsOwnList() {
    try (var mod = Harness.over(TxFixtures.game())) {
      assertEquals(200, mod.put(harbor(5, around(1, 1, 1))).status());

      Reply first = mod.put(quarry(1, around(9, 9, 9)));
      Reply again = mod.put(quarry(1));
      Reply next = mod.put(quarry(2));
      Reply harborNext = mod.put(harbor(6));

      assertEquals(200, first.status());
      assertEquals(RefusalCode.STALE_VERSION, refusedPut(again));
      assertEquals(200, next.status());
      assertEquals(200, harborNext.status());
    }
  }

  /// The info reports the greatest version among the lists, so a version one more than it is newer
  /// than the version of every site.
  @Test
  void theInfoReportsTheGreatestVersionOfAnySite() {
    try (var mod = Harness.over(TxFixtures.game())) {
      assertEquals(200, mod.put(harbor(5)).status());
      assertEquals(200, mod.put(quarry(2)).status());

      assertEquals(5, versionOf(mod));

      assertEquals(200, mod.put(quarry(6)).status());

      assertEquals(6, versionOf(mod));
    }
  }

  /// A site's request leaves the lists of the other sites as they are, and the cells of every
  /// site's list stay protected until that site replaces its own.
  @Test
  void theListsOfAllSitesProtectTogether() {
    try (var mod = Harness.over(TxFixtures.game())) {
      assertEquals(200, mod.put(harbor(1, around(1, 1, 1))).status());
      assertEquals(200, mod.put(quarry(1, around(9, 9, 9))).status());

      Reply harborCell = mod.post(oneCell(1, 1, 1));
      Reply quarryCell = mod.post(oneCell(9, 9, 9));

      assertEquals(RefusalCode.PROTECTED, refusedPost(harborCell));
      assertEquals(RefusalCode.PROTECTED, refusedPost(quarryCell));

      assertEquals(200, mod.put(quarry(2)).status());

      assertEquals(RefusalCode.PROTECTED, refusedPost(mod.post(oneCell(1, 1, 1))));
      assertEquals(202, mod.post(oneCell(9, 9, 9)).status());
    }
  }

  /// A server that restarts holds the list and version of every site.
  @Test
  void theListsOfAllSitesHoldAcrossARestart() throws IOException {
    Path journal;
    try (var mod = Harness.over(TxFixtures.game())) {
      assertEquals(200, mod.put(harbor(3, around(1, 1, 1))).status());
      assertEquals(200, mod.put(quarry(8, around(9, 9, 9))).status());
      journal = mod.game.journalDirectory();
    }

    try (var mod = Harness.over(TxFixtures.game().journalIn(journal))) {
      assertEquals(8, versionOf(mod));
      assertEquals(RefusalCode.PROTECTED, refusedPost(mod.post(oneCell(1, 1, 1))));
      assertEquals(RefusalCode.PROTECTED, refusedPost(mod.post(oneCell(9, 9, 9))));
      assertEquals(RefusalCode.STALE_VERSION, refusedPut(mod.put(harbor(3))));
      assertEquals(200, mod.put(harbor(4)).status());
    }
  }

  /// An inverted box in an unknown dimension is refused for the inverted box.
  @Test
  void anInvertedBoxIsRefusedBeforeAnUnknownDimension() {
    try (var mod = Harness.over(TxFixtures.game())) {
      var inverted = new Box("example:moon", new Position(2, 0, 0), new Position(1, 0, 0));

      Reply reply = mod.put(harbor(1, inverted));

      assertEquals(RefusalCode.INVALID_MEMBERS, refusedPut(reply));
      assertEquals(
          List.of(new Place.Member("/protections/0")),
          Fixtures.refusal(reply, Route.PUT_PROTECTIONS).places());
    }
  }

  /// An unknown dimension is refused before a stale version, and each box in one is named.
  @Test
  void anUnknownDimensionIsRefusedBeforeAStaleVersion() {
    try (var mod = Harness.over(TxFixtures.game())) {
      assertEquals(200, mod.put(harbor(5)).status());
      var moon = new Box("example:moon", new Position(0, 0, 0), new Position(1, 1, 1));

      Reply reply = mod.put(harbor(2, around(1, 1, 1), moon, moon));

      assertEquals(422, reply.status());
      assertEquals(RefusalCode.UNKNOWN_DIMENSION, refusedPut(reply));
      assertEquals(
          List.of(
              new Place.Member("/protections/1/dimension"),
              new Place.Member("/protections/2/dimension")),
          Fixtures.refusal(reply, Route.PUT_PROTECTIONS).places());
    }
  }

  /// While a transaction is active a list is refused, before its version is checked, and the lists
  /// held are unchanged.
  @Test
  void aListIsRefusedWhileATransactionIsActiveBeforeItsVersionIsChecked() {
    try (var mod = Harness.over(TxFixtures.game())) {
      assertEquals(200, mod.put(harbor(1)).status());
      assertEquals(202, mod.post(oneCell(1, 1, 1)).status());

      Reply stale = mod.put(harbor(1, around(1, 1, 1)));
      Reply newer = mod.put(harbor(2, around(1, 1, 1)));

      assertEquals(409, stale.status());
      assertEquals(RefusalCode.TRANSACTION_ACTIVE, refusedPut(stale));
      assertEquals(RefusalCode.TRANSACTION_ACTIVE, refusedPut(newer));
      assertEquals(1, versionOf(mod));
    }
  }

  /// A query parameter is refused after the body is known to be canonical, so a body that is not is
  /// refused for that instead.
  @Test
  void aParameterIsRefusedAfterTheBodyIsKnownToBeCanonical() {
    try (var mod = Harness.over(TxFixtures.game())) {
      byte[] list = harbor(1).toBytes();
      Reply withParameter =
          mod.routes.handle(
              new Request(
                  "PUT",
                  "/v1/protections",
                  "x=1",
                  "Bearer " + Fixtures.KEY,
                  ByteBuffer.wrap(list)));
      Reply notCanonical =
          mod.routes.handle(
              new Request(
                  "PUT",
                  "/v1/protections",
                  "x=1",
                  "Bearer " + Fixtures.KEY,
                  ByteBuffer.wrap(
                      "{ \"protections\":[],\"site\":\"harbor\",\"version\":1}"
                          .getBytes(StandardCharsets.UTF_8))));

      assertEquals(RefusalCode.INVALID_MEMBERS, refusedPut(withParameter));
      assertEquals(
          List.of(new Place.Parameter("x")),
          Fixtures.refusal(withParameter, Route.PUT_PROTECTIONS).places());
      assertEquals(RefusalCode.INVALID_JSON, refusedPut(notCanonical));
      assertEquals(0, versionOf(mod));
    }
  }

  /// A body without a site is not a protection list.
  @Test
  void aListWithNoSiteIsRefusedAsInvalidMembers() {
    try (var mod = Harness.over(TxFixtures.game())) {
      Reply reply = mod.put("{\"protections\":[],\"version\":1}".getBytes(StandardCharsets.UTF_8));

      assertEquals(RefusalCode.INVALID_MEMBERS, refusedPut(reply));
      assertEquals(0, versionOf(mod));
    }
  }

  /// A list whose file cannot be flushed is answered 500 `fault`, and the server holds the lists it
  /// held before.
  @Test
  void aListThatCannotBeMadeDurableIsAFaultAndLeavesTheOldList() {
    try (var mod = Harness.over(TxFixtures.game())) {
      assertEquals(200, mod.put(harbor(2)).status());
      mod.flush.failNext();

      Reply failed = mod.put(harbor(3, around(1, 1, 1)));

      assertEquals(500, failed.status());
      assertEquals(RefusalCode.FAULT, refusedPut(failed));
      assertEquals(2, versionOf(mod));
      assertEquals(202, mod.post(oneCell(1, 1, 1)).status());
    }
  }

  /// A list moved over the old file whose directory then cannot be flushed is answered 500 `fault`,
  /// but the file holds the new list, so the server holds it as a restart would.
  @Test
  void aListWhoseDirectoryCannotBeFlushedIsAFaultButIsHeld() {
    try (var mod = Harness.over(TxFixtures.game())) {
      mod.flush.failFlushes(false, true);

      Reply failed = mod.put(harbor(3, around(1, 1, 1)));

      assertEquals(500, failed.status());
      assertEquals(3, versionOf(mod));
    }
  }

  /// A request that passed validation before a list protected its cell is refused when it is
  /// accepted, under the lists held then.
  @Test
  void acceptanceChecksTheCellsAgainstTheListsHeldWhenItAccepts() {
    var game = TxFixtures.game();
    try (var mod = Harness.over(game)) {
      TransactionRequest request = oneCell(1, 1, 1);
      assertEquals(200, mod.put(harbor(1, around(1, 1, 1))).status());

      var accepted =
          game.onServerThread(() ->
              mod.transactions.accept(
                  request, TxFixtures.fingerprint(request), Execution.cellsOf(request)));

      var refused = assertInstanceOf(Transactions.Refused.class, accepted);
      assertEquals(
          RefusalCode.PROTECTED,
          Fixtures.refusal(refused.reply(), Route.CREATE_TRANSACTION).code());
      assertEquals(
          List.of(new Place.AtCell(new Position(1, 1, 1))),
          Fixtures.refusal(refused.reply(), Route.CREATE_TRANSACTION).places());
    }
  }

  /// A later list replaces the earlier of its site, so a cell it no longer protects may be written
  /// again.
  @Test
  void aLaterListThatDropsABoxFreesItsCells() {
    try (var mod = Harness.over(TxFixtures.game())) {
      assertEquals(200, mod.put(harbor(1, around(1, 1, 1))).status());
      assertEquals(422, mod.post(oneCell(1, 1, 1)).status());

      assertEquals(200, mod.put(harbor(2, around(9, 9, 9))).status());

      assertEquals(202, mod.post(oneCell(1, 1, 1)).status());
    }
  }

  /// A list being made durable holds the lists still, and an acceptance in that time is refused 409
  /// `transaction_active` at once rather than waiting for the disk, which would hold the server
  /// thread. The refusal reserves no key, so the same request is accepted after the list is held.
  @Test
  void anAcceptanceDuringAReplacementIsRefusedWithoutWaitingForTheDisk() throws Exception {
    var game = TxFixtures.game();
    try (var mod = Harness.over(game)) {
      TransactionRequest request = oneCell(1, 1, 1);
      mod.flush.holdNextWrite();
      CompletableFuture<Reply> replacement =
          CompletableFuture.supplyAsync(() -> mod.put(harbor(1, around(9, 9, 9))));
      try {
        mod.flush.awaitWriteHeld();

        var accepted =
            assertTimeoutPreemptively(
                Duration.ofSeconds(10),
                () ->
                    game.onServerThread(() ->
                        mod.transactions.accept(
                            request, TxFixtures.fingerprint(request), Execution.cellsOf(request))));

        var refused = assertInstanceOf(Transactions.Refused.class, accepted);
        assertEquals(409, refused.reply().status());
        assertEquals(RefusalCode.TRANSACTION_ACTIVE, refusedPost(refused.reply()));
      } finally {
        mod.flush.releaseAll();
      }

      assertEquals(200, replacement.get().status());
      assertEquals(202, mod.post(request).status());
    }
  }

  /// A piece of work that holds the lists keeps them as they are until it returns: a replacement
  /// that arrives meanwhile waits for the work to end, so a transaction is accepted under the lists
  /// its cells were checked against and never under ones a replacement has since changed.
  @Test
  void aReplacementWaitsForWorkThatHoldsTheLists() throws Exception {
    try (var mod = Harness.over(TxFixtures.game())) {
      var replacement = new CompletableFuture<Reply>();

      Optional<Boolean> finishedWhileHeld =
          mod.transactions.protections.holding(held -> {
            var replacer =
                new Thread(() -> replacement.complete(mod.put(harbor(1, around(1, 1, 1)))));
            replacer.start();
            // The replacement is either done or parked on the lock; a lock that was let go
            // lets it finish.
            assertTimeoutPreemptively(
                Duration.ofSeconds(10),
                () -> {
                  while (!replacement.isDone() && replacer.getState() != Thread.State.WAITING) {
                    Thread.onSpinWait();
                  }
                });
            return replacement.isDone();
          });

      assertEquals(Optional.of(false), finishedWhileHeld);
      assertEquals(200, replacement.get(10, TimeUnit.SECONDS).status());
      assertEquals(1, versionOf(mod));
    }
  }
}
