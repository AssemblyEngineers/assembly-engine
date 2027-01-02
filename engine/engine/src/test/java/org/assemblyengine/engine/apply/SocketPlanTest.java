package org.assemblyengine.engine.apply;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import fixture.sockets.first.First;
import fixture.sockets.second.Second;
import fixture.sockets.selected.Selected;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.WorldLayout;
import org.assemblyengine.engine.command.ApplyMode;
import org.assemblyengine.engine.command.ApplyOutcome;
import org.assemblyengine.engine.command.DigestPrefix;
import org.assemblyengine.engine.command.Planned;
import org.assemblyengine.engine.command.RollbackOutcome;
import org.assemblyengine.engine.command.Verification;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.plan.PlanData;
import org.assemblyengine.engine.plan.directory.PlanReader;
import org.assemblyengine.engine.plan.directory.PlanReading;
import org.assemblyengine.engine.reader.Reading;
import org.assemblyengine.engine.registry.SocketSite;
import org.assemblyengine.engine.store.RegistryFiles;
import org.assemblyengine.sync.protocol.ChunkPos;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Position;
import org.assemblyengine.sync.protocol.Progress;
import org.assemblyengine.sync.protocol.Registry;
import org.assemblyengine.sync.protocol.Snapshot;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Checks what the offers contribute to the published plan and executes it without their jars.
class SocketPlanTest {
  private final Registry registry = PlanData.registry();
  @TempDir Path root;

  @Test
  void reversingProviderOrderAroundTheOpenerPreservesEveryPlanFile() throws IOException {
    Path first = root.resolve("first");
    Path second = root.resolve("second");
    var before = plan(first, "sample.first", "sample.second");
    var after = plan(second, "sample.zulu", "sample.alpha");
    assertEquals(before.planId(), after.planId());
    assertEquals(
        new ApplyFiles(first.resolve(before.path())).files(),
        new ApplyFiles(second.resolve(after.path())).files());
  }

  @Test
  void anEarlierOfferPreservesEveryPlanFileForAnInheritedSelection() throws IOException {
    Path first = root.resolve("first");
    Path second = root.resolve("second");
    var before = selected(first, false);
    var after = selected(second, true);
    assertEquals(before.planId(), after.planId());
    assertEquals(
        new ApplyFiles(first.resolve(before.path())).files(),
        new ApplyFiles(second.resolve(after.path())).files());
  }

  private Planned selected(Path world, boolean extra) throws IOException {
    var layout = world(world, "sample.notes", "settings music { tone = a_1 }\nnote one {}\n");
    var site = new SocketSite(RegistryFiles.of(layout));
    site.music();
    var requires = List.of("sample.music");
    site.addAtLevel("0.5.41", "sample.notes", Selected.class, requires, List.of());
    site.add("sample.first", First.class, requires, List.of());
    if (extra) site.add("sample.second", Second.class, requires, List.of());
    site.lock();
    return plan(world, layout);
  }

  @Test
  void aPublishedPlanAppliesChecksAndRollsBackWithoutAnyOfTheThreeJars() throws IOException {
    var plan = plan(root, "sample.first", "sample.second");
    var layout = WorldLayout.open(root);
    // The plan survives removal. A lock still pointing to a missing jar is itself broken.
    new SocketSite(RegistryFiles.of(layout)).lock();
    try (var jars = Files.list(root.resolve(".ae-world/components"))) {
      var archives = jars.toList();
      assertEquals(3, archives.size());
      for (var archive : archives) Files.delete(archive);
    }

    var noCode =
        new Engine(layout)
            .plan(snapshot(root, PlanData.AIR), store(root, "registry", registry.toBytes()));
    assertInstanceOf(Outcome.Refused.class, noCode);
    String id = plan.planId();
    try (var sandbox = new ScriptedMod();
        var live = new ScriptedMod()) {
      serve(sandbox, live, id, 1);
      var applied =
          new Applier(layout)
              .apply(
                  new DigestPrefix(id.substring(2)),
                  "servers.json",
                  "sandbox",
                  ApplyMode.APPLY,
                  _ -> {});
      assertInstanceOf(ApplyOutcome.Applied.class, applied, applied.toString());
    }
    var check = new Verifier(layout).verify(ApplyReplies.id(1), snapshot(root, PlanData.STONE));
    assertInstanceOf(Verification.Landed.class, check, check.toString());
    try (var sandbox = new ScriptedMod();
        var live = new ScriptedMod()) {
      serve(sandbox, live, id, 2);
      var rolled = new Rollbacker(layout).rollBack(ApplyReplies.id(1), "servers.json", "sandbox");
      assertInstanceOf(RollbackOutcome.RolledBack.class, rolled, rolled.toString());
    }
  }

  /// Keeps the design and stored inputs fixed and checks the two cells contributed by the offers.
  private Planned plan(Path world, String first, String second) throws IOException {
    var layout = world(world, "sample.music", "chord pair {}\n");
    new SocketSite(RegistryFiles.of(layout)).trio(first, second);
    var plan = plan(world, layout);
    var read = assertInstanceOf(Reading.Accepted.class, PlanReader.read(layout, plan.planId()));
    var written = new HashMap<Position, Content>();
    for (var unit : ((PlanReading.Accepted) read.value()).cells().units()) {
      unit.forEach(cell -> written.put(cell.at(), cell.write()));
    }
    assertEquals(
        Map.of(new Position(0, 0, 0), PlanData.STONE, new Position(1, 0, 0), PlanData.STONE),
        written);
    return plan;
  }

  private static WorldLayout world(Path world, String component, String design) throws IOException {
    var files = new ApplyFiles(world);
    files.write(".ae-world/format.json", "{\"features\":[],\"format\":2,\"world\":\"hall\"}");
    files.write("world.ae", "world hall { format = 2 language = 1 uses = [\"" + component + "\"] }");
    files.write(
        "bay/assembly.ae",
        "assembly bay { dimension = \"minecraft:overworld\""
            + " bounds = { min = [0,0,0] max = [15,15,15] } }");
    files.write("bay/notes.ae", design);
    return WorldLayout.open(world);
  }

  private Planned plan(Path world, WorldLayout layout) throws IOException {
    var result =
        new Engine(layout)
            .plan(snapshot(world, PlanData.AIR), store(world, "registry", registry.toBytes()));
    return assertInstanceOf(
        Planned.class, assertInstanceOf(Outcome.Done.class, result, result.toString()).value());
  }

  private static DigestPrefix snapshot(Path world, Content ground) throws IOException {
    var chunk = ApplySnapshots.layered(new ChunkPos(0, 0), ground);
    var snapshot = ApplySnapshots.snapshotOf(new Snapshot.Area(0, 0, 1, 1), List.of(chunk));
    return store(world, "snapshots", snapshot.toBytes());
  }

  /// Stores the input under its digest so the planner can select it by prefix.
  private static DigestPrefix store(Path world, String kind, byte[] bytes) throws IOException {
    String digest = Fingerprint.of(bytes).digits();
    Path directory = Files.createDirectories(world.resolve(".ae-world").resolve(kind));
    Files.write(directory.resolve(digest + ".json"), bytes);
    return new DigestPrefix(digest);
  }

  /// Both scripted servers acknowledge the two-cell request under the given receipt.
  private void serve(ScriptedMod sandbox, ScriptedMod live, String plan, int receipt)
      throws IOException {
    String key = plan + ":" + ApplyReplies.id(receipt);
    new ApplyServers(new ApplyFiles(root))
        .agreeing(
            registry,
            sandbox,
            live,
            ApplyReplies.state(key, 2, 202, 2, new Progress.Done(receipt + 1)));
  }
}
