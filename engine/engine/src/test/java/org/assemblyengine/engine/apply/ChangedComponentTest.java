package org.assemblyengine.engine.apply;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.WorldLayout;
import org.assemblyengine.engine.command.ApplyMode;
import org.assemblyengine.engine.command.ApplyOutcome;
import org.assemblyengine.engine.command.ComponentSource;
import org.assemblyengine.engine.command.ComponentsRemoved;
import org.assemblyengine.engine.command.DigestPrefix;
import org.assemblyengine.engine.command.Planned;
import org.assemblyengine.engine.command.RollbackOutcome;
import org.assemblyengine.engine.command.Verification;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.plan.PlanData;
import org.assemblyengine.engine.plan.directory.PlanReader;
import org.assemblyengine.engine.plan.directory.PlanReading;
import org.assemblyengine.engine.reader.Reading;
import org.assemblyengine.engine.registry.SiteLock;
import org.assemblyengine.sync.protocol.ChunkPos;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Position;
import org.assemblyengine.sync.protocol.Progress;
import org.assemblyengine.sync.protocol.Registry;
import org.assemblyengine.sync.protocol.Snapshot;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Removes or replaces a component around the plans that used it. A plan from before the removal
/// still works without the component's jar, and the steps a refused removal names lead to a
/// removal. After a replacement, what is built can still be rolled back, and the next plan writes
/// what the new release gives and leaves the old blocks where they are.
class ChangedComponentTest {
  private static final String SHAPES = "fixture.shapes";
  private static final Path JARS =
      Path.of(
          System.getProperty("assembly.fixtureRoot"),
          "lowering",
          "base",
          "site",
          ".ae",
          "components");
  // Two cells of stone. fixture.shapes lowers only elements with names it lists, `tile` among them.
  private static final String TILE =
      "piece tile { at = { min = [0,0,0] max = [1,0,0] } block = \"minecraft:stone\" role = 0 }\n";
  private static final String RAISED_TILE =
      "piece tile { at = { min = [0,1,0] max = [1,1,0] } block = \"minecraft:stone\" role = 0 }\n";

  @TempDir Path root;

  private final Registry registry = PlanData.registry();

  @BeforeEach
  void create() throws IOException {
    Files.createDirectories(root.resolve("bay"));
    Files.createDirectories(root.resolve(".ae-world"));
    Files.writeString(
        root.resolve(".ae-world/format.json"), "{\"features\":[],\"format\":2,\"world\":\"hall\"}");
    Files.writeString(
        root.resolve("bay/assembly.ae"),
        "assembly bay { dimension = \"minecraft:overworld\""
            + " bounds = { min = [0,0,0] max = [15,15,15] } }");
    uses("\"fixture.shapes\"");
  }

  @Test
  void aPlanFromBeforeTheRemovalWorksWithoutTheJar() throws IOException {
    add(Map.of());
    Path design = Files.writeString(root.resolve("bay/tile.ae"), TILE);
    String plan = plan(ApplySnapshots.AIR);

    Files.delete(design);
    uses("");
    String jar = removed().removed().getFirst().jar().fingerprint();
    String digits = Fingerprint.parse(jar).orElseThrow().digits();
    Files.delete(root.resolve(".ae-world/components/" + digits + ".jar"));

    apply(plan, 1);
    var after = snapshot(PlanData.STONE);
    var edited = new Verifier(layout()).verify(ApplyReplies.id(1), after);
    assertInstanceOf(Verification.NotChecked.class, edited, edited.toString());
    assertEquals(
        List.of(Cause.DESIGNS_CHANGED),
        ((Verification.NotChecked) edited).findings().stream().map(Finding::cause).toList());

    // With the plan's designs back, the check needs neither the lock's entry nor the jar.
    Files.writeString(design, TILE);
    uses("\"fixture.shapes\"");
    var landed = new Verifier(layout()).verify(ApplyReplies.id(1), after);
    assertInstanceOf(Verification.Landed.class, landed, landed.toString());

    rollBack(plan);
  }

