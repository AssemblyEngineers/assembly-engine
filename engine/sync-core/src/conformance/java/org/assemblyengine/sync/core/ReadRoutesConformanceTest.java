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
import java.util.stream.Stream;
import org.assemblyengine.sync.protocol.Biomes;
import org.assemblyengine.sync.protocol.Info;
import org.assemblyengine.sync.protocol.Route;
import org.assemblyengine.sync.protocol.Snapshot;
import org.assemblyengine.sync.protocol.SnapshotChunk;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;

/// Runs the read-route cases of `engine/conformance/fixtures/sync-protocol` against the routes of
/// the mod, as that directory's README asks of a conformance test of the mod: it sends each case's
/// request and expects its status and body. The cases are those of `getInfo`, `getRegistry` and
/// `getSnapshot`; the transaction routes have their own test.
///
/// An answer 2xx must equal the case's bytes. A refusal must carry the case's status, code and
/// places; the message is the mod's own words, so it is not compared. The server is configured with
/// the scratch box that the `info` case reports and holds a protection list at its version.
/// Saved-record cases supply classified records at the game boundary; they exercise the route's
/// answers, not the storage's classification of region headers or queued records.
class ReadRoutesConformanceTest {
  private static final String SNAPSHOT_ONE_CHUNK =
      "/v1/snapshot?dimension=minecraft:overworld&cx=0&cz=0&count_x=1&count_z=1";

  /// A case: its directory, the request line, the route it exercises and what breaks, if anything.
  private record Case(
      String name,
      String target,
      Route route,
      boolean withKey,
      FixtureWorld.Fault fault,
      FixtureWorld.Terrain terrain) {}

  private static Case ok(String name, String target, Route route) {
    return new Case(name, target, route, true, FixtureWorld.Fault.NONE, FixtureWorld.Terrain.READY);
  }

  private static Case keyless(String name, String target, Route route) {
    return new Case(
        name, target, route, false, FixtureWorld.Fault.NONE, FixtureWorld.Terrain.READY);
  }

  private static Case broken(String name, String target, Route route, FixtureWorld.Fault fault) {
    return new Case(name, target, route, true, fault, FixtureWorld.Terrain.READY);
  }

  /// A snapshot case supplied with the chunk classifications at the game boundary.
  private static Case snapshot(String name, FixtureWorld.Terrain terrain) {
    return new Case(
        name, SNAPSHOT_ONE_CHUNK, Route.SNAPSHOT, true, FixtureWorld.Fault.NONE, terrain);
  }

  private static List<Case> cases() {
    return List.of(
        ok("info", "/v1/info", Route.INFO),
        ok("info-unknown-parameter", "/v1/info?x=1", Route.INFO),
        keyless("info-unauthorized", "/v1/info", Route.INFO),
        broken("info-fault", "/v1/info", Route.INFO, FixtureWorld.Fault.SETTINGS),
        ok("registry", "/v1/registry", Route.REGISTRY),
        ok("registry-unknown-parameter", "/v1/registry?x=1", Route.REGISTRY),
        keyless("registry-unauthorized", "/v1/registry", Route.REGISTRY),
        broken("registry-fault", "/v1/registry", Route.REGISTRY, FixtureWorld.Fault.REGISTRY),
        ok(
            "snapshot",
            "/v1/snapshot?dimension=minecraft:overworld&cx=0&cz=0&count_x=4&count_z=1",
            Route.SNAPSHOT),
        snapshot("snapshot-queued-full", FixtureWorld.Terrain.FULL_BEDROCK),
        snapshot("snapshot-zero-entry-queued-record", FixtureWorld.Terrain.BELOW_FULL_NEIGHBOR),
        snapshot("snapshot-queued-below-full-neighbor", FixtureWorld.Terrain.BELOW_FULL_NEIGHBOR),
        snapshot("snapshot-queued-record-absent", FixtureWorld.Terrain.UNREADABLE_ORIGIN),
        snapshot("snapshot-held-corrupt-entry", FixtureWorld.Terrain.FULL_BEDROCK),
        snapshot("snapshot-short-header-no-storage-read", FixtureWorld.Terrain.UNREADABLE_ORIGIN),
        snapshot("snapshot-malformed-record", FixtureWorld.Terrain.UNREADABLE_ORIGIN),
        ok(
            "snapshot-invalid-count",
            "/v1/snapshot?dimension=minecraft:overworld&cx=0&cz=0&count_x=0&count_z=1",
            Route.SNAPSHOT),
        keyless("snapshot-unauthorized", SNAPSHOT_ONE_CHUNK, Route.SNAPSHOT),
        ok(
            "snapshot-too-many-chunks",
            "/v1/snapshot?dimension=minecraft:overworld&cx=0&cz=0&count_x=48&count_z=45",
            Route.SNAPSHOT),
        ok(
            "snapshot-unknown-dimension",
            "/v1/snapshot?dimension=example:moon&cx=0&cz=0&count_x=1&count_z=1",
            Route.SNAPSHOT),
        ok(
            "snapshot-too-many-chunks-unknown-dimension",
            "/v1/snapshot?dimension=example:moon&cx=0&cz=0&count_x=48&count_z=45",
            Route.SNAPSHOT),
        ok(
            "snapshot-unknown-dimension-at-limit",
            "/v1/snapshot?dimension=example:moon&cx=0&cz=0&count_x=48&count_z=44",
            Route.SNAPSHOT),
        broken("snapshot-fault", SNAPSHOT_ONE_CHUNK, Route.SNAPSHOT, FixtureWorld.Fault.CHUNK),
        broken(
            "snapshot-storage-fault",
            SNAPSHOT_ONE_CHUNK,
            Route.SNAPSHOT,
            FixtureWorld.Fault.STORAGE));
  }

