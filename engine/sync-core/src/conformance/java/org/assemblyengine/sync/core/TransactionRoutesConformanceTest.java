package org.assemblyengine.sync.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.assemblyengine.sync.protocol.Box;
import org.assemblyengine.sync.protocol.Cell;
import org.assemblyengine.sync.protocol.Info;
import org.assemblyengine.sync.protocol.Position;
import org.assemblyengine.sync.protocol.Route;
import org.assemblyengine.sync.protocol.TransactionRequest;
import org.assemblyengine.sync.protocol.TransactionState;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;

/// Runs the transaction cases of `engine/conformance/fixtures/sync-protocol` against the routes of
/// the mod, as that directory's README asks of a conformance test of the mod: it sends each case's
/// request and expects its status and body.
///
/// An answer 2xx must equal the case's bytes. A refusal must carry the case's status, code and
/// places; the message is the mod's own words, so it is not compared.
///
/// A state case is answered for a transaction the server holds, so the test gives the server that
/// state first: a `done` or `failed` state and a cleanup `restored` through the registry file of
/// the journal, which the mod reads at startup as it does after a restart, and a `running` or
/// `restoring` state and a cleanup `awaiting` or `restoring` through the record the executor
/// publishes to. A cleanup that awaits is published rather than journaled because a start cleans up
/// such a run, and the fixture world models no cells. A restore case is answered by the same
/// server, which holds the journal file of the run `restore-accepted` names and none for the run
/// `restore-fault` names. Two cases are not reproduced by a route: `transaction-too-many-cells` has
/// no request body to send, so the count rule is run on a request built to have the cases' cell
/// count, and `state-fault-lookup` needs a record the mod cannot read, which the mod keeps in
/// memory and cannot fail to read.
class TransactionRoutesConformanceTest {
  private static final String ACCEPTED = "transaction-accepted";
  private static final String AWAITING = "state-awaiting-cleanup";
  // The key of the run `restore-fault` names, whose journal file the server does not hold.
  private static final String UNREADABLE_RUN_KEY = "site-a:sample:0003";

  /// What the server holds before a case's request is sent.
  private enum Before {
    NOTHING,
    THE_ACCEPTED_CASE,
    THE_AWAITING_RUN
  }

  /// The protections the server holds.
  private enum Guard {
    NONE,
    TWO_CELLS_PROTECTED
  }

  /// The scratch box the server has.
  private enum Scratch {
    THE_INFO_CASES,
    NONE
  }

  /// A `POST /v1/transactions` case.
  private record Post(
      String name,
      Before before,
      Guard guard,
      Scratch scratch,
      FixtureWorld.Terrain terrain,
      boolean withKey) {}

  private static Post post(String name) {
    return new Post(
        name, Before.NOTHING, Guard.NONE, Scratch.THE_INFO_CASES, FixtureWorld.Terrain.READY, true);
  }

  private static Post after(String name, Before before) {
    return new Post(
        name, before, Guard.NONE, Scratch.THE_INFO_CASES, FixtureWorld.Terrain.READY, true);
  }

  private static Post guarded(String name, Guard guard) {
    return new Post(
        name, Before.NOTHING, guard, Scratch.THE_INFO_CASES, FixtureWorld.Terrain.READY, true);
  }

  private static List<Post> posts() {
    return List.of(
        post(ACCEPTED),
        post("transaction-invalid-json"),
        post("transaction-invalid-key"),
        post("transaction-missing-member"),
        post("transaction-asymmetric-mask"),
        post("transaction-predicted-accepted"),
        post("transaction-predicted-kept"),
        new Post(
            "transaction-unauthorized",
            Before.NOTHING,
            Guard.NONE,
            Scratch.THE_INFO_CASES,
            FixtureWorld.Terrain.READY,
            false),
        after("transaction-active", Before.THE_ACCEPTED_CASE),
        after("transaction-key-used", Before.THE_ACCEPTED_CASE),
        post("transaction-too-many-chunks"),
        post("transaction-too-many-chunks-reach"),
        post("transaction-expired"),
        post("transaction-unknown-dimension"),
        post("transaction-invalid-cells"),
        post("transaction-water-unknown"),
        guarded("transaction-protected", Guard.TWO_CELLS_PROTECTED),
        post("transaction-scratch-region"),
        post("transaction-fidelity-accepted"),
        new Post(
            "transaction-no-scratch-box",
            Before.NOTHING,
            Guard.NONE,
            Scratch.NONE,
            FixtureWorld.Terrain.READY,
            true),
        post("transaction-outside-scratch-box"),
        after("transaction-awaiting-cleanup", Before.THE_AWAITING_RUN),
        new Post(
            "transaction-chunk-unavailable",
            Before.NOTHING,
            Guard.NONE,
            Scratch.THE_INFO_CASES,
            FixtureWorld.Terrain.UNREADY_NEIGHBOR,
            true));
  }