  @Test
  void theStepsForABuiltElementOfADesignLeadToTheRemoval() throws IOException {
    add(Map.of());
    Path design = Files.writeString(root.resolve("bay/tile.ae"), TILE);
    apply(plan(ApplySnapshots.AIR), 1);
    uses("");
    assertBuilt("If this element is still in a design, take it out.");

    uses("\"fixture.shapes\"");
    Files.delete(design);
    apply(plan(PlanData.STONE), 2);
    uses("");

    assertEquals(SHAPES, removed().removed().getFirst().id());
  }

  @Test
  void theStepsForABuiltElementOfTheLibraryLeadToTheRemoval() throws IOException {
    add(library(TILE));
    apply(plan(ApplySnapshots.AIR), 1);
    uses("");
    assertBuilt("Remove fixture.shapes under libraries in world.lock");

    uses("\"fixture.shapes\"");
    Files.write(root.resolve("world.lock"), SiteLock.text(lock().components(), new TreeMap<>()));
    apply(plan(PlanData.STONE), 2);
    uses("");

    assertEquals(SHAPES, removed().removed().getFirst().id());
  }

  @Test
  void thePlanAfterAReplacementWritesTheNewCellsAndLeavesTheOldBlocks() throws IOException {
    add(library(TILE));
    apply(plan(ApplySnapshots.AIR), 1);

    replace(library(RAISED_TILE));

    assertEquals(
        Map.of(
            new Position(0, 1, 0), PlanData.STONE,
            new Position(1, 1, 0), PlanData.STONE),
        written(plan(PlanData.STONE)));
  }

  @Test
  void thePlanAfterAReplacementWithoutTheLibraryWritesNothing() throws IOException {
    add(library(TILE));
    apply(plan(ApplySnapshots.AIR), 1);

    replace(Map.of());

    assertEquals(Map.of(), lock().libraries());
    assertEquals(Map.of(), written(plan(PlanData.STONE)));
  }

  @Test
  void blocksOfALibraryThatIsGoneCanBeRolledBackUntilAPlanIsApplied() throws IOException {
    add(library(TILE));
    String plan = plan(ApplySnapshots.AIR);
    apply(plan, 1);

    replace(Map.of());

    assertEquals(Map.of(), lock().libraries());
    plan(PlanData.STONE);
    rollBack(plan);
  }

  @Test
  void anAppliedPlanWithoutTheLibraryStandsInTheWayOfTheRollback() throws IOException {
    add(library(TILE));
    String plan = plan(ApplySnapshots.AIR);
    apply(plan, 1);
    replace(Map.of());
    apply(plan(PlanData.STONE), 2);

    assertInstanceOf(RollbackOutcome.Declined.class, rollBackFirst(plan, 3));
  }

  @Test
  void whatTheOldReleaseBuiltCanBeRolledBackAfterAReplacement() throws IOException {
    add(library(TILE));
    String plan = plan(ApplySnapshots.AIR);
    apply(plan, 1);

    replace(library(RAISED_TILE));

    rollBack(plan);
  }

  /// What the plan writes, by position.
  private Map<Position, Content> written(String plan) throws IOException {
    var written = new HashMap<Position, Content>();
    var read = assertInstanceOf(Reading.Accepted.class, PlanReader.read(layout(), plan));
    for (var unit : ((PlanReading.Accepted) read.value()).cells().units()) {
      unit.forEach(cell -> written.put(cell.at(), cell.write()));
    }
    return written;
  }

  private static Map<String, String> library(String design) {
    return Map.of("library.json", "{\"uses\": [\"fixture.shapes\"]}\n", "tile.ae", design);
  }

  private WorldLayout layout() throws IOException {
    return WorldLayout.open(root);
  }

  private void uses(String ids) throws IOException {
    Files.writeString(
        root.resolve("world.ae"), "world hall { format = 2 language = 1 uses = [" + ids + "] }");
  }

  /// Adds the component with these files as its library, or with none.
  private void add(Map<String, String> library) throws IOException {
    add(library, false);
  }

  /// Puts the component with these files as its library in the place of the locked one.
  private void replace(Map<String, String> library) throws IOException {
    add(library, true);
  }

