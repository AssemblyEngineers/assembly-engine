package org.assemblyengine.engine.apply;

import static org.assemblyengine.engine.apply.ApplyReplies.answer;
import static org.assemblyengine.engine.apply.ApplyReplies.id;
import static org.assemblyengine.engine.apply.ApplyReplies.refusal;
import static org.assemblyengine.engine.apply.ApplyReplies.state;
import static org.assemblyengine.engine.apply.ApplyRequests.apply;
import static org.assemblyengine.engine.apply.ApplySnapshots.AIR;
import static org.assemblyengine.engine.apply.ApplySnapshots.STONE;
import static org.assemblyengine.engine.apply.ApplySnapshots.snapshotRoute;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.OptionalInt;
import org.assemblyengine.engine.command.ApplyMode;
import org.assemblyengine.engine.command.ApplyOutcome;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.plan.PlanData;
import org.assemblyengine.engine.plan.directory.PlanPaths;
import org.assemblyengine.engine.sync.Servers;
import org.assemblyengine.sync.protocol.Cell;
import org.assemblyengine.sync.protocol.ChunkPos;
import org.assemblyengine.sync.protocol.ChunkStatus;
import org.assemblyengine.sync.protocol.Failure;
import org.assemblyengine.sync.protocol.FailureCode;
import org.assemblyengine.sync.protocol.Parsed;
import org.assemblyengine.sync.protocol.Position;
import org.assemblyengine.sync.protocol.Progress;
import org.assemblyengine.sync.protocol.Registry;
import org.assemblyengine.sync.protocol.Snapshot;
import org.assemblyengine.sync.protocol.SnapshotChunk;
import org.assemblyengine.sync.protocol.TransactionRequest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/// Exercises stage continuation after a receipt and the world cease to agree on a support cell.
class StageSupportContinuityTest {
  private static final Path FIXTURES = Path.of(System.getProperty("assembly.fixtureRoot"));
  private static final String PLAN = "p-8711238223385171";
  private static final Position WALL = new Position(1, 0, 2);
  private static final Position LEVER = new Position(1, 0, 1);

  @TempDir Path site;

  @Test
  void anEarlierSoilSupportReportsTheBlockThatReplacedIt() throws IOException {
    copyLeverSite();
    var plan = new ApplyFiles(site).readPlan(PLAN);
    var supports = new RequestSupports(List.of(), plan, OptionalInt.empty(), ".");
    supports.landed(List.of(List.of(new Cell(WALL, AIR, PlanData.GRASS))));
    var request = plan.request(OptionalInt.of(1)).orElseThrow();
    try (var sandbox = new ScriptedMod()) {
      var target = new Servers.Server(sandbox.port(), "sandbox-key", true, List.of());
      var world = new WorldImage(initialSnapshot());
      world.set(WALL, PlanData.DIRT);
      sandbox.on("GET /v1/snapshot", answer(world.snapshot(1728100)));
      assertTrue(supports.checkEarlier(target, request, List.of(WALL), Map.of()).isEmpty());
      world.set(WALL, STONE);
      sandbox.on("GET /v1/snapshot", answer(world.snapshot(1728101)));
      var failure = supports.checkEarlier(target, request, List.of(WALL), Map.of()).getFirst();
      assertEquals(Cause.STAGE_SUPPORT_CHANGED, failure.cause());
      assertTrue(failure.message().contains("At [1, 0, 2] the block is minecraft:stone."));
    }
  }

  @ParameterizedTest
  @EnumSource(ApplyMode.class)
  void aResumedLeverRequiresItsEarlierWall(ApplyMode mode) throws IOException {
    var files = new ApplyFiles(site);
    Registry registry = copyLeverSite();
    var world = new WorldImage(initialSnapshot());

    try (var sandbox = new ScriptedMod();
        var live = new ScriptedMod()) {
      applyUntilLeverFails(files, registry, sandbox, live, world);
      world.set(WALL, AIR);
      sandbox.on("GET /v1/snapshot", answer(world.snapshot(1728100)));
      sandbox.on(
          "POST /v1/transactions",
          state(PLAN + ":" + id(3), 1, 202, 1, new Progress.Done(1728101)));
      assertResumeRefused(files, sandbox, mode, "AE5002 stage_support_changed");

      sandbox.on(
          "GET /v1/snapshot",
          answer(
              ApplySnapshots.snapshotOf(
                  new Snapshot.Area(0, 0, 1, 1),
                  List.of(new SnapshotChunk.Missing(new ChunkPos(0, 0), ChunkStatus.UNREADABLE)))));
      assertResumeRefused(files, sandbox, mode, "AE5002 stage_support_unknown");
    }
  }