  /// A `GET /v1/transactions/{id}` or `POST /v1/transactions/{id}/restore` case with the target the
  /// README gives.
  private record Target(String name, String id, boolean withKey) {}

  // The states the registry file holds, as it does after a restart.
  private static final List<String> JOURNALED =
      List.of(
          "state-done",
          "state-expectation-failed",
          "state-no-safe-position",
          "state-chunk-unavailable",
          "state-neighbor-unavailable",
          "state-support-removed",
          "state-support-removed-vertical",
          "state-durability-stalled",
          "state-stopped",
          "state-fault",
          "state-cleanup-restored");

  // The states the executor publishes, which a start would not leave as they are.
  private static final List<String> LIVE =
      List.of("state-running", "state-restoring", AWAITING, "state-cleanup-restoring");

  private static List<Target> gets() throws IOException {
    var gets = new ArrayList<Target>();
    var held = new ArrayList<String>(LIVE);
    held.addAll(JOURNALED);
    for (String name : held) {
      gets.add(new Target(name, stateOf(name).id(), true));
    }
    gets.add(new Target("state-invalid-id", "tx-1234", true));
    gets.add(new Target("state-unauthorized", stateOf("state-running").id(), false));
    gets.add(new Target("state-unknown", unknownId(), true));
    gets.add(new Target("state-inverse-unavailable", stateOf("state-done").id(), true));
    return gets;
  }

  private static List<Target> restores() throws IOException {
    return List.of(
        new Target("restore-accepted", stateOf(AWAITING).id(), true),
        new Target("restore-invalid-id", "tx-1234", true),
        new Target("restore-unauthorized", stateOf(AWAITING).id(), false),
        new Target("restore-unknown", unknownId(), true),
        new Target("restore-not-awaiting", stateOf("state-cleanup-restored").id(), true),
        new Target("restore-not-fidelity", stateOf("state-done").id(), true),
        new Target("restore-fault", unreadableRun().id(), true));
  }

  private static String unknownId() {
    return "tx-c897af7aac679bc013ddd3faeb65cddb7d9283e38c88591bbbea830001e5f38b";
  }

  /// The run `restore-fault` names: `state-awaiting-cleanup` under another key.
  private static TransactionState unreadableRun() throws IOException {
    TransactionState awaiting = stateOf(AWAITING);
    return new TransactionState(
        UNREADABLE_RUN_KEY,
        awaiting.request(),
        awaiting.cells(),
        awaiting.written(),
        awaiting.progress(),
        awaiting.purpose(),
        awaiting.cleanup());
  }

  private static TransactionState stateOf(String name) throws IOException {
    return ConformanceFixtures.accepted(
        TransactionState.read(ConformanceFixtures.file(name, "response.json")));
  }

  private static List<Box> protections(Guard guard) {
    return switch (guard) {
      case NONE -> List.of();
      case TWO_CELLS_PROTECTED ->
          List.of(
              new Box("minecraft:overworld", new Position(10, 64, 10), new Position(11, 64, 10)));
    };
  }

  private static SyncConfig configOf(Scratch scratch) throws IOException {
    return switch (scratch) {
      case THE_INFO_CASES -> ConformanceFixtures.config();
      case NONE -> ConformanceFixtures.configWithoutScratchBox();
    };
  }

  private static Request postOf(byte[] body, boolean withKey) {
    return postOf(body, withKey, List.of());
  }