  @TestFactory
  Stream<DynamicTest> everyReadCaseIsAnsweredAsTheFixtureSays() {
    return cases().stream()
        .map(fixture -> dynamicTest(fixture.name(), () -> assertAnswered(fixture)));
  }

  /// The directory also holds `registry-support`, `registry-partner`, `registry-sturdy` and
  /// `registry-exception`, the registries of servers with more blocks. No route here answers them:
  /// the sync mod's registry test derives each from the game.
  @Test
  void everyReadCaseOfTheDirectoryIsRunOrSaidNotToBe() throws IOException {
    var onDisk = new ArrayList<String>();
    try (Stream<Path> directories = Files.list(ConformanceFixtures.FIXTURES)) {
      directories
          .map(path -> path.getFileName().toString())
          .filter(ReadRoutesConformanceTest::isReadCase)
          .sorted()
          .forEach(onDisk::add);
    }
    var run = new ArrayList<String>();
    cases().forEach(fixture -> run.add(fixture.name()));
    run.add("registry-support");
    run.add("registry-partner");
    run.add("registry-sturdy");
    run.add("registry-exception");
    Collections.sort(run);

    assertEquals(onDisk, run);
  }

  private static boolean isReadCase(String name) {
    for (String route : List.of("info", "registry", "snapshot")) {
      if (name.equals(route) || name.startsWith(route + "-")) {
        return true;
      }
    }
    return false;
  }

  private static void assertAnswered(Case fixture) throws IOException {
    byte[] expected = ConformanceFixtures.file(fixture.name(), "response.json");
    var mod =
        ConformanceFixtures.mod(fixture.fault(), fixture.terrain(), List.of(), Journal::force);
    String target = fixture.target();
    int question = target.indexOf('?');
    var request =
        new Request(
            "GET",
            question < 0 ? target : target.substring(0, question),
            question < 0 ? "" : target.substring(question + 1),
            fixture.withKey() ? "Bearer " + ConformanceFixtures.KEY : "",
            ByteBuffer.allocate(0),
            fixture.name().equals("info") ? List.of(Info.PROTOCOL) : List.of());

    Reply reply = mod.routes().handle(request);

    if (reply.status() == 200 && fixture.route() == Route.SNAPSHOT && !holdsBiomes(expected)) {
      assertEquals(new String(expected, StandardCharsets.UTF_8), withoutBiomes(reply.body()));
    } else if (reply.status() == 200) {
      assertEquals(new String(expected, StandardCharsets.UTF_8), reply.body());
    } else {
      ConformanceFixtures.assertSameRefusal(expected, reply, fixture.route());
    }
  }

  /// Whether the snapshot of a case gives its `ok` chunks their biomes, as an answer of protocol
  /// 0.2.0 does. The `snapshot` case does not: the snapshot stored for the plan directories and the
  /// fetch cases is its answer byte for byte, and each of their digests would change with it. So
  /// the answer to that case is compared without biomes, and the biomes are checked by their own
  /// test below.
  private static boolean holdsBiomes(byte[] body) {
    Snapshot snapshot = ConformanceFixtures.accepted(Snapshot.read(body));
    return snapshot.chunks().stream()
        .anyMatch(chunk -> chunk instanceof SnapshotChunk.Ok ok && ok.biomes().isPresent());
  }

  private static String withoutBiomes(String body) {
    Snapshot snapshot =
        ConformanceFixtures.accepted(Snapshot.read(body.getBytes(StandardCharsets.UTF_8)));
    var chunks = new ArrayList<SnapshotChunk>();
    for (SnapshotChunk chunk : snapshot.chunks()) {
      chunks.add(
          chunk instanceof SnapshotChunk.Ok ok
              ? new SnapshotChunk.Ok(ok.chunk(), ok.palette(), ok.runs())
              : chunk);
    }
    var bare =
        new Snapshot(
            snapshot.dimension(),
            snapshot.tick(),
            snapshot.minY(),
            snapshot.height(),
            snapshot.box(),
            chunks);
    return new String(bare.toBytes(), StandardCharsets.UTF_8);
  }

  @Test
  void everyOkChunkOfASnapshotHasItsBiomesAndNoOtherChunkHasAny() throws IOException {
    var mod =
        ConformanceFixtures.mod(
            FixtureWorld.Fault.NONE, FixtureWorld.Terrain.READY, List.of(), Journal::force);
    var request =
        new Request(
            "GET",
            "/v1/snapshot",
            "dimension=minecraft:overworld&cx=0&cz=0&count_x=4&count_z=1",
            "Bearer " + ConformanceFixtures.KEY);

    Snapshot snapshot =
        ConformanceFixtures.accepted(Snapshot.read(mod.routes().handle(request).bytes()));

    // Chunk [0, 0] is ok, [1, 0] is unsafe, [2, 0] is ungenerated and [3, 0] is unreadable. The
    // 1,536 biome cells of the overworld are plains, which is one run.
    var biomes = new ArrayList<Boolean>();
    for (SnapshotChunk chunk : snapshot.chunks()) {
      if (chunk instanceof SnapshotChunk.Ok ok) {
        assertEquals(
            new Biomes(List.of("minecraft:plains"), List.of(new SnapshotChunk.Run(0, 1536))),
            ok.biomes().orElseThrow());
      }
      biomes.add(chunk instanceof SnapshotChunk.Ok);
    }
    assertEquals(List.of(true, false, false, false), biomes);
  }
}