  private void add(Map<String, String> library, boolean replace) throws IOException {
    var bytes = new ByteArrayOutputStream();
    try (var jars = Files.list(JARS);
        var in = new ZipInputStream(Files.newInputStream(jars.findFirst().orElseThrow()));
        var out = new ZipOutputStream(bytes)) {
      for (ZipEntry entry = in.getNextEntry(); entry != null; entry = in.getNextEntry()) {
        out.putNextEntry(new ZipEntry(entry.getName()));
        in.transferTo(out);
        out.closeEntry();
      }
      for (var file : new TreeMap<>(library).entrySet()) {
        out.putNextEntry(new ZipEntry("META-INF/assembly/library/" + file.getKey()));
        out.write(file.getValue().getBytes(StandardCharsets.UTF_8));
        out.closeEntry();
      }
    }
    Path file = Files.write(root.resolve("shapes.jar"), bytes.toByteArray());
    var outcome =
        new Engine(layout())
            .addComponents(
                new ComponentSource.Files(List.of(file.toString()), replace),
                Engine.COMPONENT_READ_TIMEOUT,
                _ -> Optional.empty());
    assertInstanceOf(Outcome.Done.class, outcome, outcome.toString());
  }

  /// Plans against a world whose lowest layer is this content, and returns the plan's id.
  private String plan(Content ground) throws IOException {
    var outcome =
        new Engine(layout()).plan(snapshot(ground), store("registry", registry.toBytes()));
    assertInstanceOf(Outcome.Done.class, outcome, outcome.toString());
    return ((Outcome.Done<Planned>) outcome).value().planId();
  }

  private DigestPrefix snapshot(Content ground) throws IOException {
    var chunk = ApplySnapshots.layered(new ChunkPos(0, 0), ground);
    var snapshot = ApplySnapshots.snapshotOf(new Snapshot.Area(0, 0, 1, 1), List.of(chunk));
    return store("snapshots", snapshot.toBytes());
  }

  private DigestPrefix store(String kind, byte[] bytes) throws IOException {
    String digest = Fingerprint.of(bytes).digits();
    Path directory = Files.createDirectories(root.resolve(".ae-world").resolve(kind));
    Files.write(directory.resolve(digest + ".json"), bytes);
    return new DigestPrefix(digest);
  }

  private void apply(String plan, int receipt) throws IOException {
    try (var sandbox = new ScriptedMod();
        var live = new ScriptedMod()) {
      serve(sandbox, live, plan, receipt);
      var applied =
          new Applier(layout())
              .apply(
                  new DigestPrefix(plan.substring(2)),
                  "servers.json",
                  "sandbox",
                  ApplyMode.APPLY,
                  _ -> {});
      assertInstanceOf(ApplyOutcome.Applied.class, applied, applied.toString());
    }
  }

  /// Rolls back the first receipt, which applied this plan.
  private void rollBack(String plan) throws IOException {
    var rolled = rollBackFirst(plan, 2);
    assertInstanceOf(RollbackOutcome.RolledBack.class, rolled, rolled.toString());
  }

  /// Asks to roll back the first receipt, which applied this plan, under the receipt with this
  /// number.
  private RollbackOutcome rollBackFirst(String plan, int receipt) throws IOException {
    try (var sandbox = new ScriptedMod();
        var live = new ScriptedMod()) {
      serve(sandbox, live, plan, receipt);
      return new Rollbacker(layout()).rollBack(ApplyReplies.id(1), "servers.json", "sandbox");
    }
  }

  /// Servers that take the two cells of the plan under the receipt with this number.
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

  private SiteLock.Present lock() throws IOException {
    return ((Outcome.Done<SiteLock.Present>) SiteLock.read(layout())).value();
  }

  private ComponentsRemoved removed() throws IOException {
    var outcome = Engine.removeComponents(layout(), List.of(SHAPES));
    assertInstanceOf(Outcome.Done.class, outcome, outcome.toString());
    return ((Outcome.Done<ComponentsRemoved>) outcome).value();
  }

  private void assertBuilt(String step) throws IOException {
    var outcome = Engine.removeComponents(layout(), List.of(SHAPES));
    assertInstanceOf(Outcome.Refused.class, outcome, outcome.toString());
    var findings = ((Outcome.Refused<?>) outcome).findings();
    assertEquals(1, findings.size());
    assertEquals(Cause.BUILT, findings.getFirst().cause());
    String message = findings.getFirst().message();
    assertTrue(message.contains("built by the element tile") && message.contains(step), message);
  }
}