  private static Request postOf(byte[] body, boolean withKey, List<String> protocols) {
    return new Request(
        "POST",
        "/v1/transactions",
        "",
        withKey ? "Bearer " + ConformanceFixtures.KEY : "",
        ByteBuffer.wrap(body),
        protocols);
  }

  @TestFactory
  Stream<DynamicTest> everyPostCaseIsAnsweredAsTheFixtureSays() {
    return posts().stream()
        .map(fixture -> dynamicTest(fixture.name(), () -> assertPosted(fixture)));
  }

  private static void assertPosted(Post fixture) throws IOException {
    byte[] expected = ConformanceFixtures.file(fixture.name(), "response.json");
    var mod =
        ConformanceFixtures.mod(
            FixtureWorld.Fault.NONE,
            fixture.terrain(),
            configOf(fixture.scratch()),
            protections(fixture.guard()),
            Journal::force);
    switch (fixture.before()) {
      case NOTHING -> {}
      case THE_ACCEPTED_CASE -> {
        Reply first =
            mod.routes().handle(postOf(ConformanceFixtures.file(ACCEPTED, "request.json"), true));
        assertEquals(202, first.status());
      }
      case THE_AWAITING_RUN -> mod.transactions().publish(stateOf(AWAITING));
    }

    Reply reply =
        mod.routes()
            .handle(
                postOf(
                    ConformanceFixtures.file(fixture.name(), "request.json"),
                    fixture.withKey(),
                    fixture.name().equals("transaction-water-unknown")
                        ? List.of(Info.PROTOCOL)
                        : List.of()));

    assertAnswer(expected, reply, Route.CREATE_TRANSACTION);
    mod.transactions().close();
  }

  private static void assertAnswer(byte[] expected, Reply reply, Route route) {
    if (reply.status() / 100 == 2) {
      assertEquals(new String(expected, StandardCharsets.UTF_8), reply.body());
    } else {
      ConformanceFixtures.assertSameRefusal(expected, reply, route);
    }
  }

  @Test
  void aBodyOverTheLimitIsAnsweredAsTheFixtureSays() throws IOException {
    var mod =
        ConformanceFixtures.mod(
            FixtureWorld.Fault.NONE, FixtureWorld.Terrain.READY, List.of(), Journal::force);

    Reply reply = mod.routes().handle(postOf(new byte[TransactionRoutes.MAX_BODY_BYTES + 1], true));

    ConformanceFixtures.assertSameRefusal(
        ConformanceFixtures.file("transaction-body-too-large", "response.json"),
        reply,
        Route.CREATE_TRANSACTION);
    mod.transactions().close();
  }

  @Test
  void aRequestOfMoreThan2000000CellsIsAnsweredAsTheFixtureSays() throws IOException {
    Cell cell =
        ConformanceFixtures.accepted(
                TransactionRequest.read(ConformanceFixtures.file(ACCEPTED, "request.json")))
            .units()
            .get(0)
            .get(0);
    var units = new ArrayList<List<Cell>>();
    for (int i = 0; i < 489; i++) {
      units.add(Collections.nCopies(4096, cell));
    }
    var request =
        new TransactionRequest(
            "site-a:apply:0002", "minecraft:overworld", 1_728_600, Map.of(), units);

    Reply reply = Validation.tooManyCells(request).orElseThrow();

    ConformanceFixtures.assertSameRefusal(
        ConformanceFixtures.file("transaction-too-many-cells", "response.json"),
        reply,
        Route.CREATE_TRANSACTION);
  }

  @Test
  void aJournalThatCannotBeWrittenIsAnsweredAsTheFixtureSays() throws IOException {
    Journal.Flush broken =
        channel -> {
          throw new IOException("the journal could not be opened");
        };
    var mod =
        ConformanceFixtures.mod(
            FixtureWorld.Fault.NONE, FixtureWorld.Terrain.READY, List.of(), broken);

    Reply reply =
        mod.routes()
            .handle(postOf(ConformanceFixtures.file("transaction-fault", "request.json"), true));

    ConformanceFixtures.assertSameRefusal(
        ConformanceFixtures.file("transaction-fault", "response.json"),
        reply,
        Route.CREATE_TRANSACTION);
    mod.transactions().close();
  }