  private void assertResumeRefused(
      ApplyFiles files, ScriptedMod sandbox, ApplyMode mode, String finding) throws IOException {
    var beforeResume = files.files();
    int requests = sandbox.requests().size();

    assertEquals(List.of(finding), refusal(apply(site, PLAN, "sandbox", mode)));
    assertEquals(
        List.of(
            "GET /v1/info Bearer sandbox-key",
            "GET /v1/registry Bearer sandbox-key",
            snapshotRoute(0, 0, 1, 1)),
        sandbox.requests().subList(requests, sandbox.requests().size()));
    assertEquals(2, sandbox.posted().size());
    assertEquals(beforeResume, files.files());
  }

  private void applyUntilLeverFails(
      ApplyFiles files, Registry registry, ScriptedMod sandbox, ScriptedMod live, WorldImage world)
      throws IOException {
    var failure = new Failure(FailureCode.EXPECTATION_FAILED, "A cell changed.", List.of(), 0);
    new ApplyServers(files)
        .agreeing(
            registry,
            sandbox,
            live,
            state(PLAN + ":" + id(1), 1, 202, 1, new Progress.Done(1728003)),
            state(PLAN + ":" + id(2), 1, 202, 0, new Progress.Queued()));
    sandbox.on(
        ApplyReplies.lookupRoute(PLAN + ":" + id(2)),
        state(PLAN + ":" + id(2), 1, 200, 0, new Progress.Failed(failure, 1728004, List.of())));
    sandbox.on("GET /v1/snapshot", answer(world.snapshot(1728000)));
    // The stage 0 response lands the wall in the test's image. Stage 1 can read it before it fails.
    sandbox.before(
        "POST /v1/transactions",
        () -> {
          world.execute(posted(sandbox, 0));
          sandbox.on("GET /v1/snapshot", answer(world.snapshot(1728003)));
        });

    var stopped =
        assertInstanceOf(ApplyOutcome.Staged.class, apply(site, PLAN, "sandbox", ApplyMode.APPLY));
    assertEquals(List.of(0), stopped.sent().stream().map(ApplyOutcome.Sent::stage).toList());
    assertEquals(List.of("AE6007 expectation_failed"), ApplyReplies.described(stopped.findings()));
    assertEquals(
        List.of(LEVER),
        posted(sandbox, 1).units().stream().flatMap(List::stream).map(Cell::at).toList());
    assertEquals(STONE, world.at(WALL));
    assertEquals(AIR, world.at(LEVER));
  }

  private Registry copyLeverSite() throws IOException {
    Path fixture = FIXTURES.resolve("plan-directory/staged-adopt-lever");
    try (var paths = Files.walk(fixture)) {
      for (Path file : paths.filter(Files::isRegularFile).toList()) {
        Path target = site.resolve(fixture.relativize(file));
        Files.createDirectories(target.getParent());
        Files.copy(file, target);
      }
    }
    Path registry = site.resolve(PlanPaths.directory(PLAN)).resolve(PlanPaths.REGISTRY);
    return (Registry)
        assertInstanceOf(Parsed.Accepted.class, Registry.read(Files.readAllBytes(registry)))
            .value();
  }

  private static Snapshot initialSnapshot() throws IOException {
    Path snapshot = FIXTURES.resolve("apply/applied-staged-adopting/sandbox-snapshot.1.json");
    return (Snapshot)
        assertInstanceOf(Parsed.Accepted.class, Snapshot.read(Files.readAllBytes(snapshot)))
            .value();
  }

  private static TransactionRequest posted(ScriptedMod sandbox, int index) {
    return (TransactionRequest)
        assertInstanceOf(
                Parsed.Accepted.class, TransactionRequest.read(sandbox.posted().get(index)))
            .value();
  }
}