  @TestFactory
  Stream<DynamicTest> everyStateCaseIsAnsweredAsTheFixtureSays() throws IOException {
    return gets().stream()
        .map(fixture ->
            dynamicTest(
                fixture.name(),
                () ->
                    assertTargeted(
                        fixture,
                        "GET",
                        "/v1/transactions/" + fixture.id(),
                        Route.GET_TRANSACTION)));
  }

  @TestFactory
  Stream<DynamicTest> everyRestoreCaseIsAnsweredAsTheFixtureSays() throws IOException {
    return restores().stream()
        .map(fixture ->
            dynamicTest(
                fixture.name(),
                () ->
                    assertTargeted(
                        fixture,
                        "POST",
                        "/v1/transactions/" + fixture.id() + "/restore",
                        Route.RESTORE_TRANSACTION)));
  }

  private static void assertTargeted(Target fixture, String method, String path, Route route)
      throws IOException {
    var mod = stateServer();

    Reply reply =
        mod.routes()
            .handle(
                new Request(
                    method,
                    path,
                    fixture.name().equals("state-inverse-unavailable") ? "inverse=true" : "",
                    fixture.withKey() ? "Bearer " + ConformanceFixtures.KEY : "",
                    ByteBuffer.allocate(0),
                    fixture.name().equals("state-inverse-unavailable")
                        ? List.of(Info.PROTOCOL)
                        : List.of()));

    assertAnswer(ConformanceFixtures.file(fixture.name(), "response.json"), reply, route);
    mod.transactions().close();
  }

  /// The server that holds the transactions of the state cases, the journal file of the run of
  /// `state-awaiting-cleanup`, which begins with the request of `transaction-fidelity-accepted`,
  /// and a second run awaiting its cleanup with no journal file.
  private static ConformanceFixtures.Mod stateServer() throws IOException {
    Path journal = Files.createTempDirectory("fixture-journal");
    var registry = new StringBuilder();
    for (String name : JOURNALED) {
      registry
          .append(
              new String(ConformanceFixtures.file(name, "response.json"), StandardCharsets.UTF_8))
          .append('\n');
    }
    Files.writeString(journal.resolve(Journal.REGISTRY), registry, StandardCharsets.UTF_8);
    var request =
        new String(
            ConformanceFixtures.file("transaction-fidelity-accepted", "request.json"),
            StandardCharsets.UTF_8);
    Files.writeString(
        journal.resolve(JournalLines.fileOf(stateOf(AWAITING).id())),
        request + "\n",
        StandardCharsets.UTF_8);
    var world =
        new FixtureWorld(
            ConformanceFixtures.registry(),
            FixtureWorld.Fault.NONE,
            FixtureWorld.Terrain.READY,
            journal);
    var mod = ConformanceFixtures.mod(world, List.of(), Journal::force);
    for (String name : LIVE) {
      mod.transactions().publish(stateOf(name));
    }
    mod.transactions().publish(unreadableRun());
    return mod;
  }

  @Test
  void everyTransactionCaseOfTheDirectoryIsRunOrSaidNotToBe() throws IOException {
    var onDisk = new ArrayList<String>();
    try (Stream<Path> cases = Files.list(ConformanceFixtures.FIXTURES)) {
      cases
          .map(path -> path.getFileName().toString())
          .filter(name ->
              name.startsWith("transaction-")
                  || name.startsWith("state-")
                  || name.startsWith("restore-"))
          .sorted()
          .forEach(onDisk::add);
    }
    var run = new ArrayList<String>();
    posts().forEach(fixture -> run.add(fixture.name()));
    gets().forEach(fixture -> run.add(fixture.name()));
    restores().forEach(fixture -> run.add(fixture.name()));
    run.addAll(
        List.of(
            "transaction-body-too-large",
            "transaction-too-many-cells",
            "transaction-fault",
            "state-fault-lookup"));
    Collections.sort(run);

    assertEquals(onDisk, run);
  }
}
