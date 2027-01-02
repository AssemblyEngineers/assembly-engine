package org.assemblyengine.engine.plan;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.TreeMap;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonBoolean;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.SharedFindingExamples;
import org.assemblyengine.engine.WorldInspection;
import org.assemblyengine.engine.WorldLayout;
import org.assemblyengine.engine.WorldSettlement;
import org.assemblyengine.engine.apply.ScriptedMod;
import org.assemblyengine.engine.apply.ScriptedMod.Reply;
import org.assemblyengine.engine.apply.SharedWriter;
import org.assemblyengine.engine.command.ApplyMode;
import org.assemblyengine.engine.command.ApplyOutcome;
import org.assemblyengine.engine.command.DigestPrefix;
import org.assemblyengine.engine.command.RollbackOutcome;
import org.assemblyengine.engine.conversion.Conversion;
import org.assemblyengine.engine.conversion.evidence.PhysicalHistoryReads;
import org.assemblyengine.engine.conversion.evidence.SiteInventory;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.editor.EditorInputs;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.history.PendingOperation;
import org.assemblyengine.engine.index.Chunk;
import org.assemblyengine.engine.index.ChunkFile;
import org.assemblyengine.engine.index.IndexAcceptance;
import org.assemblyengine.engine.index.IndexChange;
import org.assemblyengine.engine.index.IndexFiles;
import org.assemblyengine.engine.index.IndexManifest;
import org.assemblyengine.engine.index.IndexReader;
import org.assemblyengine.engine.index.IndexRecord;
import org.assemblyengine.engine.index.IndexView;
import org.assemblyengine.engine.language.HeaderWriter;
import org.assemblyengine.engine.language.Headers;
import org.assemblyengine.engine.language.OpenedWorld;
import org.assemblyengine.engine.language.PhysicalReads;
import org.assemblyengine.engine.language.SiteDirectory;
import org.assemblyengine.engine.layout.WorldView;
import org.assemblyengine.engine.plan.cells.ClaimDesign;
import org.assemblyengine.engine.plan.cells.CoverageProof;
import org.assemblyengine.engine.plan.cells.HistoryFixtures;
import org.assemblyengine.engine.plan.cells.SharedCells;
import org.assemblyengine.engine.plan.cells.SharedRefresh;
import org.assemblyengine.engine.plan.cells.SharedRollback;
import org.assemblyengine.engine.plan.compose.WriteCell;
import org.assemblyengine.engine.plan.directory.PlanPaths;
import org.assemblyengine.engine.plan.directory.PlanReader;
import org.assemblyengine.engine.plan.directory.Staging;
import org.assemblyengine.engine.reader.Reading;
import org.assemblyengine.engine.receipt.ReceiptStore;
import org.assemblyengine.engine.receipt.RequestMasks;
import org.assemblyengine.engine.receipt.StoredReceipt;
import org.assemblyengine.engine.registry.ComponentRegistry;
import org.assemblyengine.engine.store.FileDurability;
import org.assemblyengine.engine.store.LockHolder;
import org.assemblyengine.engine.store.SnapshotCache;
import org.assemblyengine.engine.store.StoreReader;
import org.assemblyengine.engine.store.StoredKind;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.sync.protocol.Box;
import org.assemblyengine.sync.protocol.Cell;
import org.assemblyengine.sync.protocol.ChunkPos;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Failure;
import org.assemblyengine.sync.protocol.FailureCode;
import org.assemblyengine.sync.protocol.Info;
import org.assemblyengine.sync.protocol.Progress;
import org.assemblyengine.sync.protocol.Purpose;
import org.assemblyengine.sync.protocol.Registry;
import org.assemblyengine.sync.protocol.ScratchBox;
import org.assemblyengine.sync.protocol.Snapshot;
import org.assemblyengine.sync.protocol.SnapshotChunk;
import org.assemblyengine.sync.protocol.TransactionRequest;
import org.assemblyengine.sync.protocol.TransactionState;
import org.assemblyengine.world.Coordinates;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/// Compare plans through the locked entry, including the bytes excluded from plan identity.
class SharedPlanningTest {
  private static final String BUILD = Fingerprint.of(new byte[0]).text();
  private static final Position P = new Position(1, 1, 1);
  private static final Position R = new Position(1, 2, 1);
  private static final Position UPPER = new Position(1, 3, 1);
  private static final Position ABOVE = new Position(1, 4, 1);
  @TempDir Path root;
  private DigestPrefix snapshot;
  private DigestPrefix registry;
  private OpenedWorld acting;
  private Planner planner;

  /// Use a single captured chunk for every comparison.
  @BeforeEach
  void setup() throws IOException {
    write("world.ae", "world hall { format = 2 language = 1 }");
    write(
        ".ae-world/format.json",
        "{\"features\":[\"shared_claims\"],\"format\":2,\"world\":\"hall\"}");
    header("amber", 0, 0);
    dab("amber", 1, 1, "stone");
    acting = OpenedWorld.readAssembly(root, "amber");
    planner = new Planner(acting, BUILD, new ComponentRegistry.Session(), new SnapshotCache());
    var air =
        new Snapshot(
            "minecraft:overworld",
            0,
            0,
            16,
            new Snapshot.Area(0, 0, 1, 1),
            List.of(PlanData.air(0, 0, 16)));
    snapshot = store(StoredKind.SNAPSHOT, air.toBytes());
    registry = store(StoredKind.REGISTRY, PlanData.supported().toBytes());
    var initial =
        new ProtectionShares(
            "hall", Map.of("amber", new ProtectionShare("amber", acting.dimension(), List.of())));
    Files.write(root.resolve(ProtectionShareFile.PATH), ProtectionShareFile.write(initial));
    Files.write(
        root.resolve(".ae-world/protections.json"), ProtectionShareFile.serverBytes(initial));
  }

  private void write(String path, String content) throws IOException {
    var file = root.resolve(path);
    Files.createDirectories(file.getParent());
    Files.writeString(file, content);
  }

  /// Install the exact bytes under the digest used by planning.
  private DigestPrefix store(StoredKind kind, byte[] bytes) throws IOException {
    var directory = Files.createDirectories(root.resolve(kind.directory(acting)));
    var digest = StoreReader.digest(bytes);
    Files.write(directory.resolve(digest + ".json"), bytes);
    return new DigestPrefix(digest);
  }

  /// Give each assembly one chunk of bounds with a configurable lower edge.
  private void header(String name, int x, int y) throws IOException {
    write(
        name + "/assembly.ae",
        "assembly "
            + name
            + " { dimension = \"minecraft:overworld\" bounds = { min = ["
            + x
            + ","
            + y
            + ",0] max = ["
            + (x + 15)
            + ",15,15] } }");
  }

  /// One ordinary setter suffices to exercise both the header filter and the support rules.
  private void dab(String name, int x, int y, String block) throws IOException {
    String at = "[" + x + "," + y + ",1]";
    write(
        name + "/dabs.ae",
        "cells "
            + name
            + ".b { box = { min = "
            + at
            + " max = "
            + at
            + " } block = \"minecraft:"
            + block
            + "\" }");
  }

  private Planner.SharedPlan plan() throws IOException {
    return planner.planShared(snapshot, registry);
  }

  /// Publish through the same locked comparison as the read-only fixture.
  private String publish() throws IOException {
    return planner.publishShared(snapshot, registry, FileDurability.SYSTEM);
  }

  @Test
  void preservesBothFeaturesInThePlanAndReceipt() throws IOException {
    write(
        ".ae-world/format.json",
        "{\"features\":[\"published_values\",\"shared_claims\"],\"format\":2,\"world\":\"hall\"}");
    acting = OpenedWorld.readAssembly(root, "amber");
    planner = new Planner(acting, BUILD, new ComponentRegistry.Session(), new SnapshotCache());
    var features =
        new JsonArray(List.of(new JsonString("published_values"), new JsonString("shared_claims")));
    var id = publish();
    var directory = root.resolve(PlanPaths.directory(acting, id));
    assertEquals(features, fields(directory.resolve("manifest.json")).get("features"));
    assertEquals(features, fields(directory.resolve("claims.json")).get("features"));
    var receipt = Planner.prepareSharedWrite(acting, id, OptionalInt.empty(), target());
    assertEquals(receipt, receipts().getLast());
    var entry = root.resolve(new ReceiptStore(acting).directory()).resolve(receipt.id());
    assertEquals(features, fields(entry.resolve("receipt.json")).get("features"));
    assertEquals(features, fields(entry.resolve("claims.json")).get("features"));
  }

  /// A command review and the publication must use the same selected inputs and hashed bytes.
  @Test
  void previewsPublishesAndChecksTheSelectedPlan() throws IOException {
    var snapshotPrefix = new DigestPrefix(snapshot.digits().substring(0, 12));
    var registryPrefix = new DigestPrefix(registry.digits().substring(0, 12));
    var stage = OptionalInt.of(1);
    var before = SiteInventory.converted(acting).entries();
    var preview =
        assertInstanceOf(
            SharedPlanning.Preview.class,
            SharedPlanning.preview(planner, snapshotPrefix, registryPrefix, stage));
    assertEquals(before, SiteInventory.converted(acting).entries());
    assertEquals(
        "ae plan --assembly amber --snapshot <hash> --registry <hash> --stage 1",
        preview.review().next());
    var original = planner.planShared(snapshot, registry, 1).files();
    assertEquals(original.planId(), preview.planId());
    assertFalse(Files.exists(root.resolve(".ae-world/plans")));
    assertTrue(preview.review().next().startsWith("ae plan --assembly amber"));
    var calls = new ArrayList<String>();
    var published =
        assertInstanceOf(
            SharedPlanning.Published.class,
            SharedPlanning.publish(
                planner, snapshotPrefix, registryPrefix, stage, () -> calls.add("decided")));
    var plan = published.plan();
    assertEquals(List.of("decided"), calls);
    assertEquals(preview.planId(), plan.planId());
    assertEquals(preview.findings(), plan.findings());
    assertEquals(original.snapshot(), plan.publication().orElseThrow().requestedSnapshot());
    assertEquals(original.snapshot(), plan.publication().orElseThrow().effectiveSnapshot());
    for (var file : original.files().entrySet()) {
      assertArrayEquals(
          file.getValue(), Files.readAllBytes(root.resolve(plan.path()).resolve(file.getKey())));
    }
    assertTrue(published.review().next().startsWith("ae apply " + plan.planId()));
    var checked =
        assertInstanceOf(
            SharedPlanning.Checked.class,
            SharedPlanning.check(acting, plan.planId(), OptionalInt.of(0)));
    assertEquals(plan.planId(), checked.plan().planId());
    assertEquals(published.review().next(), checked.next());
    Files.delete(coverage(plan.planId()));
    var refused =
        assertInstanceOf(
            SharedPlanning.Refused.class,
            SharedPlanning.check(acting, plan.planId(), OptionalInt.empty()));
    assertTrue(refused.message().contains("coverage"));
    assertEquals(plan.planId(), publishWithReview(stage).plan().planId());
    assertTrue(Files.exists(coverage(plan.planId())));
  }

  /// An existing publication lock must be acquired only once during a preview.
  @Test
  void previewsAnAlreadyPublishedPlan() throws IOException {
    var id = publish();
    var before = SiteInventory.converted(acting).entries();
    var preview =
        assertTimeoutPreemptively(
            Duration.ofSeconds(15),
            () -> SharedPlanning.preview(planner, snapshot, registry, OptionalInt.empty()));
    assertEquals(id, assertInstanceOf(SharedPlanning.Preview.class, preview).planId());
    assertEquals(before, SiteInventory.converted(acting).entries());
  }

  /// Require a published result even when the plan itself blocks.
  private SharedPlanning.Published publishWithReview(OptionalInt stage) throws IOException {
    return assertInstanceOf(
        SharedPlanning.Published.class,
        SharedPlanning.publish(planner, snapshot, registry, stage, () -> {}));
  }

  /// Keep the underlying design diagnostics even when the comparison cannot finish.
  @Test
  void reportsTheOriginalRefusalBeforePublication() throws IOException {
    write("amber/dabs.ae", "cells amber.b {");
    var before = SiteInventory.converted(acting).entries();
    var preview =
        assertInstanceOf(
            SharedPlanning.Refused.class,
            SharedPlanning.preview(planner, snapshot, registry, OptionalInt.empty()));
    assertEquals(before, SiteInventory.converted(acting).entries());
    var refusal =
        assertInstanceOf(
            SharedPlanning.Refused.class,
            SharedPlanning.publish(
                planner,
                snapshot,
                registry,
                OptionalInt.empty(),
                () -> {
                  throw new AssertionError("A refused design cannot publish.");
                }));
    assertFalse(refusal.findings().isEmpty());
    assertEquals(preview.findings(), refusal.findings());
    assertTrue(refusal.message().contains("amber"));
    assertFalse(Files.exists(root.resolve(".ae-world/plans")));
  }

  /// The same header diagnostic must survive each command's locked reopen.
  @Test
  void reportsInvalidHeadersAndReceiptEntries() throws IOException {
    var id = publish();
    var stage = OptionalInt.empty();
    write("amber/assembly.ae", "assembly amber {");
    var invalid = assertThrows(WorldView.Invalid.class, () -> OpenedWorld.readAll(root));
    var preview =
        assertInstanceOf(
            SharedPlanning.Refused.class,
            SharedPlanning.preview(planner, snapshot, registry, stage));
    assertEquals(List.of(invalid.finding().orElseThrow()), preview.findings());
    assertTrue(preview.message().contains("amber/assembly.ae"));
    assertEquals(preview, SharedPlanning.publish(planner, snapshot, registry, stage, () -> {}));
    assertEquals(preview, SharedPlanning.check(acting, id, stage));
    header("amber", 0, 0);
    write(".ae-world/history/entries/notes.txt", "notes");
    var history =
        assertInstanceOf(
            SharedPlanning.Refused.class,
            SharedPlanning.preview(planner, snapshot, registry, stage));
    assertEquals(
        "AE4407 .ae-world/history/entries/notes.txt is not a receipt directory"
            + " Run ae world inspect to check the world.",
        history.message());
    assertEquals(history, SharedPlanning.publish(planner, snapshot, registry, stage, () -> {}));
    assertEquals(history, SharedPlanning.check(acting, id, stage));
  }

  /// A finished foreign design can win without supplying the block to place.
  @Test
  void reportsConflictsAndTheDifferenceBetweenWinners() throws IOException {
    header("blue", 0, 0);
    dab("blue", 1, 1, "dirt");
    var conflict = publishWithReview(OptionalInt.empty());
    assertTrue(conflict.review().blocking());
    assertEquals("AE4401", conflict.review().findings().getFirst().code());
    assertTrue(conflict.review().next().startsWith("ae plan --assembly amber"));
    assertInstanceOf(
        SharedPlanning.Refused.class,
        SharedPlanning.check(acting, conflict.plan().planId(), OptionalInt.of(0)));
    write("world.ae", "world hall { format = 2 language = 1 } yields amber { to = [blue] }");
    var review = publishWithReview(OptionalInt.empty()).review();
    assertFalse(review.blocking());
    assertEquals(List.of("blue"), review.unplannedAssemblies());
    assertEquals("AE4402", review.findings().getFirst().code());
    var proposed = review.proposals().getFirst();
    assertEquals(P, proposed.at());
    assertEquals(PlanData.DIRT, proposed.intended().orElseThrow().content());
    assertEquals(PlanData.STONE, proposed.built().orElseThrow().content());
  }

  private Path coverage(String id) {
    return root.resolve(PlanPaths.coverage(acting, id));
  }

  private Path shares() {
    return root.resolve(ProtectionShareFile.PATH);
  }

  private Path server() {
    return root.resolve(".ae-world/protections.json");
  }

  /// Place one guard on the snapshot row, independently of the assembly bounds.
  private void protect(String assembly, int x, String exception) throws IOException {
    var at = "[" + x + ",1,1]";
    write(
        assembly + "/guard.ae",
        "protection guard { box = { min = " + at + " max = " + at + " } " + exception + " }");
  }

  /// The second assembly starts above the first.
  private Headers.Assembly addition() {
    return new Headers.Assembly(
        "loft",
        acting.dimension(),
        new org.assemblyengine.extension.api.space.Box(
            new Position(0, 16, 0), new Position(15, 31, 15)));
  }

  /// Retain an unrelated feature across activation.
  private OpenedWorld ordinary() throws IOException {
    Files.delete(shares());
    write(
        ".ae-world/format.json",
        "{\"features\":[\"published_values\"],\"format\":2,\"world\":\"hall\"}");
    return OpenedWorld.open(root);
  }

  @Test
  void activatesBeforeFirstFetch() throws IOException {
    var existing = ordinary();
    Files.delete(server());
    for (var kind : StoredKind.values()) {
      var directory = root.resolve(kind.directory(existing));
      Files.delete(
          directory.resolve(
              kind.fileName((kind == StoredKind.SNAPSHOT ? snapshot : registry).digits())));
      Files.delete(directory);
    }
    var publication = new ActivationPublication(root, FileDurability.SYSTEM);
    var before = SiteInventory.converted(existing).entries();
    var preview = publication.preview(existing, addition());
    assertEquals(
        "Deleting an element used to leave its blocks standing, but from now on in every assembly"
            + " of this world it takes them out and brings back what stood there or what another"
            + " element still claims.",
        preview.deletionNotice());
    assertEquals(before, SiteInventory.converted(existing).entries());
    assertEquals(preview.fingerprint(), publication.preview(existing, addition()).fingerprint());
    publication.confirm(existing, preview);
    assertEquals(
        List.of("amber", "loft"),
        OpenedWorld.readAll(root).stream().map(OpenedWorld::assembly).toList());
    var sibling = OpenedWorld.readAssembly(root, "loft");
    var shares = new SharedPublication(sibling, FileDurability.SYSTEM).readCommitted();
    assertEquals(Set.of("amber"), shares.shares().keySet());
    assertTrue(shares.serverList().boxes().isEmpty());
    assertFalse(Files.exists(root.resolve(".ae-world/ownership/manifest.json")));
  }

  @Test
  void bindsComponentDeclarationsWithoutACompletedSolve() throws IOException {
    installStaleNeighbor();
    Files.delete(root.resolve("blue/assembly.ae"));
    Files.delete(root.resolve("blue/data/solved/front.solved"));
    Files.move(root.resolve("blue/data"), root.resolve("amber/data"));
    write(
        "amber/pane.ae", Files.readString(root.resolve("blue/pane.ae")).replace("blue.", "amber."));
    Files.delete(root.resolve("blue/pane.ae"));
    Files.delete(root.resolve("blue"));
    var existing = ordinary();
    var publication = new ActivationPublication(root, FileDurability.SYSTEM);
    var preview = publication.preview(existing, addition());
    write("amber/pane.ae", "pane amber.front { unknown = 1 }");
    var failure =
        assertThrows(ClaimDesign.Refusal.class, () -> publication.confirm(existing, preview));
    assertTrue(
        failure.findings().stream().anyMatch(finding -> finding.message().contains("unknown")));
    assertFalse(Files.exists(root.resolve("loft")));
  }

  @ParameterizedTest
  @ValueSource(strings = {"snapshot", "\"solved/row.box\""})
  void namesAnUnresolvedBoxAndKeepsItsFinding(String value) throws IOException {
    var existing = ordinary();
    write("amber/guard.ae", "protection boundary { box = " + value + " }");
    var before = SiteInventory.converted(existing).entries();
    var publication = new ActivationPublication(root, FileDurability.SYSTEM);
    var failure =
        assertThrows(ClaimDesign.Refusal.class, () -> publication.preview(existing, addition()));
    assertTrue(failure.getMessage().contains("Protection boundary"), failure.getMessage());
    var finding = failure.findings().getFirst();
    assertTrue(failure.getMessage().contains(finding.code().text()));
    assertTrue(failure.getMessage().contains(finding.message()));
    assertTrue(
        failure
            .getMessage()
            .contains("ae plan --assembly amber --snapshot <hash> --registry <hash>"));
    assertEquals(before, SiteInventory.converted(existing).entries());
  }

  @Test
  void preservesEarlierBoxesUntilTheirAssemblyPublishes() throws IOException {
    var existing = ordinary();
    protect("amber", 4, "");
    selectAssembly("amber");
    assertInstanceOf(Outcome.Done.class, planner.plan(snapshot, registry));
    var earlier = Files.readAllBytes(server());
    protect("amber", 5, "");
    write(
        "amber/exception.ae",
        "protection passage { box = { min = [1,1,1] max = [1,1,1] } allows = [amber.b] }");
    var publication = new ActivationPublication(root, FileDurability.SYSTEM);
    var preview = publication.preview(existing, addition());
    assertEquals(5, preview.protections().added().getFirst().min().x());
    assertEquals(4, preview.protections().retained().getFirst().min().x());
    assertArrayEquals(earlier, Files.readAllBytes(server()));
    publication.confirm(existing, preview);
    selectAssembly("loft");
    var shares = new SharedPublication(acting, FileDurability.SYSTEM).readCommitted();
    assertEquals(
        List.of(4L, 5L), shares.serverList().boxes().stream().map(box -> box.min().x()).toList());
    assertFalse(
        shares.shares().get("amber").blocks("amber.b", acting.dimension(), Coordinates.toSync(P)));
    header("loft", 0, 0);
    dab("loft", 4, 1, "stone");
    selectAssembly("loft");
    var refused = assertThrows(ClaimDesign.Refusal.class, this::plan);
    assertTrue(refused.getMessage().contains("protected by assembly amber"), refused.getMessage());
    selectAssembly("amber");
    publish();
    var after = new SharedPublication(acting, FileDurability.SYSTEM).readCommitted();
    assertTrue(after.shares().get("amber").previous().isEmpty());
    assertEquals(5, after.serverList().boxes().getFirst().min().x());
    assertEquals(1, after.serverList().boxes().size());
    selectAssembly("loft");
    plan();
  }

  @Test
  void refusesDamagedOwnershipOutsideTheNewBounds() throws IOException {
    Files.delete(shares());
    var chunk =
        buildEarlierUnit(new IndexManifest.Role("body", 1, false), EarlierMembers.LOWER_ONLY);
    Files.delete(root.resolve("amber/dabs.ae"));
    var existing = OpenedWorld.open(root);
    var publication = new ActivationPublication(root, FileDurability.SYSTEM);
    var preview = publication.preview(existing, addition());
    var file = root.resolve(IndexReader.directory(existing)).resolve(chunk.path());
    Files.writeString(file, "{}");
    assertThrows(ClaimDesign.Refusal.class, () -> publication.preview(existing, addition()));
    assertThrows(ClaimDesign.Refusal.class, () -> publication.confirm(existing, preview));
    assertFalse(Files.exists(root.resolve("loft")));
    assertFalse(Files.exists(shares()));
  }

  /// An edit outside the protection boxes still changes the checked inputs.
  @Test
  void activationChecksInputsAndRequiresAnAbsentDirectory() throws IOException {
    var existing = ordinary();
    Files.delete(server());
    var publication = new ActivationPublication(root, FileDurability.SYSTEM);
    var preview = publication.preview(existing, addition());
    dab("amber", 2, 1, "stone");
    assertThrows(ClaimDesign.Refusal.class, () -> publication.confirm(existing, preview));
    var fresh = publication.preview(existing, addition());
    var directory = Files.createDirectory(root.resolve("loft"));
    assertThrows(ClaimDesign.Refusal.class, () -> publication.confirm(existing, fresh));
    assertFalse(Files.exists(shares()));
    assertFalse(Files.exists(server()));
    assertFalse(Files.exists(root.resolve(OpenedWorld.ACTIVATION)));
    Files.delete(directory);
    publication.confirm(existing, fresh);
    var sibling = OpenedWorld.readAssembly(root, "loft");
    assertEquals(List.of("published_values", "shared_claims"), sibling.features());
    assertEquals(addition().bounds(), sibling.bounds());
    assertArrayEquals(
        HeaderWriter.canonical(
            "loft/assembly.ae",
            HeaderWriter.assembly("loft", sibling.dimension(), sibling.bounds())),
        Files.readAllBytes(directory.resolve("assembly.ae")));
    assertEquals(
        Set.of("amber"),
        new SharedPublication(sibling, FileDurability.SYSTEM).readCommitted().shares().keySet());
    assertFalse(Files.exists(root.resolve(".ae-world/ownership/manifest.json")));
    assertFalse(publication.recover());
  }

  /// The first preview must not leave lock files or an ownership directory, even on refusal.
  @Test
  void activationPreviewPreservesPristineInventory() throws IOException {
    var existing = ordinary();
    var publication = new ActivationPublication(root, FileDurability.SYSTEM);
    var before = SiteInventory.converted(existing).entries();
    publication.preview(existing, addition());
    assertEquals(before, SiteInventory.converted(existing).entries());
    write("amber/guard.ae", "broken");
    var invalid = SiteInventory.converted(existing).entries();
    assertThrows(ClaimDesign.Refusal.class, () -> publication.preview(existing, addition()));
    assertEquals(invalid, SiteInventory.converted(existing).entries());
  }

  /// The first writer must persist the new lock entry before publishing the decision.
  @Test
  void activationForcesOwnershipBeforeTheMarker() throws IOException {
    var existing = ordinary();
    var marker = root.resolve(OpenedWorld.ACTIVATION);
    var ownership = root.resolve(".ae-world/ownership");
    var forced = new ArrayList<Path>();
    var publication =
        new ActivationPublication(
            root,
            (path, channel) -> {
              if (Files.exists(marker)) throw new IOException("Interrupted");
              FileDurability.SYSTEM.force(path, channel);
              forced.add(path);
            });
    var preview = publication.preview(existing, addition());
    assertTrue(Files.notExists(ownership));
    assertThrows(IOException.class, () -> publication.confirm(existing, preview));
    assertTrue(Files.exists(marker));
    assertTrue(Files.isRegularFile(ownership.resolve("lock")));
    assertTrue(forced.contains(ownership));
    assertTrue(forced.lastIndexOf(ownership) < forced.lastIndexOf(existing.store()));
    assertTrue(new ActivationPublication(root, FileDurability.SYSTEM).recover());
  }

  /// Convert a checked site with or without its original receipt and numerical index.
  private OpenedWorld converted(Path world, boolean imported) throws IOException {
    var fixtures = Path.of(System.getProperty("assembly.fixtureRoot"));
    var inputs = new TreeMap<>(Map.of("plan-directory/door-and-floor-removed", "."));
    if (imported) {
      inputs.put("receipt/doorway-twice/receipts/r-000000000001", "receipts/r-000000000001");
      inputs.put("index/merged-doorway/index", "index");
    }
    for (var entry : inputs.entrySet()) {
      var source = fixtures.resolve(entry.getKey());
      var target = Files.createDirectories(world.resolve(entry.getValue()));
      try (var paths = Files.walk(source)) {
        for (var path : paths.filter(p -> !p.equals(source)).toList()) {
          Files.copy(path, target.resolve(source.relativize(path)));
        }
      }
    }
    var preview = Conversion.preview(world, "bay");
    var fingerprint = (JsonString) preview.members().get("fingerprint");
    assertEquals(
        new JsonString("converted"),
        Conversion.convert(world, "bay", fingerprint.value()).members().get("status"));
    var existing = OpenedWorld.open(world);
    Files.delete(world.resolve("bay/doorway.ae"));
    for (var kind : List.of(StoredKind.SNAPSHOT, StoredKind.REGISTRY)) {
      var directory = Files.createDirectories(world.resolve(kind.directory(existing)));
      var name = kind.fileName((kind == StoredKind.SNAPSHOT ? snapshot : registry).digits());
      Files.copy(root.resolve(kind.directory(acting)).resolve(name), directory.resolve(name));
    }
    return existing;
  }

  /// Even an empty import must provide the sealed evidence required by the enabled reader.
  @Test
  void activationRequiresInventoryForAnEmptyImport(@TempDir Path world) throws IOException {
    var existing = converted(world, false);
    var publication = new ActivationPublication(world, FileDurability.SYSTEM);
    var preview = publication.preview(existing, addition());
    var inventory = world.resolve(".ae-world/conversion.json");
    Files.delete(inventory);
    assertThrows(ClaimDesign.Refusal.class, () -> publication.preview(existing, addition()));
    Files.writeString(inventory, "{}");
    assertThrows(ClaimDesign.Refusal.class, () -> publication.confirm(existing, preview));
    assertFalse(Files.exists(world.resolve(OpenedWorld.ACTIVATION)));
    assertFalse(Files.exists(world.resolve("loft")));
  }

  /// Recovery must recognize the consumed scope removal and retain the original receipt bytes.
  @Test
  void activationRecoversAfterRemovingImportedScope(@TempDir Path world) throws IOException {
    var existing = converted(world, true);
    var marker = world.resolve(OpenedWorld.ACTIVATION);
    var scope = world.resolve(".ae-world/ownership/scope.json");
    var receipt = world.resolve(".ae-world/history/entries/r-000000000001/receipt.json");
    var recorded = Files.readAllBytes(receipt);
    var publication =
        new ActivationPublication(
            world,
            (path, channel) -> {
              if (Files.exists(marker) && Files.notExists(scope))
                throw new IOException("Interrupted");
              FileDurability.SYSTEM.force(path, channel);
            });
    var preview = publication.preview(existing, addition());
    assertTrue(preview.decision().changes().containsKey(ActivationDecision.SCOPE));
    assertThrows(IOException.class, () -> publication.confirm(existing, preview));
    assertTrue(Files.exists(marker));
    assertTrue(Files.notExists(scope));
    assertTrue(Files.notExists(world.resolve("loft")));
    assertTrue(new ActivationPublication(world, FileDurability.SYSTEM).recover());
    var sibling = OpenedWorld.readAssembly(world, "loft");
    assertInstanceOf(Reading.Accepted.class, IndexReader.inventory(sibling));
    assertTrue(PendingOperation.read(sibling).isEmpty());
    assertArrayEquals(recorded, Files.readAllBytes(receipt));
  }

  /// A failed force before the decision leaves only scratch. A retry checks everything again.
  @Test
  void activationRetriesUncommittedStaging() throws IOException {
    var existing = ordinary();
    var publication =
        new ActivationPublication(
            root,
            (path, channel) -> {
              if (path.endsWith("assembly.ae")) throw new IOException("Interrupted");
              FileDurability.SYSTEM.force(path, channel);
            });
    var preview = publication.preview(existing, addition());
    assertThrows(IOException.class, () -> publication.confirm(existing, preview));
    assertFalse(publication.recover());
    assertEquals(existing.features(), OpenedWorld.open(root).features());
    assertFalse(Files.exists(shares()));
    new ActivationPublication(root, FileDurability.SYSTEM).confirm(existing, preview);
    assertEquals(2, OpenedWorld.readAll(root).size());
  }

  /// Prepare one live companion, a retired span and an updated server list.
  private OpenedWorld earlierWorld() throws IOException {
    Files.delete(shares());
    buildEarlierUnit(new IndexManifest.Role("body", 1, false), EarlierMembers.LOWER_ONLY);
    header("amber", 0, 0);
    dab("amber", 5, 1, "dirt");
    protect("amber", 3, "");
    return OpenedWorld.open(root);
  }

  /// Stop before the first move and again after each installed target, including the final format.
  @Test
  void activationRecoversEveryPrefixWithoutRecompiling() throws IOException {
    var existing = earlierWorld();
    write(
        ".ae-world/protections.json",
        "{\"protections\":[{\"dimension\":\"minecraft:overworld\","
            + "\"max\":[4,1,1],\"min\":[4,1,1]}],\"site\":\"hall\"}");
    var receipt = root.resolve(".ae-world/history/entries/r-000000000001/receipt.json");
    var recorded = Files.readAllBytes(receipt);
    var marker = root.resolve(OpenedWorld.ACTIVATION);
    var stage = root.resolve(".ae-world/.activation-next");
    var publication = new ActivationPublication(root, FileDurability.SYSTEM);
    var preview = publication.preview(existing, addition());
    var order = preview.decision().order();
    for (int cut = 0; cut <= order.size(); cut++) {
      int count = order.size() - cut;
      var interrupted =
          new ActivationPublication(
              root,
              (file, channel) -> {
                if (Files.exists(marker) && Files.exists(stage)) {
                  try (var sources = Files.list(stage)) {
                    if (sources.count() == count) throw new IOException("Interrupted");
                  }
                }
                FileDurability.SYSTEM.force(file, channel);
              });
      if (cut == 0) {
        assertThrows(IOException.class, () -> interrupted.confirm(existing, preview));
        write("amber/guard.ae", "broken");
      } else {
        assertThrows(IOException.class, interrupted::recover);
      }
      assertTrue(Files.exists(marker));
      assertThrows(WorldView.Invalid.class, () -> OpenedWorld.readAll(root));
      assertThrows(EngineIoException.class, () -> OpenedWorld.requireWritable(existing));
      assertArrayEquals(recorded, Files.readAllBytes(receipt));
      for (var path : order.subList(0, cut)) {
        assertEquals(
            preview.decision().change(path).after().orElseThrow(),
            Fingerprint.of(Files.readAllBytes(root.resolve(path))));
      }
    }
    assertTrue(publication.recover());
    assertFalse(publication.recover());
    assertFalse(Files.exists(stage));
    var sibling = OpenedWorld.readAssembly(root, "loft");
    assertInstanceOf(Reading.Accepted.class, IndexReader.inventory(sibling));
    assertArrayEquals(recorded, Files.readAllBytes(receipt));
    var recovered = new SharedPublication(sibling, FileDurability.SYSTEM).readCommitted();
    assertEquals(preview.protections().share(), recovered.shares().get("amber"));
    assertEquals(2, recovered.serverList().boxes().size());
  }

  /// A changed late target must block even the first move.
  @Test
  void activationRefusesInterferenceBeforeMovingAnySource() throws IOException {
    var existing = earlierWorld();
    var marker = root.resolve(OpenedWorld.ACTIVATION);
    var publication =
        new ActivationPublication(
            root,
            (path, channel) -> {
              if (Files.exists(marker)) throw new IOException("Interrupted");
              FileDurability.SYSTEM.force(path, channel);
            });
    var preview = publication.preview(existing, addition());
    assertThrows(IOException.class, () -> publication.confirm(existing, preview));
    var recovery = new ActivationPublication(root, FileDurability.SYSTEM);
    var stage = root.resolve(".ae-world/.activation-next");
    var receipt = root.resolve(".ae-world/history/entries/r-000000000001/receipt.json");
    for (var file :
        List.of(
            marker,
            stage.resolve("header/assembly.ae"),
            server(),
            receipt,
            root.resolve(".ae-world/ownership/manifest.json"))) {
      var bytes = Files.readAllBytes(file);
      Files.writeString(file, "changed");
      assertThrows(ClaimDesign.Refusal.class, recovery::recover);
      assertFalse(Files.exists(shares()));
      Files.write(file, bytes);
    }
    var pending = Files.createFile(root.resolve(".ae-world/ownership/pending.json"));
    assertThrows(ClaimDesign.Refusal.class, recovery::recover);
    Files.delete(pending);
    for (var path : List.of("index", "receipts", ".ae-world/history/entries/r-000000000003")) {
      var directory = Files.createDirectory(root.resolve(path));
      assertThrows(IOException.class, recovery::recover);
      assertFalse(Files.exists(shares()));
      Files.delete(directory);
    }
    for (var path : List.of(".ae-world/.publish.lock", ".ae-world/ownership/lock")) {
      var lock = root.resolve(path);
      var held = Files.move(lock, root.resolve("saved-lock"));
      assertThrows(EngineIoException.class, recovery::recover);
      assertTrue(Files.notExists(lock));
      Files.move(held, lock);
    }
    var installed =
        Files.move(
            stage.resolve(Fingerprint.of(new JsonString(ActivationDecision.SERVER)).digits()),
            server(),
            java.nio.file.StandardCopyOption.REPLACE_EXISTING);
    assertThrows(ClaimDesign.Refusal.class, recovery::recover);
    assertFalse(Files.exists(shares()));
    assertTrue(Files.exists(installed));
    assertTrue(Files.exists(marker));
  }

  /// A preview checks the live design each time, including guards the legacy list cannot express.
  @Test
  void activationUsesOnlyTheCheckedExistingDesign() throws IOException {
    Files.delete(shares());
    var format = "{\"features\":[],\"format\":2,\"world\":\"hall\"}";
    write(".ae-world/format.json", format);
    var existing = OpenedWorld.open(root);
    var legacy = Files.readAllBytes(server());
    protect("amber", 1, "allows = [amber.b]");
    var activation = Planner.prepareActivation(existing);
    assertTrue(activation.ownership().files().isEmpty());
    assertTrue(activation.ownership().previous().isEmpty());
    var preview = activation.protections();
    assertEquals(
        List.of("amber.b"), preview.shares().get("amber").protections().getFirst().allows());
    assertArrayEquals(legacy, ProtectionShareFile.serverBytes(preview));
    protect("amber", 3, "");
    var changed = Planner.prepareActivation(existing).protections();
    assertNotEquals(preview, changed);
    assertEquals(1, changed.serverList().boxes().size());
    write("amber/guard.ae", "broken");
    assertThrows(ClaimDesign.Refusal.class, () -> Planner.prepareActivation(existing));
    assertArrayEquals(legacy, Files.readAllBytes(server()));
    assertEquals(format, Files.readString(root.resolve(".ae-world/format.json")));
    assertFalse(Files.exists(shares()));
  }

  /// The other assembly can publish even when its own bounds are distant. A deleted folder cannot
  /// remove a guard, and a broken distant design must not be compiled.
  @Test
  void keepsPublishedDistantAndDeletedProtections() throws IOException {
    protect("amber", 4, "");
    publish();
    header("blue", 256, 0);
    protect("blue", 5, "");
    var blue =
        new Planner(
            OpenedWorld.readAssembly(root, "blue"),
            BUILD,
            new ComponentRegistry.Session(),
            new SnapshotCache());
    blue.publishShared(snapshot, registry, FileDurability.SYSTEM);
    var both = Files.readAllBytes(server());
    assertEquals(
        2,
        ((Reading.Accepted<ProtectionsFile.Content>) ProtectionsFile.read(acting))
            .value()
            .boxes()
            .size());
    write("blue/guard.ae", "broken");
    assertTrue(plan().unplannedCandidates().isEmpty());
    publish();
    assertArrayEquals(both, Files.readAllBytes(server()));
    Files.delete(root.resolve("blue/guard.ae"));
    Files.delete(root.resolve("blue/assembly.ae"));
    Files.delete(root.resolve("blue"));
    publish();
    assertArrayEquals(both, Files.readAllBytes(server()));
    dab("amber", 5, 1, "stone");
    var blocked = assertThrows(ClaimDesign.Refusal.class, this::publish);
    assertTrue(blocked.getMessage().contains("blue"));
    assertTrue(blocked.getMessage().contains("amber"));
  }

  /// Keep the overlap and the old plan even when the original opening assembly disappears.
  private String removedAmber() throws IOException {
    write("amber/guard.ae", "protection guard { box = { min = [4,1,1] max = [5,1,1] } }");
    var id = publish();
    header("blue", 256, 0);
    protect("blue", 4, "");
    var blue = OpenedWorld.readAssembly(root, "blue");
    new Planner(blue, BUILD, new ComponentRegistry.Session(), new SnapshotCache())
        .publishShared(snapshot, registry, FileDurability.SYSTEM);
    Files.move(root.resolve("amber"), root.resolve("removed"));
    Files.delete(root.resolve("removed/assembly.ae"));
    return id;
  }

  private ProtectionShares.Removal preview(SharedPublication publication) throws IOException {
    return ((Reading.Accepted<ProtectionShares.Removal>) publication.previewRemoval("amber"))
        .value();
  }

  private Fingerprint removalFingerprint(DropProtections.Report report) {
    var data = report.data().members();
    var print = Fingerprint.of(data.get("preview"));
    assertEquals(new JsonString(print.text()), data.get("fingerprint"), report.text());
    return print;
  }

  private JsonObject removalChanges(DropProtections.Report report) {
    var preview = (JsonObject) report.data().members().get("preview");
    return (JsonObject) preview.members().get("changes");
  }

  /// A refusal cannot provide a usable confirmation.
  private void assertBlocked(DropProtections.Report report) {
    var data = report.data().members();
    assertFalse(data.containsKey("fingerprint"));
    assertFalse(data.containsKey("next"));
    var preview = (JsonObject) data.get("preview");
    assertFalse(((JsonArray) preview.members().get("refusals")).elements().isEmpty());
  }

  @Test
  void previewsEmptyRemovalWithoutCreatingFirstLocks() throws IOException {
    header("blue", 0, 0);
    Files.move(root.resolve("amber"), root.resolve("removed"));
    Files.delete(root.resolve("removed/assembly.ae"));
    selectAssembly("blue");
    var before = SiteInventory.converted(acting).entries();
    var preview = DropProtections.preview(acting, "amber");
    var fingerprint = removalFingerprint(preview);
    assertEquals(before, SiteInventory.converted(acting).entries());
    assertFalse(Files.exists(root.resolve(".ae-world/ownership/lock")));
    assertFalse(Files.exists(root.resolve(".ae-world/.publish.lock")));
    assertEquals(JsonInteger.of(0), removalChanges(preview).members().get("built_blocks"));
    assertEquals(new JsonArray(List.of()), removalChanges(preview).members().get("planning"));
    assertEquals(new JsonArray(List.of()), removalChanges(preview).members().get("server"));
    assertBlocked(DropProtections.preview(acting, "blue"));
    assertBlocked(DropProtections.preview(acting, "missing"));
    assertBlocked(DropProtections.preview(acting, "../blue"));
    assertEquals(before, SiteInventory.converted(acting).entries());
    var confirmed = DropProtections.confirm(acting, "amber", fingerprint);
    assertEquals(JsonBoolean.TRUE, confirmed.data().members().get("confirmed"));
    assertBlocked(DropProtections.confirm(acting, "amber", fingerprint));
  }

  @Test
  void bindsTheConversionEvidenceEvenWithoutReceipts(@TempDir Path world) throws IOException {
    var existing = converted(world, false);
    var activation = new ActivationPublication(world, FileDurability.SYSTEM);
    activation.confirm(existing, activation.preview(existing, addition()));
    Files.move(world.resolve("bay"), world.resolve("removed"));
    Files.delete(world.resolve("removed/assembly.ae"));
    var sibling = OpenedWorld.readAssembly(world, "loft");
    var preview = DropProtections.preview(sibling, "bay");
    var print = removalFingerprint(preview);
    var data = (JsonObject) preview.data().members().get("preview");
    var inputs = (JsonObject) data.members().get("inputs");
    var inventory = world.resolve(".ae-world/conversion.json");
    var archive = world.resolve(".ae-world/undo.pack");
    assertEquals(fingerprint(inventory), inputs.members().get(".ae-world/conversion.json"));
    assertEquals(fingerprint(archive), inputs.members().get(".ae-world/undo.pack"));
    var shares = world.resolve(ProtectionShareFile.PATH);
    var original = Files.readAllBytes(shares);
    Files.delete(archive);
    var withoutArchive = DropProtections.preview(sibling, "bay");
    assertNotEquals(print, removalFingerprint(withoutArchive));
    assertBlocked(DropProtections.confirm(sibling, "bay", print));
    assertArrayEquals(original, Files.readAllBytes(shares));
    Files.delete(inventory);
    var refused = DropProtections.preview(sibling, "bay");
    assertBlocked(refused);
    assertTrue(refused.text().contains(".ae-world/conversion.json"));
    assertBlocked(DropProtections.confirm(sibling, "bay", removalFingerprint(withoutArchive)));
    assertArrayEquals(original, Files.readAllBytes(shares));
  }

  @Test
  void reportsUnexpectedReceiptEntriesBeforeRemovingProtections() throws IOException {
    removedAmber();
    selectAssembly("blue");
    var print = removalFingerprint(DropProtections.preview(acting, "amber"));
    var entries = Files.createDirectories(root.resolve(ReceiptStore.directory(acting)));
    Files.writeString(entries.resolve("notes.txt"), "notes");
    var before = SiteInventory.converted(acting).entries();
    var preview = DropProtections.preview(acting, "amber");
    assertBlocked(preview);
    assertTrue(preview.text().contains(".ae-world/history/entries/notes.txt"));
    assertBlocked(DropProtections.confirm(acting, "amber", print));
    assertEquals(before, SiteInventory.converted(acting).entries());
  }

  @Test
  void bindsUncoveredBoxesAndTheEntirePublicationToTheCommand() throws IOException {
    write(
        "amber/exception.ae",
        "protection local { box = { min = [6,1,1] max = [6,1,1] } allows = [amber.b] }");
    var id = removedAmber();
    selectAssembly("blue");
    var before = SiteInventory.converted(acting).entries();
    var preview = DropProtections.preview(acting, "amber");
    var print = removalFingerprint(preview);
    var changes = removalChanges(preview).members();
    var planning = ((JsonArray) changes.get("planning")).elements();
    var server = ((JsonArray) changes.get("server")).elements();
    assertEquals(2, planning.size());
    assertEquals(1, server.size());
    assertEquals(server.getFirst(), planning.getFirst());
    var command = "ae world drop-protections --assembly amber --confirm " + print.text();
    assertEquals(new JsonString(command), preview.data().members().get("next"));
    assertTrue(preview.text().endsWith(command));
    assertEquals(before, SiteInventory.converted(acting).entries());
    assertBlocked(DropProtections.confirm(acting, "blue", print));
    assertBlocked(DropProtections.confirm(acting, "amber", Fingerprint.of(new byte[0])));
    assertEquals(before, SiteInventory.converted(acting).entries());
    header("amber", 0, 0);
    assertBlocked(DropProtections.confirm(acting, "amber", print));
    Files.delete(root.resolve("amber/assembly.ae"));
    Files.delete(root.resolve("amber"));
    header("blue", 240, 0);
    assertBlocked(DropProtections.confirm(acting, "amber", print));
    header("blue", 256, 0);
    var confirmed = DropProtections.confirm(acting, "amber", print);
    assertEquals(print, removalFingerprint(confirmed));
    assertTrue(confirmed.text().endsWith("ae apply <plan> --servers <file> --server <name>"));
    assertTrue(confirmed.text().contains("current plan of a remaining assembly"));
    var files = ((JsonObject) changes.get("files")).members();
    assertEquals(fingerprint(shares()), files.get(ProtectionShareFile.PATH));
    assertEquals(fingerprint(server()), files.get(".ae-world/protections.json"));
    assertTrue(Files.exists(coverage(id)));
    var record = new SharedPublication(acting, FileDurability.SYSTEM).readCommitted();
    assertEquals(Set.of("blue"), record.shares().keySet());
  }

  @Test
  void rechecksOwnershipEvenWhenTheCountAndProtectionsStayTheSame() throws IOException {
    captureStone();
    applyOffline();
    header("blue", 0, 0);
    dab("blue", 2, 1, "stone");
    selectAssembly("blue");
    publish();
    Files.move(root.resolve("amber"), root.resolve("removed"));
    Files.delete(root.resolve("removed/assembly.ae"));
    var preview = DropProtections.preview(acting, "amber");
    var oldPrint = removalFingerprint(preview);
    assertEquals(JsonInteger.of(1), removalChanges(preview).members().get("built_blocks"));
    assertTrue(preview.text().contains("restore the amber folder"));
    assertTrue(preview.text().contains("empty its design, plan and apply the removal"));
    var original = Files.readAllBytes(shares());
    applyOffline();
    assertArrayEquals(original, Files.readAllBytes(shares()));
    var current = DropProtections.preview(acting, "amber");
    assertEquals(removalChanges(preview), removalChanges(current));
    var newPrint = removalFingerprint(current);
    assertNotEquals(oldPrint, newPrint);
    var before = SiteInventory.converted(acting).entries();
    assertBlocked(DropProtections.confirm(acting, "amber", oldPrint));
    assertEquals(before, SiteInventory.converted(acting).entries());
    var chunk = Chunk.of(acting.dimension(), Coordinates.toSync(P));
    var companion = root.resolve(IndexReader.directory(acting)).resolve(chunk.claimsPath());
    var evidence = Files.readAllBytes(companion);
    Files.writeString(companion, "{}");
    assertBlocked(DropProtections.preview(acting, "amber"));
    assertBlocked(DropProtections.confirm(acting, "amber", newPrint));
    assertArrayEquals(original, Files.readAllBytes(shares()));
    Files.write(companion, evidence);
    var confirmed = DropProtections.confirm(acting, "amber", newPrint);
    assertEquals(newPrint, removalFingerprint(confirmed));
    assertTrue(confirmed.text().contains("records stay in history"));
    var untouched =
        before.stream()
            .filter(entry ->
                !entry.path().equals(ProtectionShareFile.PATH)
                    && !entry.path().equals(".ae-world/protections.json"))
            .toList();
    assertEquals(
        untouched,
        SiteInventory.converted(acting).entries().stream()
            .filter(entry ->
                !entry.path().equals(ProtectionShareFile.PATH)
                    && !entry.path().equals(".ae-world/protections.json"))
            .toList());
  }

  @Test
  void confirmsOnlyTheExactPreviewForAnAbsentAssembly() throws IOException {
    removedAmber();
    var publication = new SharedPublication(acting, FileDurability.SYSTEM);
    var preview = preview(publication);
    var at = Coordinates.toSync(new Position(5, 1, 1));
    assertEquals("amber", preview.assembly());
    assertEquals(List.of(new Box(acting.dimension(), at, at)), preview.lostServer());
    assertEquals(preview.lostServer(), preview.lostPlanning());
    assertInstanceOf(Reading.Refused.class, publication.confirmRemoval(preview, "blue"));
    var incomplete =
        new ProtectionShares.Removal("amber", preview.record(), List.of(), preview.lostPlanning());
    assertInstanceOf(Reading.Refused.class, publication.confirmRemoval(incomplete, "amber"));
    header("amber", 0, 0);
    assertInstanceOf(Reading.Refused.class, publication.previewRemoval("amber"));
    assertInstanceOf(Reading.Refused.class, publication.confirmRemoval(preview, "amber"));
    Files.delete(root.resolve("amber/assembly.ae"));
    var before = publication.readCommitted();
    var changed =
        new ProtectionShares(
            "hall",
            Map.of(
                "amber",
                before.shares().get("amber"),
                "blue",
                new ProtectionShare(
                    "blue",
                    acting.dimension(),
                    List.of(
                        new ProtectionShare.Guard(
                            "renamed",
                            before.shares().get("blue").protections().getFirst().box(),
                            List.of())))));
    Files.write(shares(), ProtectionShareFile.write(changed));
    Files.write(server(), ProtectionShareFile.serverBytes(changed));
    assertEquals(preview.lostServer(), preview(publication).lostServer());
    assertInstanceOf(Reading.Refused.class, publication.confirmRemoval(preview, "amber"));
    assertEquals(changed, publication.readCommitted());
    assertFalse(Files.exists(root.resolve(SharedPublication.PENDING)));
    Files.write(shares(), ProtectionShareFile.write(before));
    Files.write(server(), ProtectionShareFile.serverBytes(before));
    assertEquals(
        new Reading.Accepted<>(before.without("amber")),
        publication.confirmRemoval(preview, "amber"));
    assertEquals(before.without("amber"), publication.readCommitted());
    assertInstanceOf(Reading.Refused.class, publication.confirmRemoval(preview, "amber"));
  }

  @Test
  void refusesRemovalWithoutSharedClaimsOrWithDamagedServerList() throws IOException {
    removedAmber();
    var publication = new SharedPublication(acting, FileDurability.SYSTEM);
    var preview = preview(publication);
    var original = Files.readAllBytes(shares());
    Files.writeString(server(), "{}");
    assertThrows(ClaimDesign.Refusal.class, () -> publication.confirmRemoval(preview, "amber"));
    write(".ae-world/format.json", "{\"features\":[],\"format\":2,\"world\":\"hall\"}");
    assertThrows(EngineIoException.class, () -> publication.previewRemoval("amber"));
    assertThrows(EngineIoException.class, () -> publication.confirmRemoval(preview, "amber"));
    assertArrayEquals(original, Files.readAllBytes(shares()));
    assertFalse(Files.exists(root.resolve(SharedPublication.PENDING)));
  }

  @Test
  void removalCannotRecreateTheLockOfAnInterruptedDecision() throws IOException {
    removedAmber();
    var marker = root.resolve(SharedPublication.PENDING);
    var publication =
        new SharedPublication(
            acting,
            (file, channel) -> {
              if (Files.exists(marker)) throw new IOException("Interrupted");
              FileDurability.SYSTEM.force(file, channel);
            });
    var preview = preview(publication);
    assertThrows(IOException.class, () -> publication.confirmRemoval(preview, "amber"));
    var decision = Files.readAllBytes(marker);
    var lock = root.resolve(".ae-world/.publish.lock");
    var held = Files.move(lock, root.resolve("saved-lock"));
    assertThrows(ClaimDesign.Refusal.class, () -> publication.previewRemoval("amber"));
    assertTrue(Files.notExists(lock));
    assertThrows(ClaimDesign.Refusal.class, () -> publication.confirmRemoval(preview, "amber"));
    assertTrue(Files.notExists(lock));
    var blue = OpenedWorld.readAssembly(root, "blue");
    assertThrows(EngineIoException.class, () -> Engine.settle(blue, "missing.json"));
    assertArrayEquals(decision, Files.readAllBytes(marker));
    Files.move(held, lock);
    settle(root);
  }

  @Test
  void settlesEachRemovalPrefixWithoutChangingPlans() throws IOException {
    var pending = root.resolve(SharedPublication.PENDING);
    var id = removedAmber();
    var publication = new SharedPublication(acting, FileDurability.SYSTEM);
    var before = publication.readCommitted();
    var after = before.without("amber");
    var proof = Files.readAllBytes(coverage(id));
    var manifest = root.resolve(PlanPaths.directory(acting, id)).resolve("manifest.json");
    var plan = Files.readAllBytes(manifest);
    for (int cut = 1; cut <= 3; cut++) {
      Files.write(shares(), ProtectionShareFile.write(before));
      Files.write(server(), ProtectionShareFile.serverBytes(before));
      int boundary = cut;
      int[] forces = {0};
      var interrupted =
          new SharedPublication(
              acting,
              (file, channel) -> {
                if (Files.exists(pending) && ++forces[0] == boundary)
                  throw new IOException("Interrupted");
                FileDurability.SYSTEM.force(file, channel);
              });
      var preview = preview(interrupted);
      assertThrows(IOException.class, () -> interrupted.confirmRemoval(preview, "amber"));
      assertTrue(Files.exists(pending));
      assertArrayEquals(
          ProtectionShareFile.write(cut == 1 ? before : after), Files.readAllBytes(shares()));
      assertArrayEquals(
          ProtectionShareFile.serverBytes(cut <= 2 ? before : after), Files.readAllBytes(server()));
      assertThrows(ClaimDesign.Refusal.class, () -> publication.previewRemoval("amber"));
      if (cut == 1) {
        var staged = root.resolve(".ae-world/.protections-next");
        Files.writeString(staged, "{}");
        assertTrue(
            Engine.settle(WorldLayout.discoverForSettlement(root), "missing.json")
                instanceof Outcome.Refused<?>);
        assertArrayEquals(ProtectionShareFile.write(before), Files.readAllBytes(shares()));
        Files.write(staged, ProtectionShareFile.serverBytes(after));
      }
      settle(root);
      settle(root);
      assertFalse(Files.exists(pending));
      assertEquals(after, publication.readCommitted());
      assertArrayEquals(proof, Files.readAllBytes(coverage(id)));
      assertArrayEquals(plan, Files.readAllBytes(manifest));
    }
  }

  /// A local exception in blue cannot admit amber.b. An unplanned design is checked only within the
  /// candidate footprint. A later publication can invalidate an earlier plan.
  @Test
  void checksBothCurrentCandidatesAndPublishedShares() throws IOException {
    var id = publish();
    header("blue", 0, 0);
    dab("blue", 2, 1, "stone");
    assertEquals(List.of("blue"), plan().unplannedCandidates());
    protect("blue", 1, "allows = [blue.b]");
    var blocked = assertThrows(ClaimDesign.Refusal.class, this::publish);
    assertTrue(blocked.getMessage().contains("amber"));
    assertTrue(blocked.getMessage().contains("blue"));
    header("blue", 256, 0);
    Files.delete(root.resolve("blue/dabs.ae"));
    protect("blue", 1, "");
    assertTrue(plan().unplannedCandidates().isEmpty());
    assertEquals(id, publish());
    var blue =
        new Planner(
            OpenedWorld.readAssembly(root, "blue"),
            BUILD,
            new ComponentRegistry.Session(),
            new SnapshotCache());
    blue.publishShared(snapshot, registry, FileDurability.SYSTEM);
    var stale = assertThrows(ClaimDesign.Refusal.class, () -> Planner.readShared(acting, id));
    assertTrue(stale.getMessage().contains("blue"));
    var refused =
        assertThrows(ClaimDesign.Refusal.class, () -> Planner.preflightShared(acting, id, 0));
    assertTrue(refused.getMessage().contains("blue"));
    assertThrows(ClaimDesign.Refusal.class, this::plan);
    Files.delete(root.resolve("blue/guard.ae"));
    assertThrows(ClaimDesign.Refusal.class, this::plan);
    blue.publishShared(snapshot, registry, FileDurability.SYSTEM);
    assertEquals(id, publish());
  }

  /// Reverting the design must not make an old plan eligible to write across a new guard.
  @Test
  void rechecksTheActingShareAfterARevert() throws IOException {
    var id = publish();
    protect("amber", 1, "allows = [amber.b]");
    var allowed = publish();
    assertEquals(plan().claims().rows(), Planner.readShared(acting, allowed).rows());
    Files.delete(root.resolve("amber/dabs.ae"));
    protect("amber", 1, "");
    publish();
    Files.delete(root.resolve("amber/guard.ae"));
    dab("amber", 1, 1, "stone");
    var blocked = assertThrows(ClaimDesign.Refusal.class, () -> Planner.readShared(acting, id));
    assertTrue(blocked.getMessage().contains("amber"));
    assertEquals(id, publish());
    assertEquals(plan().claims().rows(), Planner.readShared(acting, id).rows());
  }

  /// Reject incomplete or linked protection records in all readers and publishers.
  @Test
  void refusesMissingOrDamagedRecordsBeforeReplacingAnything() throws IOException {
    var id = publish();
    var proof = Files.readAllBytes(coverage(id));
    for (var path : List.of(shares(), server())) {
      var before = Files.readAllBytes(path);
      Files.delete(path);
      requireProtectionRefusal(id);
      write(root.relativize(path).toString(), "{}");
      requireProtectionRefusal(id);
      var outside = Files.move(path, root.resolve("outside"));
      Files.write(outside, before);
      Files.createSymbolicLink(path, outside);
      requireProtectionRefusal(id);
      assertArrayEquals(before, Files.readAllBytes(outside));
      Files.delete(path);
      Files.move(outside, path);
    }
    assertArrayEquals(proof, Files.readAllBytes(coverage(id)));
    assertEquals(id, publish());
  }

  /// A failed publication must not replace or silently reconstruct the damaged data.
  private void requireProtectionRefusal(String id) throws IOException {
    assertThrows(IOException.class, this::plan);
    assertThrows(IOException.class, this::publish);
    assertThrows(IOException.class, () -> Planner.readShared(acting, id));
    assertTrue(ProtectionsFile.read(acting) instanceof Reading.Refused<?>);
  }

  /// A forced decision must survive every prefix of the rename sequence, even if the design becomes
  /// unreadable. Recovery never regenerates a file from the current design.
  @Test
  void recoversEveryInterruptedSharedPublication() throws IOException {
    var pending = root.resolve(SharedPublication.PENDING);
    for (int cut = 1; cut <= 5; cut++) {
      protect("amber", cut + 2, "");
      var id = plan().files().planId();
      var target = root.resolve(PlanPaths.directory(acting, id));
      var oldShares = Files.readAllBytes(shares());
      var oldServer = Files.readAllBytes(server());
      int boundary = cut;
      int[] forces = {0};
      FileDurability interrupted =
          (file, channel) -> {
            if (Files.exists(pending) && ++forces[0] == boundary) {
              throw new IOException("Interrupted");
            }
            FileDurability.SYSTEM.force(file, channel);
          };
      assertThrows(IOException.class, () -> planner.publishShared(snapshot, registry, interrupted));
      assertTrue(Files.exists(pending));
      assertEquals(cut == 1, Arrays.equals(oldShares, Files.readAllBytes(shares())));
      assertEquals(cut <= 2, Arrays.equals(oldServer, Files.readAllBytes(server())));
      assertEquals(cut >= 4, Files.exists(coverage(id)));
      assertEquals(cut == 5, Files.exists(target));
      if (cut == 2 || cut == 3) {
        // Retry with the same failed force after the corresponding source has been consumed.
        forces[0] = 0;
        var recovery = new SharedPublication(acting, interrupted);
        assertThrows(IOException.class, recovery::recover);
        assertEquals(cut, forces[0]);
        assertTrue(Files.exists(pending));
        assertEquals(cut == 2, Arrays.equals(oldServer, Files.readAllBytes(server())));
        assertFalse(Files.exists(coverage(id)));
      }
      requireProtectionRefusalWithoutPublishing(id);
      write("amber/guard.ae", "broken");
      assertThrows(ClaimDesign.Refusal.class, this::publish);
      assertTrue(Files.exists(pending));
      settle(root);
      settle(root);
      assertFalse(Files.exists(pending));
      assertFalse(Arrays.equals(oldServer, Files.readAllBytes(server())));
      assertTrue(Files.exists(target));
      assertTrue(ProtectionsFile.read(acting) instanceof Reading.Accepted<?>);
      protect("amber", cut + 2, "");
      assertEquals(id, publish());
      assertEquals(plan().claims().rows(), Planner.readShared(acting, id).rows());
    }
  }

  private void settle(Path directory) throws IOException {
    var result = Engine.settle(WorldLayout.discoverForSettlement(directory), "missing.json");
    assertEquals(new Outcome.Done<>(List.of()), result);
  }

  /// An interrupted activation prevents both discovery and use of a previously opened assembly.
  @Test
  void refusesSettlementDuringActivation() throws IOException {
    interruptRefresh("prepared");
    var marker = root.resolve(IndexReader.pending(acting));
    var decision = Files.readAllBytes(marker);
    var manifest = Files.readAllBytes(marker.resolveSibling("manifest.json"));
    write(OpenedWorld.ACTIVATION, "{}");
    var invalid =
        assertThrows(WorldView.Invalid.class, () -> WorldLayout.discoverForSettlement(root));
    assertEquals(OpenedWorld.ACTIVATION, invalid.path());
    assertThrows(EngineIoException.class, () -> Engine.settle(acting, "missing.json"));
    assertArrayEquals(decision, Files.readAllBytes(marker));
    assertArrayEquals(manifest, Files.readAllBytes(marker.resolveSibling("manifest.json")));
    assertEquals("{}", Files.readString(root.resolve(OpenedWorld.ACTIVATION)));
  }

  /// Neither publication may advance an outstanding ownership decision.
  @ParameterizedTest
  @ValueSource(strings = {PlanPaths.SHARED_PENDING, ".ae-world/.publish-pending"})
  void refusesCompetingPublicationDuringHistorySettlement(String path) throws IOException {
    interruptRefresh("prepared");
    var marker = root.resolve(IndexReader.pending(acting));
    var decision = Files.readAllBytes(marker);
    var manifest = Files.readAllBytes(marker.resolveSibling("manifest.json"));
    write(path, "{}");
    var world = WorldLayout.discoverForSettlement(root);
    assertInstanceOf(Outcome.Refused.class, Engine.settle(world, "missing.json"));
    assertArrayEquals(decision, Files.readAllBytes(marker));
    assertArrayEquals(manifest, Files.readAllBytes(marker.resolveSibling("manifest.json")));
    assertEquals("{}", Files.readString(root.resolve(path)));
  }

  /// The recorded decision is visible to every assembly, including one that has never planned.
  @Test
  void settlesFromASiblingWithoutReadingDesignsOrDroppingItsShare() throws IOException {
    header("blue", 256, 0);
    protect("blue", 4, "");
    var blue = OpenedWorld.readAssembly(root, "blue");
    var sibling = new Planner(blue, BUILD, new ComponentRegistry.Session(), new SnapshotCache());
    sibling.publishShared(snapshot, registry, FileDurability.SYSTEM);
    protect("amber", 3, "");
    var comparison = plan();
    var id = comparison.files().planId();
    interruptPublication();
    var pending = root.resolve(SharedPublication.PENDING);
    var decision = Files.readAllBytes(pending);
    assertEquals(
        new PendingOperation("publish", SharedPublication.PENDING),
        PendingOperation.read(blue).orElseThrow());
    assertTrue(PendingOperation.preflight(blue).isPresent());
    var inspection = WorldInspection.inspect(root).members();
    assertEquals(new JsonString("publish"), inspection.get("operation"));
    assertEquals(new JsonString(SharedPublication.PENDING), inspection.get("path"));
    assertEquals(new JsonString("ae world settle"), inspection.get("settlement"));
    var refusal =
        assertThrows(
            ClaimDesign.Refusal.class,
            () -> sibling.publishShared(snapshot, registry, FileDurability.SYSTEM));
    assertTrue(refusal.getMessage().contains("ae world settle"));
    assertThrows(ClaimDesign.Refusal.class, () -> sibling.planShared(snapshot, registry));
    assertThrows(ClaimDesign.Refusal.class, this::publish);
    var editor = Engine.captureAssembly(root, "amber", EditorInputs.NONE, Map.of());
    assertTrue(editor.parsed().sources().containsKey("amber/guard.ae"));
    var bound = planner.editor(snapshot, registry, Map.of()).bound().orElseThrow();
    var constraints = bound.authoring().orElseThrow().constraints().orElseThrow();
    var inputs = Engine.capturedWorld(constraints.world().orElseThrow()).orElseThrow();
    assertEquals("minecraft:air", inputs.block(1, 1, 1));
    assertArrayEquals(decision, Files.readAllBytes(pending));
    write("amber/guard.ae", "broken");
    settle(root.resolve("blue"));
    assertTrue(PendingOperation.read(blue).isEmpty());
    var boxes = new SharedPublication(blue, FileDurability.SYSTEM).readCommitted();
    assertEquals(2, boxes.serverList().boxes().size());
    assertArrayEquals(ProtectionShareFile.serverBytes(boxes), Files.readAllBytes(server()));
    assertArrayEquals(
        CoverageProof.build(sharedManifest(comparison), comparison.coverage()),
        Files.readAllBytes(coverage(id)));
    for (var file : comparison.files().files().entrySet()) {
      assertArrayEquals(
          file.getValue(),
          Files.readAllBytes(root.resolve(PlanPaths.directory(acting, id)).resolve(file.getKey())));
    }
  }

  /// Stop at the first force after the public decision, leaving every source in place.
  private void interruptPublication() {
    FileDurability stopped =
        (file, channel) -> {
          if (Files.exists(root.resolve(SharedPublication.PENDING)))
            throw new IOException("Interrupted");
          FileDurability.SYSTEM.force(file, channel);
        };
    assertThrows(IOException.class, () -> planner.publishShared(snapshot, registry, stopped));
    assertTrue(Files.exists(root.resolve(SharedPublication.PENDING)));
  }

  @Test
  void refusesCompetingWorkAndImpossibleRenameOrderBeforeRecovery() throws IOException {
    protect("amber", 4, "");
    var id = plan().files().planId();
    interruptPublication();
    var before = Files.readAllBytes(shares());
    var oldServer = Files.readAllBytes(server());
    var marker = root.resolve(SharedPublication.PENDING);
    var decision = Files.readAllBytes(marker);
    for (var path :
        List.of(
            PlanPaths.pending(acting),
            ".ae-world/.protection-shares-decision",
            ".ae-world/ownership/pending.json",
            ".ae-world/history/entries/r-000000000001/receipt.json")) {
      write(
          path,
          "{\"assembly\":\"amber\",\"format\":2,\"kind\":\"apply\","
              + "\"receipt_id\":\"r-000000000001\",\"state\":\"prepared\",\"world\":\"hall\"}");
      assertTrue(Engine.settle(acting, "missing.json") instanceof Outcome.Refused<?>);
      Files.delete(root.resolve(path));
      if (path.endsWith("receipt.json")) Files.delete(root.resolve(path).getParent());
    }
    var proof = root.resolve(".ae-world/plans/.publish-coverage");
    Files.move(proof, coverage(id));
    assertTrue(Engine.settle(acting, "missing.json") instanceof Outcome.Refused<?>);
    Files.move(coverage(id), proof);
    Files.writeString(coverage(id), "{}");
    assertTrue(Engine.settle(acting, "missing.json") instanceof Outcome.Refused<?>);
    assertArrayEquals(before, Files.readAllBytes(shares()));
    assertArrayEquals(oldServer, Files.readAllBytes(server()));
    assertArrayEquals(decision, Files.readAllBytes(marker));
    Files.delete(coverage(id));
    try (var _ = IndexFiles.planningLock(acting)) {
      assertThrows(EngineIoException.class, () -> Engine.settle(acting, "missing.json"));
    }
    var lock = root.resolve(".ae-world/.publish.lock");
    var held = Files.move(lock, root.resolve("saved-lock"));
    assertThrows(EngineIoException.class, () -> Engine.settle(acting, "missing.json"));
    assertTrue(Files.notExists(lock));
    assertArrayEquals(decision, Files.readAllBytes(marker));
    Files.move(held, lock);
    settle(root);
  }

  @Test
  void reportsTheUnexpectedStagedDirectoryDuringRenewal() throws IOException {
    var id = publish();
    var manifest = root.resolve(PlanPaths.directory(acting, id)).resolve(PlanPaths.MANIFEST);
    var retained = Files.readAllBytes(manifest);
    interruptPublication();
    var marker = root.resolve(SharedPublication.PENDING);
    var decision = Files.readAllBytes(marker);
    var staged = ".ae-world/plans/.publish";
    Files.createDirectory(root.resolve(staged));
    var refused = (Outcome.Refused<?>) Engine.settle(acting, "missing.json");
    var finding = refused.findings().getFirst();
    assertEquals("AE4407", finding.code().text());
    assertEquals(new Place.WholeFile(staged), finding.place());
    assertTrue(finding.message().contains("renewal"));
    assertTrue(finding.message().contains("ae world settle"));
    SharedFindingExamples.check(
        finding.code().text(),
        "An unexpected directory remains at " + staged + " during recovery.");
    assertArrayEquals(retained, Files.readAllBytes(manifest));
    assertArrayEquals(decision, Files.readAllBytes(marker));
    Files.delete(root.resolve(staged));
    settle(root);
  }

  @Test
  void checksTheOldProofOnRenewalAndRefusesAmbiguousOlderDecisions() throws IOException {
    var id = publish();
    var prior = Files.readAllBytes(coverage(id));
    interruptPublication();
    var marker = root.resolve(SharedPublication.PENDING);
    var decision = Files.readAllBytes(marker);
    Files.writeString(coverage(id), "{}");
    assertTrue(Engine.settle(acting, "missing.json") instanceof Outcome.Refused<?>);
    Files.write(coverage(id), prior);
    var current = (SharedCommit) SharedDecision.read(decision);
    var legacy =
        new SharedCommit(
            current.id(),
            false,
            current.before(),
            current.serverBefore(),
            current.after(),
            Optional.empty(),
            current.proof(),
            current.plan());
    Files.write(marker, legacy.bytes());
    var refused = (Outcome.Refused<?>) Engine.settle(acting, "missing.json");
    assertTrue(refused.findings().getFirst().message().contains("previous coverage"));
    assertArrayEquals(prior, Files.readAllBytes(coverage(id)));
    Files.write(marker, decision);
    settle(root);
    assertArrayEquals(prior, Files.readAllBytes(coverage(id)));
  }

  /// Only a writer can complete a pending decision.
  private void requireProtectionRefusalWithoutPublishing(String id) throws IOException {
    assertThrows(IOException.class, this::plan);
    assertThrows(IOException.class, () -> Planner.readShared(acting, id));
    assertTrue(ProtectionsFile.read(acting) instanceof Reading.Refused<?>);
  }

  /// A durable publication still needs the history that justified its protections.
  @Test
  void refusesPublicationRecoveryWithADamagedHistoryHead() throws IOException {
    installUnchangedDesign();
    publish();
    protect("amber", 4, "");
    interruptPublication();
    var head = root.resolve(IndexReader.directory(acting)).resolve("heads/r-000000000001.json");
    var original = Files.readAllBytes(head);
    Files.writeString(head, "{}");
    assertSettlementRefusesWithoutChanges(head);
    Files.write(head, original);
    settle(root);
    assertFalse(Files.exists(root.resolve(SharedPublication.PENDING)));
  }

  /// Compare every file, including the marker and sources that recovery would consume.
  private void assertSettlementRefusesWithoutChanges(Path damaged) throws IOException {
    var before = storeFingerprints();
    var refusal = (Outcome.Refused<?>) Engine.settle(acting, "absent.json");
    var finding = refusal.findings().getFirst();
    assertEquals("AE4407", finding.code().text());
    assertEquals(new Place.WholeFile(SiteDirectory.relative(root, damaged)), finding.place());
    assertEquals(before, storeFingerprints());
  }

  private Map<Path, JsonString> storeFingerprints() throws IOException {
    var result = new TreeMap<Path, JsonString>();
    try (var files = Files.walk(acting.store())) {
      for (var file : files.filter(Files::isRegularFile).toList()) {
        result.put(file, fingerprint(file));
      }
    }
    return result;
  }

  /// No damaged source can be substituted by a matching short plan ID or a new comparison.
  @Test
  void refusesDamagedRecoverySourcesBeforeInstallingAnything() throws IOException {
    var pending = root.resolve(SharedPublication.PENDING);
    var old = Files.readAllBytes(server());
    protect("amber", 4, "");
    var id = plan().files().planId();
    interruptPublication();
    for (var path :
        List.of(
            pending,
            shares(),
            server(),
            root.resolve(".ae-world/.protection-shares-next"),
            root.resolve(".ae-world/.protections-next"),
            root.resolve(".ae-world/plans/.publish-coverage"),
            root.resolve(".ae-world/plans/.publish/manifest.json"))) {
      var original = Files.readAllBytes(path);
      Files.delete(path);
      if (!path.equals(pending)) assertThrows(IOException.class, this::publish);
      Files.writeString(path, "{}");
      var refusal = (Outcome.Refused<?>) Engine.settle(acting, "missing.json");
      var finding = refusal.findings().getFirst();
      assertEquals("AE4407", finding.code().text());
      var evidence = path.endsWith("manifest.json") ? path.getParent() : path;
      assertEquals(new Place.WholeFile(SiteDirectory.relative(root, evidence)), finding.place());
      Files.write(path, original);
      assertTrue(Files.exists(pending));
      assertArrayEquals(old, Files.readAllBytes(server()));
      assertFalse(Files.exists(coverage(id)));
    }
    settle(root);
    assertEquals(id, publish());
    assertEquals(plan().claims().rows(), Planner.readShared(acting, id).rows());
  }

  /// A separate receipt can add a claim without changing any of the plan's input files.
  @Test
  void preflightChecksOnlyTheAffectedHistory() throws IOException {
    var id = publish();
    assertEquals(plan().claims().rows(), Planner.preflightShared(acting, id, 0).rows());
    assertThrows(ClaimDesign.Refusal.class, () -> Planner.preflightShared(acting, id, 1));
    try (var _ = IndexFiles.planningLock(acting)) {
      assertThrows(EngineIoException.class, () -> Planner.preflightShared(acting, id, 0));
    }
    installEarlierUnit();
    header("amber", 0, 0);
    var changed =
        assertThrows(ClaimDesign.Refusal.class, () -> Planner.preflightShared(acting, id, 0));
    assertTrue(changed.getMessage().contains("AE4406"));
    assertTrue(changed.getMessage().contains(R.toString()));
    assertTrue(Files.exists(coverage(id)));
  }

  /// A later receipt outside the footprint can still establish the meaning of a role used here.
  @ParameterizedTest
  @CsvSource({
    "body, false, false, true",
    "surface, false, false, false",
    "body, true, false, false",
    "body, false, true, false"
  })
  void preflightChecksAnIntroducedRole(
      String spatialClass, boolean scoped, boolean runningWater, boolean matches)
      throws IOException {
    dab("amber", 5, 1, "stone");
    write(
        "amber/dabs.ae",
        Files.readString(root.resolve("amber/dabs.ae")).replace("amber.b", "amber.a"));
    var id = publish();
    var original = Planner.preflightShared(acting, id, 0);
    installEarlierUnit(new IndexManifest.Role(spatialClass, 1, scoped, runningWater));
    header("amber", 0, 0);
    if (matches) {
      assertEquals(original.rows(), Planner.preflightShared(acting, id, 0).rows());
    } else {
      var refusal =
          assertThrows(ClaimDesign.Refusal.class, () -> Planner.preflightShared(acting, id, 0));
      assertTrue(refusal.getMessage().contains("AE4407"));
      assertTrue(refusal.getMessage().contains("inconsistent role core:base"));
    }
  }

  /// An empty request still needs the proof and the complete checked history.
  @Test
  void preflightChecksOfflineRequestsAndIgnoresDistantReceipts() throws IOException {
    Files.delete(root.resolve("amber/dabs.ae"));
    var id = publish();
    var checked = Planner.preflightShared(acting, id, 0);
    assertTrue(checked.plan().cells().units().isEmpty());
    installEarlierUnit();
    header("amber", 0, 0);
    assertEquals(checked.rows(), Planner.preflightShared(acting, id, 0).rows());
    var companion =
        root.resolve(".ae-world/ownership")
            .resolve(Chunk.of(acting.dimension(), Coordinates.toSync(R)).claimsPath());
    var saved = Files.readAllBytes(companion);
    Files.delete(companion);
    var damaged =
        assertThrows(ClaimDesign.Refusal.class, () -> Planner.preflightShared(acting, id, 0));
    assertTrue(damaged.getMessage().contains("AE4407"));
    Files.write(companion, saved);
    Files.delete(coverage(id));
    assertThrows(ClaimDesign.Refusal.class, () -> Planner.preflightShared(acting, id, 0));
  }

  @Test
  void preflightRefusesConflictsAndChangedYields() throws IOException {
    header("blue", 0, 0);
    dab("blue", 1, 1, "dirt");
    var conflict = publish();
    assertThrows(ClaimDesign.Refusal.class, () -> Planner.preflightShared(acting, conflict, 0));
    write("world.ae", "world hall { format = 2 language = 1 } yields amber { to = [blue] }");
    var id = publish();
    Planner.preflightShared(acting, id, 0);
    write("world.ae", "world hall { format = 2 language = 1 }");
    var refused =
        assertThrows(ClaimDesign.Refusal.class, () -> Planner.preflightShared(acting, id, 0));
    assertTrue(refused.getMessage().contains("AE4406"));
    assertTrue(refused.getMessage().contains(P.toString()));
    assertTrue(refused.getMessage().contains("changed since the plan"));
    assertTrue(refused.getMessage().contains("ae plan --assembly"));
    SharedFindingExamples.check(
        "AE4406", "Remove yields amber { to = [blue] } after planning amber.");
  }

  /// Check the complete directory and sibling through the same locked entry used for rechecks.
  @Test
  void publishesOnlyTheCheckedComparisonAndRenewsItsProof() throws IOException {
    var original = Files.readAllBytes(root.resolve(".ae-world/protections.json"));
    header("blue", 0, 0);
    dab("blue", 2, 1, "stone");
    var first = plan();
    var id = publish();
    var directory = root.resolve(PlanPaths.directory(acting, id));
    var proof = Files.readAllBytes(coverage(id));
    assertEquals(first.files().planId(), id);
    assertArrayEquals(CoverageProof.build(sharedManifest(first), first.coverage()), proof);
    assertEquals(first.claims().rows(), Planner.readShared(acting, id).rows());
    assertTrue(PlanReader.read(acting, id) instanceof Reading.Refused<?>);
    header("far", 256, 0);
    dab("far", 256, 1, "grass");
    assertEquals(id, publish());
    assertArrayEquals(proof, Files.readAllBytes(coverage(id)));
    dab("blue", 2, 1, "grass");
    var changed = assertThrows(ClaimDesign.Refusal.class, () -> Planner.readShared(acting, id));
    assertTrue(changed.getMessage().contains("blue"));
    var otherBuild = Fingerprint.of(new byte[] {1}).text();
    planner = new Planner(acting, otherBuild, new ComponentRegistry.Session(), new SnapshotCache());
    assertEquals(id, publish());
    assertFalse(Arrays.equals(proof, Files.readAllBytes(coverage(id))));
    assertEquals(first.claims().rows(), Planner.readShared(acting, id).rows());
    for (var file : first.files().files().entrySet()) {
      assertArrayEquals(file.getValue(), Files.readAllBytes(directory.resolve(file.getKey())));
    }
    assertArrayEquals(original, Files.readAllBytes(root.resolve(".ae-world/protections.json")));
    header("blue", 256, 0);
    assertThrows(ClaimDesign.Refusal.class, () -> Planner.readShared(acting, id));
    header("far", 0, 0);
    dab("far", 2, 1, "stone");
    assertEquals(id, publish());
    header("blue", 0, 0);
    assertThrows(ClaimDesign.Refusal.class, () -> Planner.readShared(acting, id));
  }

  /// Only a fresh comparison can replace lost or malformed evidence.
  @Test
  void refusesMissingDamagedAndLinkedEvidenceUntilFreshPublication() throws IOException {
    var id = publish();
    var path = coverage(id);
    var proof = Files.readAllBytes(path);
    Files.delete(path);
    var missing = assertThrows(ClaimDesign.Refusal.class, () -> Planner.readShared(acting, id));
    assertTrue(missing.getMessage().contains(PlanPaths.coverage(acting, id)));
    assertEquals(id, publish());
    Files.writeString(path, "{}");
    assertThrows(ClaimDesign.Refusal.class, () -> Planner.readShared(acting, id));
    assertEquals(id, publish());
    assertArrayEquals(proof, Files.readAllBytes(path));
    var external = Files.move(path, root.resolve("external"));
    Files.createSymbolicLink(path, external);
    assertThrows(ClaimDesign.Refusal.class, () -> Planner.readShared(acting, id));
    assertThrows(IOException.class, this::publish);
    assertArrayEquals(proof, Files.readAllBytes(external));
  }

  /// The shared reader assigns the finding code once, including for directory failures.
  @Test
  void reportsOneFindingCodeForAnInvalidIdOrMissingDirectory() throws IOException {
    publish();
    var invalid =
        assertThrows(ClaimDesign.Refusal.class, () -> Planner.readShared(acting, "../escape"));
    assertEquals(
        "AE4407 Expected a new shared plan ID. Run ae world inspect to check the world.",
        invalid.getMessage());
    String id = "p-0000000000000000";
    var missing = assertThrows(ClaimDesign.Refusal.class, () -> Planner.readShared(acting, id));
    assertEquals(
        "AE4407 "
            + PlanPaths.directory(acting, id)
            + " Expected a plan directory. Run ae world inspect to check the world.",
        missing.getMessage());
  }

  /// A matching short ID cannot authorize a proof for a different snapshot or changed files.
  @Test
  void refusesToRenewForAlteredPlanBytes() throws IOException {
    var id = publish();
    var directory = root.resolve(PlanPaths.directory(acting, id));
    var manifest = directory.resolve(PlanPaths.MANIFEST);
    var before = Files.readAllBytes(manifest);
    var proof = Files.readAllBytes(coverage(id));
    var other = Fingerprint.of(new byte[] {1}).text();
    Files.writeString(
        manifest, Files.readString(manifest).replace("sha256:" + snapshot.digits(), other));
    assertThrows(ClaimDesign.Refusal.class, () -> Planner.readShared(acting, id));
    assertThrows(ClaimDesign.Refusal.class, this::publish);
    Files.write(manifest, before);
    var claims = directory.resolve(PlanPaths.CLAIMS);
    var original = Files.readAllBytes(claims);
    Files.writeString(claims, "{}");
    assertThrows(ClaimDesign.Refusal.class, () -> Planner.readShared(acting, id));
    assertThrows(ClaimDesign.Refusal.class, this::publish);
    Files.write(claims, original);
    var saved = Files.move(claims, root.resolve("saved-claims"));
    Files.createSymbolicLink(claims, saved);
    var linked = assertThrows(ClaimDesign.Refusal.class, () -> Planner.readShared(acting, id));
    assertEquals(
        "AE4407 "
            + SiteDirectory.relative(root, claims)
            + " checking the file failed: IOException Run ae world inspect to check the world.",
        linked.getMessage());
    Files.delete(claims);
    Files.move(saved, claims);
    Files.createSymbolicLink(directory.resolve("extra"), root.resolve("missing"));
    assertThrows(ClaimDesign.Refusal.class, () -> Planner.readShared(acting, id));
    assertThrows(ClaimDesign.Refusal.class, this::publish);
    assertArrayEquals(proof, Files.readAllBytes(coverage(id)));
  }

  /// A failed force before the directory rename leaves no readable plan. Retrying must rebuild both
  /// artifacts, and a failed renewal must preserve the old proof.
  @Test
  void survivesInterruptedPublicationAndRenewal() throws IOException {
    var id = plan().files().planId();
    var directory = root.resolve(PlanPaths.directory(acting, id));
    var path = coverage(id);
    FileDurability interrupted =
        (file, channel) -> {
          if (file.equals(path.getParent()) && Files.exists(path)) {
            throw new IOException("Interrupted after proof rename");
          }
          FileDurability.SYSTEM.force(file, channel);
        };
    assertThrows(IOException.class, () -> planner.publishShared(snapshot, registry, interrupted));
    assertTrue(Files.exists(path));
    assertFalse(Files.exists(directory));
    assertThrows(ClaimDesign.Refusal.class, () -> Planner.readShared(acting, id));
    header("blue", 0, 0);
    dab("blue", 2, 1, "stone");
    settle(root);
    assertEquals(id, publish());
    var proof = Files.readAllBytes(path);
    assertEquals(plan().claims().rows(), Planner.readShared(acting, id).rows());
    dab("blue", 2, 1, "grass");
    FileDurability stopped =
        (file, channel) -> {
          if (file.endsWith(".publish-coverage")) {
            assertThrows(EngineIoException.class, this::plan);
            throw new IOException("Interrupted before proof rename");
          }
          FileDurability.SYSTEM.force(file, channel);
        };
    assertThrows(IOException.class, () -> planner.publishShared(snapshot, registry, stopped));
    assertArrayEquals(proof, Files.readAllBytes(path));
    assertThrows(ClaimDesign.Refusal.class, () -> Planner.readShared(acting, id));
    assertEquals(id, publish());
    assertEquals(plan().claims().rows(), Planner.readShared(acting, id).rows());
    assertTrue(ProtectionsFile.read(acting) instanceof Reading.Accepted<?>);
  }

  /// Check the actual hashed directory without installing a plan or its coverage proof.
  private SharedCells.Checked checked(Planner.SharedPlan comparison) {
    var built = comparison.files();
    var result =
        SharedCells.readShared(comparison.claims().acting(), built.planId(), built.files());
    assertTrue(result instanceof Reading.Accepted<?>, result.toString());
    var checked = ((Reading.Accepted<SharedCells.Checked>) result).value();
    assertEquals(comparison.claims().rows(), checked.rows());
    return checked;
  }

  @Test
  void bindsOnlyRelevantClaimsToThePlanIdentity() throws IOException {
    header("blue", 0, 0);
    dab("blue", 1, 1, "dirt");
    var conflict = plan();
    assertTrue(checked(conflict).plan().blocking());
    write("world.ae", "world hall { format = 2 language = 1 } yields amber { to = [blue] }");
    var comparison = plan();
    var built = comparison.files();
    var manifest = built.files().get("manifest.json");
    var identity = new TreeMap<>(PlanFiles.withoutInfo(manifest).orElseThrow().members());
    assertEquals(new JsonArray(List.of(new JsonString("shared_claims"))), identity.get("features"));
    var claims = built.files().get("claims.json");
    assertEquals(
        new JsonString(Fingerprint.of(claims).text()),
        ((JsonObject) identity.get("files")).members().get("claims.json"));
    identity.remove("plan_id");
    assertEquals(PlanReader.idOf(identity), built.planId());
    assertNotEquals(conflict.files().planId(), built.planId());
    assertTrue(
        SharedCells.readShared(acting, built.planId(), built.files())
            instanceof Reading.Refused<?>);
    var checked = checked(comparison);
    assertFalse(checked.plan().blocking());
    assertEquals(Set.of("amber.b"), checked.plan().declared().elements());
    assertEquals("amber.b", checked.plan().cells().owners().values().iterator().next().element());
    assertEquals(
        "blue.b",
        checked.rows().getFirst().intended().orElseThrow().owner().orElseThrow().element());
    assertFalse(comparison.local().files().files().containsKey("claims.json"));
    assertFalse(
        PlanFiles.withoutInfo(comparison.local().files().files().get("manifest.json"))
            .orElseThrow()
            .members()
            .containsKey("features"));
    assertFalse(Files.exists(root.resolve(".ae-world/plans")));
  }

  /// Rehash the file and the manifest to exercise the independent semantic checks.
  private void refusesChange(PlanFiles.Built built, String path, String from, String to) {
    var files = new TreeMap<>(built.files());
    var old = new String(files.get(path), java.nio.charset.StandardCharsets.UTF_8);
    var changed = old.replace(from, to);
    assertNotEquals(old, changed);
    var bytes = changed.getBytes(java.nio.charset.StandardCharsets.UTF_8);
    files.put(path, bytes);
    var manifest =
        new TreeMap<>(
            ((JsonObject)
                    ((ReadResult.Accepted) CanonicalJson.read(files.get("manifest.json"))).value())
                .members());
    var prints = new TreeMap<>(((JsonObject) manifest.get("files")).members());
    prints.put(path, new JsonString(Fingerprint.of(bytes).text()));
    manifest.put("files", new JsonObject(prints));
    var info = manifest.remove("info");
    manifest.remove("plan_id");
    var id = PlanReader.idOf(manifest);
    manifest.put("plan_id", new JsonString(id));
    manifest.put("info", info);
    files.put("manifest.json", CanonicalJson.write(new JsonObject(manifest)));
    assertTrue(SharedCells.readShared(acting, id, files) instanceof Reading.Refused<?>, changed);
  }

  @Test
  void refusesLegacyEvidenceWithoutAnOwnerBeforeReplayingIt() throws IOException {
    var legacy =
        "{\"claims\":[],\"legacy\":\"r-000000000001\","
            + "\"original\":{\"block\":\"minecraft:air\",\"properties\":{}},\"refresh\":null,"
            + "\"result\":{\"co_owners\":[],\"content\":{\"block\":\"minecraft:stone\","
            + "\"properties\":{}},\"owner\":null}}";
    var built = plan().files();
    var claims =
        new String(built.files().get("claims.json"), java.nio.charset.StandardCharsets.UTF_8);
    var before = claims.substring(claims.indexOf("\"rows\":["), claims.indexOf("],\"world\""));
    var changed =
        before
            .replace("[1,1,1,0,1,1]", "[1,1,1,1,2,1]")
            .replace("\"states\":[", "\"states\":[" + legacy + ",");
    refusesChange(built, "claims.json", before, changed);
  }

  /// The unbuilt door's two halves belong to the comparison, not the local stone transaction.
  @Test
  void keepsIndependentStoneWritesWhenAForeignDoorYields() throws IOException {
    var base = PlanData.supported();
    var blocks = new TreeMap<>(base.blocks());
    blocks.put("minecraft:oak_door", blocks.get("minecraft:tall_grass"));
    registry = store(StoredKind.REGISTRY, new Registry(base.game(), base.mods(), blocks).toBytes());
    header("blue", 0, 0);
    write("world.ae", "world hall { format = 2 language = 1 } yields blue { to = [amber] }");
    write(
        "amber/dabs.ae",
        "cells amber.b { box = { min = [1,1,1] max = [1,2,1] } block = \"minecraft:stone\" }");
    write(
        "blue/dabs.ae",
        "cells blue.b { box = { min = [1,1,1] max = [1,2,1] } block = \"minecraft:oak_door\" }");
    var checked = checked(plan());
    assertFalse(checked.plan().blocking());
    assertEquals(List.of(1, 1), checked.plan().cells().units().stream().map(List::size).toList());
    assertEquals(
        List.of(P, R),
        checked.rows().stream()
            .filter(row -> !row.design().isEmpty())
            .map(row -> row.at())
            .toList());
    for (var row : checked.rows()) {
      if (!row.design().isEmpty()) assertEquals(List.of(P, R), row.design().getLast().unit());
    }
    var staged = checked(planner.planShared(snapshot, registry, 1));
    for (int stage : List.of(0, 1)) {
      assertEquals(
          List.of(P, R),
          staged.rows().stream()
              .filter(row -> row.stage() == stage && !row.design().isEmpty())
              .map(row -> row.at())
              .toList());
    }
    var prior =
        staged.rows().stream()
            .filter(row -> row.stage() == 0 && row.at().equals(R))
            .findFirst()
            .orElseThrow();
    assertTrue(prior.after().isEmpty());
    write(
        "amber/guard.ae",
        "protection guard { box = { min = [1,2,1] max = [1,2,1] } allows = [amber.b] }");
    var id = planner.publishShared(snapshot, registry, 1, FileDurability.SYSTEM);
    assertEquals(staged.rows(), Planner.readShared(acting, id).rows());
  }

  @Test
  void stagesSharedWritesAndRepeatsTheSupportAsAnUnresolvedProposal() throws IOException {
    write(
        "amber/top.ae",
        "cells amber.c { box = { min = [1,2,1] max = [1,2,1] } block = \"minecraft:grass\" }");
    var comparison = planner.planShared(snapshot, registry, 1);
    var checked = checked(comparison);
    assertFalse(checked.plan().blocking());
    assertEquals(List.of(1, 1), checked.plan().staging().orElseThrow().stages());
    assertEquals(List.of(P, P, R), checked.rows().stream().map(row -> row.at()).toList());
    assertEquals(List.of(0, 1, 1), checked.rows().stream().map(row -> row.stage()).toList());
    var support = checked.rows().get(1);
    assertEquals(checked.rows().getFirst().after(), support.before());
    assertEquals(support.before(), support.after());
    assertTrue(support.before().orElseThrow().claims().getFirst().source().isEmpty());
    assertEquals(List.of(Coordinates.toSync(P)), checked.plan().stage(1).supports());
    var id = planner.publishShared(snapshot, registry, 1, FileDurability.SYSTEM);
    assertEquals(comparison.files().planId(), id);
    assertEquals(checked.rows(), Planner.readShared(acting, id).rows());
    assertEquals(checked.rows(), Planner.preflightShared(acting, id, 0).rows());
    for (int stage : List.of(-1, 1, 2)) {
      assertThrows(ClaimDesign.Refusal.class, () -> Planner.preflightShared(acting, id, stage));
    }
    assertFalse(Files.exists(root.resolve(".ae-world/history")));
    assertFalse(Files.exists(root.resolve(".ae-world/ownership/manifest.json")));
    installFirstStage(comparison, id, 0);
    assertEquals(checked.rows(), Planner.preflightShared(acting, id, 1).rows());
    assertThrows(ClaimDesign.Refusal.class, () -> Planner.preflightShared(acting, id, 0));
    installFirstStage(comparison, "p-0123456789abcdef", 0);
    assertThrows(ClaimDesign.Refusal.class, () -> Planner.preflightShared(acting, id, 1));
    installFirstStage(comparison, id, 1);
    assertThrows(ClaimDesign.Refusal.class, () -> Planner.preflightShared(acting, id, 1));
    installFirstStage(comparison, id, 0);
    Files.delete(root.resolve(".ae-world/history/entries/r-000000000001/claims.json"));
    var missing =
        assertThrows(ClaimDesign.Refusal.class, () -> Planner.preflightShared(acting, id, 1));
    assertTrue(missing.getMessage().contains("AE4407"));
    assertEquals(
        ".ae-world/history/entries/r-000000000001/claims.json", missing.path().orElseThrow());
  }

  private static ApplyPreparation target() {
    return new ApplyPreparation(
        "sandbox",
        610,
        RequestMasks.Form.WITHOUT_PREDICTED,
        PlanData.supported(),
        List.of(),
        new ReceiptStore.Review(Optional.empty()));
  }

  /// The server fingerprints the actual POST body. A matching result proves which bytes it saw.
  private static Reply writeResult(String key, int status, Progress progress) {
    return writeResult(key, status, progress, 1);
  }

  private static Reply writeResult(String key, int status, Progress progress, int cells) {
    var result =
        new TransactionState(
            key,
            new TransactionState.Request.Recorded(ScriptedMod.LAST_POSTED),
            cells,
            cells,
            progress);
    return new Reply(status, new String(result.toBytes(), java.nio.charset.StandardCharsets.UTF_8));
  }

  private void configure(ScriptedMod mod) throws IOException {
    write(
        "servers.json",
        """
        {"sandbox":{"port":%d,"key":"test","sandbox":true,"sites":["%s"]}}
        """
            .formatted(mod.port(), root));
  }

  private static Reply serverInfo() {
    return serverInfo(Info.PROTOCOL_WITHOUT_PREDICTED);
  }

  private static Reply serverInfo(String protocol) {
    var info =
        new Info(
            "0.1.0",
            "1.20.1",
            10,
            List.of(new Info.Dimension("minecraft:overworld", -64, 384)),
            2,
            ScratchBox.Absent.NONE,
            new Info.Settings(3, "daily at 04:00", Map.of(), true, false, true),
            protocol);
    return new Reply(200, new String(info.toBytes(), java.nio.charset.StandardCharsets.UTF_8));
  }

  private Outcome<StoredReceipt> send(String id, FileDurability durability) throws IOException {
    return SharedWriter.send(acting, id, OptionalInt.empty(), target(), "servers.json", durability);
  }

  private RollbackOutcome reverse(OpenedWorld world, FileDurability durability) throws IOException {
    return SharedWriter.rollback(world, ReceiptStore.idOf(1), "servers.json", durability);
  }

  /// A sibling can undo the original request even after both the plan and the assembly disappear.
  @Test
  void reversesFromTheRecordedAssembly() throws IOException {
    header("blue", 0, 0);
    var id = publish();
    var store = new ReceiptStore(acting);
    try (var mod = new ScriptedMod()) {
      configure(mod);
      mod.on("GET /v1/info", serverInfo())
          .on(
              "POST /v1/transactions",
              writeResult(id + ":" + ReceiptStore.idOf(1), 202, new Progress.Done(3)),
              writeResult(id + ":" + ReceiptStore.idOf(2), 202, new Progress.Done(4)));
      assertInstanceOf(Outcome.Done.class, send(id, FileDurability.SYSTEM));
      var target = receipts().getFirst();
      var expected =
          ((SharedRollback.Ready) SharedRollback.check(acting, target.id())).inverse(Set.of());
      Files.move(root.resolve(PlanPaths.directory(acting, id)), root.resolve("removed-plan"));
      Files.delete(root.resolve("amber/assembly.ae"));
      Files.delete(root.resolve("amber/dabs.ae"));
      Files.delete(root.resolve("amber"));
      var sibling = OpenedWorld.readAssembly(root, "blue");
      assertInstanceOf(RollbackOutcome.RolledBack.class, reverse(sibling, FileDurability.SYSTEM));
      var inverse = receipts().getLast();
      assertEquals("amber", inverse.claimEntry().orElseThrow().assembly());
      assertArrayEquals(
          expected,
          Files.readAllBytes(
              root.resolve(store.directory()).resolve(inverse.id()).resolve("claims.json")));
      assertEquals(
          List.of(List.of(new Cell(Coordinates.toSync(P), PlanData.STONE, PlanData.AIR))),
          store.request(inverse).units());
      checkReversed(sibling);
      assertThrows(ClaimDesign.Refusal.class, () -> reverse(sibling, FileDurability.SYSTEM));
      assertEquals(3, mod.requests().size());
    }
  }

  private void checkReversed(OpenedWorld world) throws IOException {
    var history = receipts();
    assertEquals(2, history.size());
    assertInstanceOf(StoredReceipt.Status.RolledBack.class, history.getFirst().status());
    assertInstanceOf(StoredReceipt.Status.Done.class, history.getLast().status());
    var directory = root.resolve(IndexReader.directory(world));
    var chunk = Chunk.of(acting.dimension(), Coordinates.toSync(P));
    assertFalse(Files.exists(directory.resolve("pending.json")));
    assertFalse(Files.exists(directory.resolve(chunk.path())));
    assertFalse(Files.exists(directory.resolve(chunk.claimsPath())));
    for (var receipt : history) {
      var head = fields(directory.resolve("heads/" + receipt.id() + ".json"));
      assertEquals(new JsonString(receipt.requestFingerprint()), head.get("request"));
      assertEquals(JsonBoolean.TRUE, head.get("complete"));
    }
    assertEquals(
        fingerprint(directory.resolve("manifest.json")).value(),
        history.getLast().indexAfter().orElseThrow());
    assertEquals(new Outcome.Done<>(history), SharedWriter.recover(world, "absent.json"));
  }

  /// A failed proposal keeps its evidence and the original apply remains eligible.
  @Test
  void keepsTheOriginalIndexAfterARefusedInverse() throws IOException {
    var id = publish();
    var failure = new Failure(FailureCode.STOPPED, "stopped", List.of(), 0);
    try (var mod = new ScriptedMod()) {
      configure(mod);
      mod.on("GET /v1/info", serverInfo())
          .on(
              "POST /v1/transactions",
              writeResult(id + ":" + ReceiptStore.idOf(1), 202, new Progress.Done(3)),
              writeResult(
                  id + ":" + ReceiptStore.idOf(2),
                  202,
                  new Progress.Failed(failure, 4, List.of())));
      assertInstanceOf(Outcome.Done.class, send(id, FileDurability.SYSTEM));
      var original = receipts().getFirst();
      assertInstanceOf(RollbackOutcome.Refused.class, reverse(acting, FileDurability.SYSTEM));
      assertEquals(original, receipts().getFirst());
      var failed = receipts().getLast();
      assertInstanceOf(StoredReceipt.Status.Failed.class, failed.status());
      assertTrue(failed.indexAfter().isEmpty());
      assertEquals(
          original.indexAfter().orElseThrow(),
          fingerprint(root.resolve(IndexReader.directory(acting)).resolve("manifest.json"))
              .value());
      assertInstanceOf(SharedRollback.Ready.class, SharedRollback.check(acting, original.id()));
    }
  }

  /// A lost answer requires lookup. A known answer commits even before the first staged file.
  @ParameterizedTest
  @ValueSource(strings = {"prepared", "staged", "pending", "target", "indexed"})
  void finishesAnInterruptedInverseOnlyOnce(String boundary) throws IOException {
    var id = publish();
    var key = id + ":" + ReceiptStore.idOf(2);
    var marker = root.resolve(IndexReader.pending(acting));
    var entries = root.resolve(new ReceiptStore(acting).directory());
    try (var mod = new ScriptedMod()) {
      configure(mod);
      mod.on("GET /v1/info", serverInfo(), serverInfo())
          .on(
              "POST /v1/transactions",
              writeResult(id + ":" + ReceiptStore.idOf(1), 202, new Progress.Done(3)),
              boundary.equals("prepared")
                  ? new Reply(202, "{}")
                  : writeResult(key, 202, new Progress.Done(4)));
      assertInstanceOf(Outcome.Done.class, send(id, FileDurability.SYSTEM));
      if (boundary.equals("prepared")) {
        assertInstanceOf(RollbackOutcome.Refused.class, reverse(acting, FileDurability.SYSTEM));
        assertInstanceOf(StoredReceipt.Status.Prepared.class, receipts().getLast().status());
        assertThrows(ClaimDesign.Refusal.class, () -> reverse(acting, FileDurability.SYSTEM));
        mod.on(
            "GET /v1/transactions/" + TransactionState.idOf(key),
            writeResult(key, 200, new Progress.Done(4)));
      } else {
        FileDurability stop =
            (path, channel) -> {
              channel.force(true);
              boolean interrupted =
                  switch (boundary) {
                    case "staged" -> path.equals(marker.resolveSibling("staged"));
                    case "pending" -> Files.exists(marker);
                    case "target" -> path.equals(entries.resolve(ReceiptStore.idOf(1)));
                    case "indexed" -> path.equals(entries.resolve(ReceiptStore.idOf(2)));
                    default -> throw new IllegalArgumentException(boundary);
                  };
              if (interrupted) throw new IOException("Interrupted at " + boundary);
            };
        assertThrows(EngineIoException.class, () -> reverse(acting, stop));
        assertInstanceOf(StoredReceipt.Status.Done.class, receipts().getLast().status());
        if (Files.exists(marker)) assertFalse(fields(marker).containsKey("rolls_back"));
      }
      Files.move(root.resolve(PlanPaths.directory(acting, id)), root.resolve("removed-plan"));
      var settled =
          SharedWriter.recover(
              acting, boundary.equals("prepared") ? "servers.json" : "absent.json");
      assertEquals(new Outcome.Done<>(receipts()), settled);
      checkReversed(acting);
      assertEquals(2, mod.requests().stream().filter(name -> name.startsWith("POST ")).count());
    }
  }

  /// The two adjacent cells have separate transaction units but occupy the same ownership file.
  @ParameterizedTest
  @ValueSource(strings = {"partial", "all"})
  void retainsOnlyTheSkippedSpans(String selection) throws IOException {
    write(
        "amber/next.ae",
        "cells amber.c { box = { min = [2,1,1] max = [2,1,1] } block = \"minecraft:stone\" }");
    var id = publish();
    var all = selection.equals("all");
    var store = new ReceiptStore(acting);
    try (var mod = new ScriptedMod()) {
      configure(mod);
      mod.on("GET /v1/info", serverInfo())
          .on(
              "POST /v1/transactions",
              writeResult(id + ":" + ReceiptStore.idOf(1), 202, new Progress.Done(3), 2),
              writeResult(id + ":" + ReceiptStore.idOf(2), 202, new Progress.Done(4)));
      assertInstanceOf(Outcome.Done.class, send(id, FileDurability.SYSTEM));
      var target = receipts().getFirst();
      assertEquals(2, store.request(target).units().size());
      var skipped = new Position(2, 1, 1);
      var ready = (SharedRollback.Ready) SharedRollback.check(acting, target.id());
      var expected = ready.inverse(all ? Set.of(P, skipped) : Set.of(skipped));
      liveReview(id, mod);
      mod.on("GET /v1/snapshot", observed(all ? PlanData.AIR : PlanData.STONE));
      var outcome =
          assertInstanceOf(
              RollbackOutcome.RolledBack.class, reverse(acting, FileDurability.SYSTEM));
      assertEquals(all ? 2 : 1, outcome.left().size());
      var inverse = receipts().getLast();
      assertEquals(all, inverse.indexOnly());
      assertArrayEquals(
          expected,
          Files.readAllBytes(
              root.resolve(store.directory()).resolve(inverse.id()).resolve("claims.json")));
      assertEquals(new Outcome.Done<>(receipts()), SharedWriter.recover(acting, "absent.json"));
      var index = ((Reading.Accepted<IndexView>) IndexReader.shared(acting, receipts())).value();
      var chunk = Chunk.of(acting.dimension(), Coordinates.toSync(P));
      assertEquals(all ? 2 : 1, index.records(chunk).size());
      assertTrue(
          index.records(chunk).stream()
              .anyMatch(record -> record.position().equals(Coordinates.toSync(skipped))));
      assertEquals(
          all ? 1 : 2, mod.requests().stream().filter(name -> name.startsWith("POST ")).count());
    }
  }

  /// The live gate reads only the checked before image and its review.
  private void liveReview(String id, ScriptedMod mod) throws IOException {
    write(
        "servers.json",
        """
        {"sandbox":{"port":%d,"key":"test","sandbox":false,"sites":["%s"]}}
        """
            .formatted(mod.port(), root));
    var render = PlanPaths.directory(acting, id) + "/renders/top.before.png";
    write(render, "before");
    write(
        ".ae-world/reviews/" + id + ".rollback.json",
        """
        {"by":"reviewer","plan_id":"%s","renders":[{"file":"%s","hash":"%s"}],"snapshot":"%s"}\
        """
            .formatted(id, render, fingerprint(root.resolve(render)).value(), BUILD));
  }

  /// The cell at (1,1,1) is the 274th in the captured chunk. Its neighbor is air.
  private Reply observed(Content content) {
    var chunk =
        content.equals(PlanData.AIR)
            ? PlanData.air(0, 0, 16)
            : new SnapshotChunk.Ok(
                new ChunkPos(0, 0),
                List.of(PlanData.AIR, content),
                List.of(
                    new SnapshotChunk.Run(0, 273),
                    new SnapshotChunk.Run(1, 1),
                    new SnapshotChunk.Run(0, 3822)));
    var read =
        new Snapshot(acting.dimension(), 10, 0, 16, new Snapshot.Area(0, 0, 1, 1), List.of(chunk));
    return new Reply(200, new String(read.toBytes(), java.nio.charset.StandardCharsets.UTF_8));
  }

  /// The first claim saves the soil observed at apply for the eventual release.
  @Test
  void releasesTheOriginalObservedAtTheFirstClaim() throws IOException {
    capture(PlanData.GRASS);
    var id = publish();
    var preparation =
        new ApplyPreparation(
            "sandbox",
            610,
            RequestMasks.Form.WITHOUT_PREDICTED,
            PlanData.supported(),
            List.of(),
            new ReceiptStore.Review(Optional.empty()),
            Map.of(Coordinates.toSync(P), PlanData.DIRT));
    try (var mod = new ScriptedMod()) {
      configure(mod);
      mod.on(
          "POST /v1/transactions",
          writeResult(id + ":" + ReceiptStore.idOf(1), 202, new Progress.Done(3)));
      var applied =
          SharedWriter.send(
              acting, id, OptionalInt.empty(), preparation, "servers.json", FileDurability.SYSTEM);
      assertInstanceOf(Outcome.Done.class, applied);
    }
    var store = new ReceiptStore(acting);
    var receipt = receipts().getFirst();
    assertEquals(PlanData.DIRT, store.request(receipt).units().getFirst().getFirst().expect());
    captureStone();
    Files.delete(root.resolve("amber/dabs.ae"));
    var release = plan();
    assertEquals(PlanData.DIRT, release.units().getFirst().getFirst().to());
  }

  /// A turned soil observation changes the inverse expectation without changing its claim file.
  @Test
  void preservesTheRecordedSoilWhenTheLiveBlockTurns() throws IOException {
    dab("amber", 1, 1, "dirt");
    var id = publish();
    try (var mod = new ScriptedMod()) {
      configure(mod);
      mod.on("GET /v1/info", serverInfo())
          .on("GET /v1/snapshot", observed(PlanData.GRASS))
          .on(
              "POST /v1/transactions",
              writeResult(id + ":" + ReceiptStore.idOf(1), 202, new Progress.Done(3)),
              writeResult(id + ":" + ReceiptStore.idOf(2), 202, new Progress.Done(4)));
      assertInstanceOf(Outcome.Done.class, send(id, FileDurability.SYSTEM));
      assertInstanceOf(RollbackOutcome.RolledBack.class, reverse(acting, FileDurability.SYSTEM));
      var inverse = new ReceiptStore(acting).request(receipts().getLast());
      assertEquals(PlanData.GRASS, inverse.units().getFirst().getFirst().expect());
      checkReversed(acting);
    }
  }

  /// A matching completed apply authorizes the relaxed inverse, even for an ownerless clear.
  @Test
  void bindsTheWaterInverseToTheCompletedApply() throws IOException {
    installFixtureComponent(
        Path.of(System.getProperty("assembly.fixtureRoot"), "lowering", "base", "site"),
        "fixture.shapes");
    captureStone();
    write(
        "amber/dabs.ae",
        "piece amber.cut { at = { min = [1,1,1] max = [1,1,1] } block = \"minecraft:air\" role = 4"
            + " }");
    var id = publish();
    var key = id + ":" + ReceiptStore.idOf(1);
    try (var mod = new ScriptedMod()) {
      configure(mod);
      mod.on("GET /v1/info", serverInfo(Info.PROTOCOL))
          .on(
              "GET /v1/transactions/" + TransactionState.idOf(key),
              writeResult(key, 200, new Progress.Done(3)))
          .on(
              "POST /v1/transactions",
              writeResult(key, 202, new Progress.Done(3)),
              writeResult(id + ":" + ReceiptStore.idOf(2), 202, new Progress.Done(4)));
      assertInstanceOf(Outcome.Done.class, send(id, FileDurability.SYSTEM));
      assertInstanceOf(RollbackOutcome.RolledBack.class, reverse(acting, FileDurability.SYSTEM));
      var request = new ReceiptStore(acting).request(receipts().getLast());
      assertEquals(
          new Cell(
              Coordinates.toSync(P),
              PlanData.AIR,
              PlanData.STONE,
              Optional.of(TransactionState.idOf(key))),
          request.units().getFirst().getFirst());
      checkReversed(acting);
    }
  }

  /// An incomplete inverse cannot use a lookup to turn damaged evidence into a decision.
  @ParameterizedTest
  @ValueSource(strings = {"claims.json", "request.json"})
  void refusesDamagedInverseBeforeLookup(String name) throws IOException {
    var id = publish();
    try (var mod = new ScriptedMod()) {
      configure(mod);
      mod.on("GET /v1/info", serverInfo())
          .on(
              "POST /v1/transactions",
              writeResult(id + ":" + ReceiptStore.idOf(1), 202, new Progress.Done(3)),
              new Reply(202, "{}"));
      assertInstanceOf(Outcome.Done.class, send(id, FileDurability.SYSTEM));
      assertInstanceOf(RollbackOutcome.Refused.class, reverse(acting, FileDurability.SYSTEM));
      var store = new ReceiptStore(acting);
      var entry = root.resolve(store.directory()).resolve(receipts().getLast().id());
      Files.writeString(entry.resolve(name), "{}");
      assertThrows(IOException.class, () -> SharedWriter.recover(acting, "servers.json"));
      assertEquals(3, mod.requests().size());
      assertTrue(PendingOperation.preflight(acting).isPresent());
    }
  }

  /// A write creates both kinds of chunk and binds the receipt to the installed manifest.
  @Test
  void sendsOnceAndPublishesTheRecordedWrite() throws IOException {
    var id = publish();
    try (var mod = new ScriptedMod()) {
      configure(mod);
      var key = id + ":" + ReceiptStore.idOf(1);
      mod.on("POST /v1/transactions", writeResult(key, 202, new Progress.Done(3)));
      var result = send(id, FileDurability.SYSTEM);
      assertEquals(new Outcome.Done<>(receipts().getLast()), result);
      checkPublishedWrite();
      assertEquals(List.of("POST /v1/transactions Bearer test"), mod.requests());
    }
  }

  private void checkPublishedWrite() throws IOException {
    var receipt = receipts().getLast();
    assertInstanceOf(StoredReceipt.Status.Done.class, receipt.status());
    var marker = root.resolve(IndexReader.pending(acting));
    assertFalse(Files.exists(marker));
    assertEquals(
        fingerprint(marker.resolveSibling("manifest.json")).value(),
        receipt.indexAfter().orElseThrow());
    var chunk = Chunk.of(acting.dimension(), Coordinates.toSync(P));
    assertTrue(Files.exists(marker.resolveSibling(chunk.path())));
    assertTrue(Files.exists(marker.resolveSibling(chunk.claimsPath())));
    var state = checked(plan()).rows().getFirst().before().orElseThrow();
    assertEquals(receipt.id(), state.claims().getFirst().source().orElseThrow());
    assertEquals("amber.b", state.result().owner().orElseThrow().element());
  }

  /// A sole claimant can restore its original even when its component declares a take-out.
  @Test
  void restoresDeletedTilesAndCountsDistinctCells() throws IOException {
    installTiles();
    write(
        "amber/dabs.ae", "tiles amber.floor { box = { min = [1,1,1] max = [1,2,1] } remove = no }");
    var id = publish();
    try (var mod = new ScriptedMod()) {
      configure(mod);
      mod.on(
          "POST /v1/transactions",
          writeResult(id + ":" + ReceiptStore.idOf(1), 202, new Progress.Done(3), 2));
      assertInstanceOf(Outcome.Done.class, send(id, FileDurability.SYSTEM));
    }
    captureStone();
    Files.delete(root.resolve("amber/dabs.ae"));
    var deletion = plan();
    assertEquals(Map.of("amber.floor", 2), deletion.claims().takeOuts());
    assertTrue(
        deletion.local().findings().stream().noneMatch(f -> f.code().text().equals("AE5009")));
    assertFalse(checked(deletion).plan().blocking());
    assertEquals(
        List.of(
            new Cell(Coordinates.toSync(P), PlanData.STONE, PlanData.AIR),
            new Cell(Coordinates.toSync(R), PlanData.STONE, PlanData.AIR)),
        checked(deletion).plan().request(OptionalInt.empty()).orElseThrow().cells().units().stream()
            .flatMap(List::stream)
            .toList());
    assertEquals(
        deletion.claims().takeOuts(),
        planner.planShared(snapshot, registry, 1).claims().takeOuts());
    var review = publishWithReview(OptionalInt.of(1)).review();
    assertEquals(Map.of("amber.floor", 2), review.takeOuts());
    assertEquals(
        List.of(P, R), review.proposals().stream().map(SharedPlanning.Proposal::at).toList());
    assertEquals(PlanData.AIR, review.proposals().getFirst().built().orElseThrow().content());
  }

  /// Equal content can be the saved original. Releasing it still ends the claim.
  @Test
  void releasesAnEqualOriginalWithoutAWarningOrRemoval() throws IOException {
    installTiles();
    captureStone();
    write(
        "amber/dabs.ae", "tiles amber.floor { box = { min = [1,1,1] max = [1,1,1] } remove = no }");
    applyOffline();
    Files.delete(root.resolve("amber/dabs.ae"));
    var deletion = plan();
    assertEquals(List.of("amber.floor"), deletion.claims().releases());
    assertTrue(deletion.claims().takeOuts().isEmpty());
    assertTrue(deletion.units().isEmpty());
    assertFalse(checked(deletion).plan().blocking());
    assertTrue(publishWithReview(OptionalInt.empty()).review().takeOuts().isEmpty());
  }

  /// The applied hidden claim, rather than the original air, supplies the replacement.
  @Test
  void countsTheVisibleDeletionThatExposesASurvivingClaim() throws IOException {
    captureStone();
    applyOffline();
    header("blue", 0, 0);
    dab("blue", 1, 1, "dirt");
    write("world.ae", "world hall { format = 2 language = 1 } yields blue { to = [amber] }");
    selectAssembly("blue");
    applyOffline();
    selectAssembly("amber");
    Files.delete(root.resolve("amber/dabs.ae"));
    var deletion = plan();
    assertEquals(Map.of("amber.b", 1), deletion.claims().takeOuts());
    var restored = deletion.units().getFirst().getFirst();
    assertEquals(PlanData.DIRT, restored.to());
    assertEquals("blue.b", restored.owner().orElseThrow().element());
  }

  /// A new placement is an ordinary edit even when it replaces a deleted element.
  @Test
  void separatesNewPlacementsFromRestorations() throws IOException {
    captureStone();
    applyOffline();
    write(
        "amber/dabs.ae",
        "cells amber.c { box = { min = [1,1,1] max = [1,1,1] } block = \"minecraft:dirt\" }");
    var replacement = plan();
    assertEquals(List.of("amber.b"), replacement.claims().releases());
    assertTrue(replacement.claims().takeOuts().isEmpty());
    assertEquals(PlanData.DIRT, replacement.units().getFirst().getFirst().to());
  }

  /// An explicit clear replaces the old block as an ordinary edit, even when it has no owner.
  @Test
  void separatesANewClearFromRestoration() throws IOException {
    installClearKind();
    capture(PlanData.DIRT);
    var id = publish();
    try (var mod = new ScriptedMod()) {
      applyOne(mod, id);
    }
    captureStone();
    clear("amber");
    var replacement = plan();
    assertEquals(List.of("amber.b"), replacement.claims().releases());
    assertTrue(replacement.claims().takeOuts().isEmpty());
    assertEquals(PlanData.AIR, replacement.units().getFirst().getFirst().to());
  }

  /// Restoring the original stone takes out the clear that claimed air.
  @Test
  void countsADeletedClearByItsSetter() throws IOException {
    installClearKind();
    captureStone();
    clear("amber");
    var id = publish();
    try (var mod = new ScriptedMod()) {
      applyOne(mod, id);
    }
    capture(PlanData.AIR);
    Files.delete(root.resolve("amber/dabs.ae"));
    var deletion = plan();
    assertEquals(Map.of("amber.cut", 1), deletion.claims().takeOuts());
    assertEquals(PlanData.STONE, deletion.units().getFirst().getFirst().to());
  }

  /// A hidden clear takes nothing out until the block covering it is released.
  @Test
  void distinguishesHiddenAndExposedClears() throws IOException {
    installClearKind();
    captureStone();
    applyOffline();
    header("blue", 0, 0);
    clear("blue");
    selectAssembly("blue");
    applyOffline();
    Files.delete(root.resolve("blue/dabs.ae"));
    assertTrue(plan().claims().takeOuts().isEmpty());
    clear("blue");
    selectAssembly("amber");
    Files.delete(root.resolve("amber/dabs.ae"));
    var deletion = plan();
    assertEquals(Map.of("amber.b", 1), deletion.claims().takeOuts());
    assertEquals(PlanData.AIR, deletion.units().getFirst().getFirst().to());
  }

  private void installClearKind() throws IOException {
    installFixtureComponent(
        Path.of(System.getProperty("assembly.fixtureRoot"), "lowering", "base", "site"),
        "fixture.shapes");
  }

  private void clear(String assembly) throws IOException {
    write(
        assembly + "/dabs.ae",
        "piece "
            + assembly
            + ".cut { at = { min = [1,1,1] max = [1,1,1] }"
            + " block = \"minecraft:air\" role = 4 }");
  }

  private void applyOne(ScriptedMod mod, String id) throws IOException {
    configure(mod);
    mod.on(
        "POST /v1/transactions",
        writeResult(id + ":" + ReceiptStore.idOf(1), 202, new Progress.Done(3)));
    assertInstanceOf(Outcome.Done.class, send(id, FileDurability.SYSTEM));
  }

  /// Package the single test class so the normal loader registers the role and removal member.
  private void installTiles() throws IOException {
    var archive = new ByteArrayOutputStream();
    try (var zip = new ZipOutputStream(archive);
        var entry = getClass().getResourceAsStream("/fixture/tiles/Entry.class")) {
      var descriptor =
          "{\"id\":\"fixture.tiles\",\"api\":\"0.5.26\",\"requires\":[],\"exports\":[],"
              + "\"entry\":\"fixture.tiles.Entry\"}";
      stored(zip, "component.json", descriptor.getBytes(StandardCharsets.UTF_8));
      stored(zip, "fixture/tiles/Entry.class", Objects.requireNonNull(entry).readAllBytes());
    }
    var hash = Fingerprint.of(archive.toByteArray());
    var components = Files.createDirectories(root.resolve(".ae-world/components"));
    Files.write(components.resolve(hash.digits() + ".jar"), archive.toByteArray());
    write(
        "world.lock",
        "{\"components\":{\"fixture.tiles\":\"" + hash.text() + "\"},\"libraries\":{}}");
    write("world.ae", "world hall { format = 2 language = 1 uses = [\"fixture.tiles\"] }");
  }

  /// The component loader requires uncompressed files with checked size and checksum.
  private static void stored(ZipOutputStream zip, String path, byte[] bytes) throws IOException {
    var crc = new CRC32();
    crc.update(bytes);
    var entry = new ZipEntry(path);
    entry.setMethod(ZipEntry.STORED);
    entry.setSize(bytes.length);
    entry.setCrc(crc.getValue());
    zip.putNextEntry(entry);
    zip.write(bytes);
    zip.closeEntry();
  }

  /// The server checks the recorded block before restoring the saved original.
  @Test
  void leavesTheHandEditAndPreviousOwnershipOnFailedRestoration() throws IOException {
    var first = publish();
    try (var mod = new ScriptedMod()) {
      configure(mod);
      mod.on(
          "POST /v1/transactions",
          writeResult(first + ":" + ReceiptStore.idOf(1), 202, new Progress.Done(3)));
      assertInstanceOf(Outcome.Done.class, send(first, FileDurability.SYSTEM));
      Files.delete(root.resolve("amber/dabs.ae"));
      var stale = assertThrows(ClaimDesign.Refusal.class, this::publish);
      assertTrue(stale.getMessage().contains("Inconsistent shared comparison"));
      assertEquals(1, receipts().size());
      captureStone();
      var deletion = plan();
      assertEquals(Map.of("amber.b", 1), deletion.claims().takeOuts());
      var id = publish();
      var failure = new Failure(FailureCode.EXPECTATION_FAILED, "A cell changed.", List.of(), 0);
      mod.on(
          "POST /v1/transactions",
          writeResult(
              id + ":" + ReceiptStore.idOf(2), 202, new Progress.Failed(failure, 4, List.of())));
      assertInstanceOf(Outcome.Refused.class, send(id, FileDurability.SYSTEM));
      var failed = receipts().getLast();
      assertInstanceOf(StoredReceipt.Status.Failed.class, failed.status());
      assertEquals(
          List.of(List.of(new Cell(Coordinates.toSync(P), PlanData.STONE, PlanData.AIR))),
          new ReceiptStore(acting).request(failed).units());
      assertEquals(deletion.claims().rows(), Planner.preflightShared(acting, id, 0).rows());
      var index = ((Reading.Accepted<IndexView>) IndexReader.shared(acting, receipts())).value();
      var at = Coordinates.toSync(P);
      assertEquals(
          List.of(IndexRecord.live(at, 1, 1, 1)), index.records(Chunk.of(acting.dimension(), at)));
    }
  }

  /// A failed write retains its proposal but contributes neither a claim nor a numerical span.
  @Test
  void leavesThePreviousIndexOnFailure() throws IOException {
    var id = publish();
    try (var mod = new ScriptedMod()) {
      configure(mod);
      var failure = new Failure(FailureCode.STOPPED, "stopped", List.of(), 0);
      mod.on(
          "POST /v1/transactions",
          writeResult(
              id + ":" + ReceiptStore.idOf(1), 202, new Progress.Failed(failure, 4, List.of())));
      assertInstanceOf(Outcome.Refused.class, send(id, FileDurability.SYSTEM));
      assertInstanceOf(StoredReceipt.Status.Failed.class, receipts().getLast().status());
      assertFalse(
          Files.exists(root.resolve(IndexReader.directory(acting)).resolve("manifest.json")));
      Planner.preflightShared(acting, id, 0);
      assertEquals(List.of("POST /v1/transactions Bearer test"), mod.requests());
    }
  }

  /// A lost answer leaves the key open. Even a second apply must wait for lookup.
  @Test
  void reconcilesTheOriginalKeyWithoutSendingAgain() throws IOException {
    var id = publish();
    var key = id + ":" + ReceiptStore.idOf(1);
    try (var mod = new ScriptedMod()) {
      configure(mod);
      mod.on("POST /v1/transactions", new Reply(202, "{}"));
      assertInstanceOf(Outcome.Refused.class, send(id, FileDurability.SYSTEM));
      assertInstanceOf(StoredReceipt.Status.Prepared.class, receipts().getLast().status());
      assertThrows(ClaimDesign.Refusal.class, () -> send(id, FileDurability.SYSTEM));
      Files.move(root.resolve(PlanPaths.directory(acting, id)), root.resolve("removed-plan"));
      var route = "GET /v1/transactions/" + TransactionState.idOf(key);
      mod.on("GET /v1/info", serverInfo(), serverInfo())
          .on(route, new Reply(200, "{}"), writeResult(key, 200, new Progress.Done(3)));
      var world = WorldLayout.discoverForSettlement(root);
      assertInstanceOf(Outcome.Refused.class, Engine.settle(world, "servers.json"));
      assertInstanceOf(StoredReceipt.Status.Prepared.class, receipts().getLast().status());
      var settled = Engine.settle(world, "servers.json");
      assertEquals(new Outcome.Done<>(List.of(ReceiptStore.idOf(1))), settled);
      assertEquals(settled, Engine.settle(world, "absent.json"));
      assertEquals(1, receipts().size());
      checkPublishedWrite();
      assertEquals(
          List.of(
              "POST /v1/transactions Bearer test",
              "GET /v1/info Bearer test",
              route + " Bearer test",
              "GET /v1/info Bearer test",
              route + " Bearer test"),
          mod.requests());
    }
  }

  /// A changed rule can affect the next plan even as the previous transaction awaits settlement.
  @ParameterizedTest
  @ValueSource(strings = {"prepared", "done"})
  void settlesTheRecordedWinnerAfterAYieldChanges(String boundary) throws IOException {
    header("blue", 0, 0);
    dab("blue", 1, 1, "dirt");
    write("world.ae", "world hall { format = 2 language = 1 } yields blue { to = [amber] }");
    var id = publish();
    var key = id + ":" + ReceiptStore.idOf(1);
    var marker = root.resolve(IndexReader.pending(acting));
    try (var mod = new ScriptedMod()) {
      configure(mod);
      if (boundary.equals("prepared")) {
        mod.on("POST /v1/transactions", new Reply(202, "{}"));
        assertInstanceOf(Outcome.Refused.class, send(id, FileDurability.SYSTEM));
        assertInstanceOf(StoredReceipt.Status.Prepared.class, receipts().getLast().status());
        mod.on("GET /v1/info", serverInfo())
            .on(
                "GET /v1/transactions/" + TransactionState.idOf(key),
                writeResult(key, 200, new Progress.Done(3)));
      } else {
        mod.on("POST /v1/transactions", writeResult(key, 202, new Progress.Done(3)));
        assertThrows(
            EngineIoException.class,
            () ->
                send(
                    id,
                    (path, channel) -> {
                      channel.force(true);
                      if (path.equals(marker.resolveSibling("staged")))
                        throw new IOException("Stopped before decision.");
                    }));
        assertInstanceOf(StoredReceipt.Status.Done.class, receipts().getLast().status());
      }
      assertFalse(Files.exists(marker));
      write("world.ae", "world hall { format = 2 language = 1 } yields amber { to = [blue] }");
      assertTrue(Files.isDirectory(root.resolve(PlanPaths.directory(acting, id))));
      var sibling = OpenedWorld.readAssembly(root, "blue");
      var settled =
          Engine.settle(sibling, boundary.equals("prepared") ? "servers.json" : "absent.json");
      assertEquals(new Outcome.Done<>(List.of(ReceiptStore.idOf(1))), settled);
      assertEquals(settled, Engine.settle(acting, "absent.json"));
      assertEquals(1, receipts().size());
      checkPublishedWrite();
      assertEquals(1, mod.requests().stream().filter(name -> name.startsWith("POST ")).count());
      var changed =
          assertThrows(ClaimDesign.Refusal.class, () -> Planner.preflightShared(acting, id, 0));
      assertTrue(changed.getMessage().contains("AE4406"));
    }
  }

  /// A done receipt commits before the first staged file. Every later stop is replayable.
  @ParameterizedTest
  @ValueSource(strings = {"staged", "pending", "chunk", "manifest", "indexed"})
  void finishesInterruptedWritesWithoutThePlanOrServer(String boundary) throws IOException {
    var id = publish();
    var marker = root.resolve(IndexReader.pending(acting));
    var entry = root.resolve(new ReceiptStore(acting).directory()).resolve(ReceiptStore.idOf(1));
    var chunk = Chunk.of(acting.dimension(), Coordinates.toSync(P));
    FileDurability stop =
        (path, channel) -> {
          channel.force(true);
          boolean interrupted =
              switch (boundary) {
                case "staged" -> path.equals(marker.resolveSibling("staged"));
                case "pending" -> Files.exists(marker);
                case "chunk" -> Files.exists(marker.resolveSibling(chunk.path()));
                case "manifest" -> Files.exists(marker.resolveSibling("manifest.json"));
                case "indexed" -> path.equals(entry);
                default -> throw new IllegalArgumentException(boundary);
              };
          if (interrupted) throw new IOException("Interrupted at " + boundary);
        };
    try (var mod = new ScriptedMod()) {
      configure(mod);
      mod.on(
          "POST /v1/transactions",
          writeResult(id + ":" + ReceiptStore.idOf(1), 202, new Progress.Done(3)));
      assertThrows(EngineIoException.class, () -> send(id, stop));
      assertInstanceOf(StoredReceipt.Status.Done.class, receipts().getLast().status());
      assertEquals(!boundary.equals("staged"), Files.exists(marker));
      if (Files.exists(marker)) {
        var metadata = new TreeMap<>(fields(entry.resolve("receipt.json")));
        metadata.remove("index");
        metadata.remove("result");
        metadata.remove("ae_version");
        metadata.put("state", new JsonString("prepared"));
        assertEquals(
            new JsonString(Fingerprint.of(new JsonObject(metadata)).text()),
            fields(marker).get("prepared"));
      }
      Files.move(root.resolve(PlanPaths.directory(acting, id)), root.resolve("removed-plan"));
      var world = WorldLayout.discoverForSettlement(root);
      var expected = new Outcome.Done<>(List.of(ReceiptStore.idOf(1)));
      assertEquals(expected, Engine.settle(world, "absent.json"));
      assertEquals(expected, Engine.settle(world, "absent.json"));
      assertEquals(1, receipts().size());
      checkPublishedWrite();
      assertEquals(List.of("POST /v1/transactions Bearer test"), mod.requests());
    }
  }

  /// The pending decision must still name the original prepared bytes and a recorded result.
  @ParameterizedTest
  @ValueSource(strings = {"server", "result", "prepared"})
  void refusesInconsistentWriteDecision(String field) throws IOException {
    var id = publish();
    var marker = root.resolve(IndexReader.pending(acting));
    var entry = root.resolve(new ReceiptStore(acting).directory()).resolve(ReceiptStore.idOf(1));
    var receipt = entry.resolve("receipt.json");
    try (var mod = new ScriptedMod()) {
      configure(mod);
      mod.on(
          "POST /v1/transactions",
          writeResult(id + ":" + ReceiptStore.idOf(1), 202, new Progress.Done(3)));
      assertThrows(
          EngineIoException.class,
          () ->
              send(
                  id,
                  (path, channel) -> {
                    channel.force(true);
                    if (Files.exists(marker))
                      throw new IOException("Interrupted after the decision.");
                  }));
      var file = field.equals("prepared") ? marker : receipt;
      var changed = new TreeMap<>(fields(file));
      if (field.equals("result")) {
        var result = new TreeMap<>(((JsonObject) changed.get("result")).members());
        result.remove("request");
        changed.put("result", new JsonObject(result));
      } else {
        changed.put(field, new JsonString(field.equals("server") ? "other" : BUILD));
      }
      Files.write(file, CanonicalJson.write(new JsonObject(changed)));
      assertInstanceOf(Outcome.Refused.class, Engine.settle(acting, "servers.json"));
      assertTrue(Files.exists(marker));
      assertFalse(Files.exists(marker.resolveSibling("manifest.json")));
      assertEquals(List.of("POST /v1/transactions Bearer test"), mod.requests());
    }
  }

  /// A lost or inconsistent request must stop recovery before lookup or publication.
  @ParameterizedTest
  @ValueSource(strings = {"request.json", "claims.json"})
  void refusesDamagedSentEvidence(String name) throws IOException {
    var id = publish();
    var receipt = Planner.prepareSharedWrite(acting, id, OptionalInt.empty(), target());
    var directory = root.resolve(new ReceiptStore(acting).directory()).resolve(receipt.id());
    Files.writeString(directory.resolve(name), "{}");
    assertInstanceOf(Outcome.Refused.class, Engine.settle(acting, "absent.json"));
    assertFalse(Files.exists(root.resolve(IndexReader.directory(acting)).resolve("manifest.json")));
    assertTrue(PendingOperation.preflight(acting).isPresent());
  }

  /// Even with no pending marker, settlement must verify each recorded history head.
  @Test
  void checksSettledHistoryBeforeReportingSuccess() throws IOException {
    interruptRefresh("prepared");
    var world = WorldLayout.discoverForSettlement(root);
    var settled = Engine.settle(world, "absent.json");
    assertEquals(
        new Outcome.Done<>(List.of("r-000000000001", "r-000000000002", "r-000000000003")), settled);
    var marker = root.resolve(IndexReader.pending(acting));
    assertFalse(Files.exists(marker));
    var manifest = Files.readAllBytes(marker.resolveSibling("manifest.json"));
    var head = marker.resolveSibling("heads/" + ReceiptStore.idOf(3) + ".json");
    Files.writeString(head, "{}");
    var refusal = (Outcome.Refused<?>) Engine.settle(world, "absent.json");
    var finding = refusal.findings().getFirst();
    assertEquals("AE4407", finding.code().text());
    assertEquals(new Place.WholeFile(SiteDirectory.relative(root, head)), finding.place());
    assertTrue(finding.message().contains("history head differs from checked evidence"));
    assertTrue(finding.message().contains("ae world settle"));
    assertArrayEquals(manifest, Files.readAllBytes(marker.resolveSibling("manifest.json")));
    assertEquals("{}", Files.readString(head));
    assertFalse(Files.exists(marker));
  }

  /// Stage one sees the first receipt's support. Repeating stage zero must fail before submission.
  @Test
  void sendsOnlyTheSelectedStage() throws IOException {
    write(
        "amber/top.ae",
        "cells amber.c { box = { min = [1,2,1] max = [1,2,1] } block = \"minecraft:grass\" }");
    var id = planner.publishShared(snapshot, registry, 1, FileDurability.SYSTEM);
    try (var mod = new ScriptedMod()) {
      configure(mod);
      mod.on(
          "POST /v1/transactions",
          writeResult(id + ":" + ReceiptStore.idOf(1), 202, new Progress.Done(3)),
          writeResult(id + ":" + ReceiptStore.idOf(2), 202, new Progress.Done(4)));
      for (int stage : List.of(0, 1)) {
        var selected = OptionalInt.of(stage);
        var sent =
            SharedWriter.send(
                acting, id, selected, target(), "servers.json", FileDurability.SYSTEM);
        var receipt = receipts().getLast();
        assertEquals(new Outcome.Done<>(receipt), sent);
        assertEquals(selected, ((StoredReceipt.Kind.Apply) receipt.kind()).stage());
        assertEquals(1, receipt.sentRequest().cellCount());
        assertThrows(
            ClaimDesign.Refusal.class,
            () ->
                SharedWriter.send(
                    acting, id, selected, target(), "servers.json", FileDurability.SYSTEM));
      }
      assertEquals(2, mod.requests().size());
      assertEquals(2, receipts().size());
      assertEquals(
          2, checked(plan()).rows().stream().filter(row -> row.before().isPresent()).count());
    }
  }

  /// The support read belongs to stage one, but its change and source belong to stage zero.
  @Test
  void preparesTheSelectedWriteAndKeepsFailedEvidenceOutOfTheIndex() throws IOException {
    write(
        "amber/top.ae",
        "cells amber.c { box = { min = [1,2,1] max = [1,2,1] } block = \"minecraft:grass\" }");
    var comparison = planner.planShared(snapshot, registry, 1);
    var id = planner.publishShared(snapshot, registry, 1, FileDurability.SYSTEM);
    var stage = OptionalInt.of(1);
    assertThrows(
        ClaimDesign.Refusal.class, () -> Planner.prepareSharedWrite(acting, id, stage, target()));
    assertTrue(receipts().isEmpty());
    installFirstStage(comparison, id, 0);
    var store = new ReceiptStore(acting);
    var receipt = Planner.prepareSharedWrite(acting, id, stage, target());
    assertInstanceOf(StoredReceipt.Status.Prepared.class, receipt.status());
    assertEquals(receipt, receipts().getLast());
    var apply = (StoredReceipt.Kind.Apply) receipt.kind();
    assertEquals(stage, apply.stage());
    var request =
        new TransactionRequest(
            id + ":" + receipt.id(),
            acting.dimension(),
            610,
            Map.of(),
            checked(comparison).plan().stageUnits(1));
    assertArrayEquals(request.toBytes(), store.requestBytes(receipt));
    var directory = root.resolve(store.directory()).resolve(receipt.id());
    var metadata = fields(directory.resolve("receipt.json"));
    assertEquals(fingerprint(directory.resolve("request.json")), metadata.get("request"));
    assertEquals(fingerprint(directory.resolve("claims.json")), metadata.get("claims"));
    assertEquals(new JsonArray(List.of(new JsonInteger(0))), metadata.get("rollback_order"));
    assertEquals(
        new JsonArray(
            List.of(
                new JsonArray(
                    List.of(new JsonInteger(1), new JsonInteger(1), new JsonInteger(1))))),
        metadata.get("supports"));
    var claims = fields(directory.resolve("claims.json"));
    var rows = ((JsonArray) claims.get("rows")).elements();
    assertEquals(1, rows.size());
    var tuple = ((JsonArray) rows.getFirst()).elements();
    assertEquals(List.of(JsonInteger.of(0), JsonInteger.of(1)), tuple.subList(3, 5));
    var after = ((JsonObject) ((JsonArray) claims.get("states")).elements().getFirst()).members();
    var claim = ((JsonArray) after.get("claims")).elements().getFirst();
    assertEquals(new JsonString(receipt.id()), ((JsonObject) claim).members().get("source"));
    assertEquals(1, ((JsonObject) claims.get("roles")).members().size());
    var failure = new Failure(FailureCode.STOPPED, "stopped", List.of(), 0);
    var result =
        new TransactionState(
            request.key(),
            new TransactionState.Request.Recorded(receipt.requestFingerprint()),
            1,
            1,
            new Progress.Failed(failure, 4, List.of()));
    store.complete(receipt, new StoredReceipt.Status.Failed(result));
    Planner.preflightShared(acting, id, 1);
    assertEquals(
        receipt.number() + 1, Planner.prepareSharedWrite(acting, id, stage, target()).number());
  }

  /// The request restores the upper cell and adopts the lower cell without writing it.
  @Test
  void bindsConfirmationsAndReleasesToThePreviousLiveOwnership() throws IOException {
    installUnchangedDesign();
    applyOffline();
    write(
        "amber/dabs.ae",
        "cells amber.c { box = { min = [1,2,1] max = [1,2,1] } block = \"minecraft:stone\" }");
    var id = publish();
    var receipt = Planner.prepareSharedWrite(acting, id, OptionalInt.empty(), target());
    var apply = (StoredReceipt.Kind.Apply) receipt.kind();
    var chunks = List.of(new StoredReceipt.ConfirmChunk(0, 0));
    assertEquals(chunks, apply.confirmChunks());
    assertEquals(chunks, apply.releaseChunks());
    var store = new ReceiptStore(acting);
    var cell = new Cell(Coordinates.toSync(UPPER), PlanData.STONE, PlanData.AIR);
    assertEquals(List.of(List.of(cell)), store.request(receipt).units());
    store.complete(receipt, new StoredReceipt.Status.FailedUnanswered());
    Planner.preflightShared(acting, id, 0);
    var metadata = root.resolve(store.directory()).resolve(receipt.id()).resolve("receipt.json");
    var fields = fields(metadata);
    fields.remove("release_chunks");
    Files.write(metadata, CanonicalJson.write(new JsonObject(fields)));
    assertThrows(ClaimDesign.Refusal.class, () -> Planner.preflightShared(acting, id, 0));
  }

  /// Stage zero releases every live chunk even when only one of the writes has landed.
  @Test
  void retriesAndAdvancesAReleaseAcrossTwoChunks() throws IOException {
    write(
        "amber/assembly.ae",
        Files.readString(root.resolve("amber/assembly.ae")).replace("15,15,15", "31,15,15"));
    write(
        "amber/dabs.ae",
        "cells amber.b { box = { min = [15,1,1] max = [16,1,1] } block = \"minecraft:stone\" }");
    var air =
        new Snapshot(
            acting.dimension(),
            0,
            0,
            16,
            new Snapshot.Area(0, 0, 2, 1),
            List.of(PlanData.air(0, 0, 16), PlanData.air(1, 0, 16)));
    snapshot = store(StoredKind.SNAPSHOT, air.toBytes());
    var store = new ReceiptStore(acting);
    var initial = Planner.prepareSharedWrite(acting, publish(), OptionalInt.empty(), target());
    var stone = new ArrayList<SnapshotChunk>();
    for (int x : List.of(0, 1)) {
      stone.add(
          new SnapshotChunk.Ok(
              new ChunkPos(x, 0),
              List.of(PlanData.STONE),
              List.of(new SnapshotChunk.Run(0, 4096))));
    }
    var built = new Snapshot(acting.dimension(), 0, 0, 16, new Snapshot.Area(0, 0, 2, 1), stone);
    snapshot = store(StoredKind.SNAPSHOT, built.toBytes());
    installTwoChunkResult(store, initial);
    Files.delete(root.resolve("amber/dabs.ae"));
    var id = planner.publishShared(snapshot, registry, 1, FileDurability.SYSTEM);
    var stage = OptionalInt.of(0);
    var first = Planner.prepareSharedWrite(acting, id, stage, target());
    var chunks =
        List.of(new StoredReceipt.ConfirmChunk(0, 0), new StoredReceipt.ConfirmChunk(1, 0));
    assertEquals(chunks, ((StoredReceipt.Kind.Apply) first.kind()).releaseChunks());
    assertEquals(1, first.sentRequest().cellCount());
    store.complete(first, new StoredReceipt.Status.FailedUnanswered());
    var retry = Planner.prepareSharedWrite(acting, id, stage, target());
    assertEquals(first.kind(), retry.kind());
    installTwoChunkResult(store, retry);
    var next = Planner.prepareSharedWrite(acting, id, OptionalInt.of(1), target());
    assertEquals(List.of(), ((StoredReceipt.Kind.Apply) next.kind()).releaseChunks());
    assertEquals(1, next.sentRequest().cellCount());
  }

  /// Install the successful receipt's exact changes as a fixture for the next locked read.
  private void installTwoChunkResult(ReceiptStore store, StoredReceipt receipt) throws IOException {
    var directory = root.resolve(IndexReader.directory(acting));
    var evidence =
        fields(root.resolve(store.directory()).resolve(receipt.id()).resolve("claims.json"));
    var rows = ((JsonArray) evidence.remove("rows")).elements();
    var states = (JsonArray) evidence.remove("states");
    evidence.remove("assembly");
    evidence.remove("roles");
    var manifest = directory.resolve("manifest.json");
    var files = new TreeMap<String, String>();
    var companions = new TreeMap<String, String>();
    if (Files.exists(manifest)) {
      var previous = ((Reading.Accepted<IndexView>) IndexReader.shared(acting, receipts())).value();
      files.putAll(previous.manifest().files());
      companions.putAll(previous.manifest().claims().orElseThrow());
    }
    for (var value : rows) {
      var tuple = ((JsonArray) value).elements();
      var position =
          Coordinates.toSync(new Position(((JsonInteger) tuple.getFirst()).value(), 1, 1));
      var chunk = Chunk.of(acting.dimension(), position);
      var file = directory.resolve(chunk.path());
      var companion = directory.resolve(chunk.claimsPath());
      Files.createDirectories(file.getParent());
      var live = IndexRecord.live(position, 1, 1, 1);
      if (receipt.number() == 1) {
        evidence.put("rows", firstApplyChunkRow(tuple, states));
        Files.write(companion, CanonicalJson.write(new JsonObject(evidence)));
        companions.put(chunk.claimsPath(), fingerprint(companion).value());
      } else {
        live = live.withUntil(receipt.number());
        Files.delete(companion);
        companions.remove(chunk.claimsPath());
      }
      Files.write(file, ChunkFile.write(List.of(live)));
      files.put(chunk.path(), fingerprint(file).value());
    }
    var index =
        new IndexManifest(
            new TreeMap<>(Map.of("amber.b", 1)),
            new TreeMap<>(Map.of("core:base", new IndexManifest.Role("body", 1, false))),
            2,
            2,
            files,
            Optional.of(receipt.id()),
            Optional.of(companions));
    var result =
        new TransactionState(
            receipt.sentRequest().key(),
            new TransactionState.Request.Recorded(receipt.requestFingerprint()),
            receipt.sentRequest().cellCount(),
            receipt.sentRequest().cellCount(),
            new Progress.Done(3));
    var done = store.complete(receipt, new StoredReceipt.Status.Done(result));
    Files.write(manifest, HistoryFixtures.headed(acting, index, List.of()).bytes(acting));
    store.markIndexed(done, fingerprint(manifest).value());
  }

  /// A failed proposal still needs one plan write per position and the complete rollback order.
  @ParameterizedTest
  @ValueSource(strings = {"duplicate", "fidelity", "missing order", "wrong order"})
  void refusesInvalidFailedRequests(String damage) throws IOException {
    var id = publish();
    var receipt = Planner.prepareSharedWrite(acting, id, OptionalInt.empty(), target());
    var store = new ReceiptStore(acting);
    store.complete(receipt, new StoredReceipt.Status.FailedUnanswered());
    var directory = root.resolve(store.directory()).resolve(receipt.id());
    var metadata = directory.resolve("receipt.json");
    var fields = fields(metadata);
    var cell = store.request(receipt).units().getFirst().getFirst();
    var cells = damage.equals("duplicate") ? List.of(cell, cell) : List.of(cell);
    var purpose = damage.equals("fidelity") ? Purpose.FIDELITY : Purpose.PLAN;
    var request =
        new TransactionRequest(
            receipt.sentRequest().key(),
            acting.dimension(),
            610,
            Map.of(),
            List.of(cells),
            purpose);
    var file = directory.resolve("request.json");
    Files.write(file, request.toBytes());
    fields.put("request", fingerprint(file));
    if (damage.equals("missing order")) fields.remove("rollback_order");
    if (damage.equals("wrong order"))
      fields.put("rollback_order", new JsonArray(List.of(new JsonInteger(1))));
    Files.write(metadata, CanonicalJson.write(new JsonObject(fields)));
    assertThrows(ClaimDesign.Refusal.class, this::plan);
    assertThrows(
        ClaimDesign.Refusal.class,
        () -> Planner.prepareSharedWrite(acting, id, OptionalInt.empty(), target()));
    assertFalse(Files.exists(directory.resolveSibling("r-000000000002")));
  }

  /// A matching request fingerprint cannot excuse a different write, even without a plan.
  @Test
  void checksFailedWritesAgainstTheCompanionDuringHistoryReplay() throws IOException {
    var id = publish();
    var receipt = Planner.prepareSharedWrite(acting, id, OptionalInt.empty(), target());
    var store = new ReceiptStore(acting);
    store.complete(receipt, new StoredReceipt.Status.FailedUnanswered());
    var directory = root.resolve(store.directory()).resolve(receipt.id());
    var request =
        new TransactionRequest(
            receipt.sentRequest().key(),
            acting.dimension(),
            610,
            Map.of(),
            List.of(List.of(new Cell(Coordinates.toSync(P), PlanData.AIR, PlanData.DIRT))));
    var file = directory.resolve("request.json");
    Files.write(file, request.toBytes());
    var metadata = directory.resolve("receipt.json");
    var fields = fields(metadata);
    fields.put("request", fingerprint(file));
    Files.write(metadata, CanonicalJson.write(new JsonObject(fields)));
    var refusal = assertThrows(ClaimDesign.Refusal.class, this::plan);
    assertTrue(refusal.getMessage().contains("request disagrees with the recorded blocks"));
  }

  /// A failed proposal still has to match the plan, even after its companion is rehashed.
  @Test
  void refusesARewrittenFailedProposalBeforeAllocatingAnotherReceipt() throws IOException {
    var id = publish();
    var receipt = Planner.prepareSharedWrite(acting, id, OptionalInt.empty(), target());
    var store = new ReceiptStore(acting);
    store.complete(receipt, new StoredReceipt.Status.FailedUnanswered());
    Planner.preflightShared(acting, id, 0);
    var directory = root.resolve(store.directory()).resolve(receipt.id());
    var claims = directory.resolve("claims.json");
    var evidence = fields(claims);
    var roles = new TreeMap<>(((JsonObject) evidence.get("roles")).members());
    var name = roles.firstKey();
    var role = new TreeMap<>(((JsonObject) roles.get(name)).members());
    role.put(
        "scoped",
        role.get("scoped").equals(JsonBoolean.TRUE) ? JsonBoolean.FALSE : JsonBoolean.TRUE);
    roles.put(name, new JsonObject(role));
    evidence.put("roles", new JsonObject(roles));
    Files.write(claims, CanonicalJson.write(new JsonObject(evidence)));
    var metadata = directory.resolve("receipt.json");
    var fields = fields(metadata);
    fields.put("claims", fingerprint(claims));
    Files.write(metadata, CanonicalJson.write(new JsonObject(fields)));
    assertThrows(
        ClaimDesign.Refusal.class,
        () -> Planner.prepareSharedWrite(acting, id, OptionalInt.empty(), target()));
    assertEquals(1, receipts().size());
  }

  @Test
  void refusesWritePreparationWithStaleCoverageOrWithoutTheLock() throws IOException {
    var id = publish();
    try (var _ = IndexFiles.planningLock(acting)) {
      assertThrows(
          EngineIoException.class,
          () -> Planner.prepareSharedWrite(acting, id, OptionalInt.empty(), target()));
    }
    assertThrows(
        ClaimDesign.Refusal.class,
        () -> Planner.prepareSharedWrite(acting, id, OptionalInt.of(0), target()));
    dab("amber", 2, 1, "stone");
    assertThrows(
        ClaimDesign.Refusal.class,
        () -> Planner.prepareSharedWrite(acting, id, OptionalInt.empty(), target()));
    assertTrue(receipts().isEmpty());
  }

  /// A snapshot can differ from the recorded visible block even when the design and proof agree.
  @Test
  void refusesDriftBeforePreparingAnyWrite() throws IOException {
    var comparison = planner.planShared(snapshot, registry, 1);
    var first = planner.publishShared(snapshot, registry, 1, FileDurability.SYSTEM);
    installFirstStage(comparison, first, 0);
    dab("amber", 1, 1, "dirt");
    var id = publish();
    var refusal =
        assertThrows(
            ClaimDesign.Refusal.class,
            () -> Planner.prepareSharedWrite(acting, id, OptionalInt.empty(), target()));
    assertTrue(refusal.getMessage().contains("request disagrees with the recorded blocks"));
    assertEquals(1, receipts().size());
  }

  /// Install canonical history evidence for the single support write without running an apply.
  private void installFirstStage(Planner.SharedPlan comparison, String plan, int stage)
      throws IOException {
    var id = "r-000000000001";
    var evidence = firstStageEvidence(comparison, id);
    var manifest = installFirstStageIndex(id, evidence);
    var metadata = new TreeMap<String, JsonValue>();
    metadata.put("kind", new JsonString("apply"));
    metadata.put("stage", new JsonInteger(stage));
    metadata.put("rollback_order", new JsonArray(List.of(new JsonInteger(0))));
    var cell = checked(comparison).plan().stageUnits(0).getFirst().getFirst();
    writeStageReceipt(plan, id, cell, metadata, evidence, manifest);
  }

  /// A committed rollback can be durable while its target still says done.
  @Test
  void retriesStageZeroAfterAnIndexedInverseWithADoneTarget() throws IOException {
    write(
        "amber/top.ae",
        "cells amber.c { box = { min = [1,2,1] max = [1,2,1] } block = \"minecraft:grass\" }");
    var comparison = planner.planShared(snapshot, registry, 1);
    var plan = planner.publishShared(snapshot, registry, 1, FileDurability.SYSTEM);
    installFirstStage(comparison, plan, 0);
    Planner.preflightShared(acting, plan, 1);
    var first = "r-000000000001";
    var inverse = "r-000000000002";
    var evidence = firstStageEvidence(comparison, first);
    var row = (JsonArray) ((JsonArray) evidence.get("rows")).elements().getFirst();
    var reversed = new ArrayList<>(row.elements().subList(0, 3));
    reversed.add(JsonInteger.of(1));
    reversed.add(JsonInteger.of(0));
    evidence.put("rows", new JsonArray(List.of(new JsonArray(reversed))));
    var metadata = new TreeMap<String, JsonValue>();
    metadata.put("kind", new JsonString("rollback"));
    metadata.put("rolls_back", new JsonString(first));
    writeStageReceipt(
        plan,
        inverse,
        new Cell(Coordinates.toSync(P), PlanData.STONE, PlanData.AIR),
        metadata,
        evidence,
        undoFirstStageIndex(inverse));
    var target = root.resolve(".ae-world/history/entries/" + first + "/receipt.json");
    assertEquals(new JsonString("done"), fields(target).get("state"));
    assertThrows(ClaimDesign.Refusal.class, () -> Planner.preflightShared(acting, plan, 1));
    assertEquals(checked(comparison).rows(), Planner.preflightShared(acting, plan, 0).rows());
    try (var mod = new ScriptedMod()) {
      configure(mod);
      mod.on("GET /v1/info", serverInfo())
          .on(
              "GET /v1/registry",
              new Reply(200, new String(PlanData.supported().toBytes(), StandardCharsets.UTF_8)));
      var result =
          SharedWriter.apply(
              acting,
              new DigestPrefix(plan.substring(2)),
              "servers.json",
              "sandbox",
              ApplyMode.DRY_RUN,
              _ -> {},
              (_, _) -> {});
      assertEquals(new ApplyOutcome.Rehearsed(plan, 2), result);
      assertEquals(2, mod.requests().size());
    }
  }

  /// The inverse removes the original span and its now empty companion, preserving the tables.
  private IndexManifest undoFirstStageIndex(String id) throws IOException {
    var directory = root.resolve(".ae-world/ownership");
    var previous = ((Reading.Accepted<IndexView>) IndexReader.shared(acting, receipts())).value();
    var chunk = Chunk.of(acting.dimension(), Coordinates.toSync(P));
    Files.delete(directory.resolve(chunk.path()));
    Files.delete(directory.resolve(chunk.claimsPath()));
    var before = previous.manifest();
    return new IndexManifest(
        before.elements(),
        before.roles(),
        before.nextElement(),
        before.nextRole(),
        new TreeMap<>(),
        Optional.of(id),
        Optional.of(new TreeMap<>()));
  }

  /// Give both sides of the fixture the same receipt, request and index checks.
  private void writeStageReceipt(
      String plan,
      String id,
      Cell cell,
      Map<String, JsonValue> metadata,
      Map<String, JsonValue> evidence,
      IndexManifest manifest)
      throws IOException {
    var directory = Files.createDirectories(root.resolve(".ae-world/history/entries/" + id));
    var request =
        new TransactionRequest(
            plan + ":" + id, acting.dimension(), 10, Map.of(), List.of(List.of(cell)));
    var file = directory.resolve("request.json");
    Files.write(file, request.toBytes());
    var answer =
        new TransactionState(
            request.key(),
            new TransactionState.Request.Recorded(fingerprint(file).value()),
            1,
            1,
            new Progress.Done(3));
    metadata.put("format", new JsonInteger(2));
    metadata.put("features", new JsonArray(List.of(new JsonString("shared_claims"))));
    metadata.put("world", new JsonString("hall"));
    metadata.put("assembly", new JsonString("amber"));
    metadata.put("plan_id", new JsonString(plan));
    metadata.put("receipt_id", new JsonString(id));
    metadata.put("server", new JsonString("sandbox"));
    metadata.put("state", new JsonString("done"));
    metadata.put("request", fingerprint(file));
    metadata.put("result", ((ReadResult.Accepted) CanonicalJson.read(answer.toBytes())).value());
    var claims = directory.resolve("claims.json");
    Files.write(claims, CanonicalJson.write(new JsonObject(evidence)));
    metadata.put("claims", fingerprint(claims));
    var receipt = directory.resolve("receipt.json");
    metadata.put("index", new JsonObject(Map.of("after", fingerprint(claims))));
    Files.write(receipt, CanonicalJson.write(new JsonObject(metadata)));
    var bytes = HistoryFixtures.headed(acting, manifest, List.of()).bytes(acting);
    Files.write(root.resolve(IndexReader.directory(acting)).resolve(IndexManifest.NAME), bytes);
    metadata.put(
        "index", new JsonObject(Map.of("after", new JsonString(Fingerprint.of(bytes).text()))));
    Files.write(receipt, CanonicalJson.write(new JsonObject(metadata)));
  }

  /// The receipt records only the changed row and the declaration referenced by that row.
  private static Map<String, JsonValue> firstStageEvidence(
      Planner.SharedPlan comparison, String id) {
    var files = comparison.files().files();
    var value = ((ReadResult.Accepted) CanonicalJson.read(files.get("claims.json"))).value();
    var evidence = new TreeMap<>(((JsonObject) value).members());
    var rows = (JsonArray) evidence.get("rows");
    var first = ((JsonArray) rows.elements().getFirst()).elements();
    int afterId = Math.toIntExact(((JsonInteger) first.get(4)).value());
    var states = (JsonArray) evidence.get("states");
    var after = new TreeMap<>(((JsonObject) states.elements().get(afterId - 1)).members());
    var claims = (JsonArray) after.get("claims");
    var claim = new TreeMap<>(((JsonObject) claims.elements().getFirst()).members());
    claim.put("source", new JsonString(id));
    after.put("claims", new JsonArray(List.of(new JsonObject(claim))));
    var tuple = new ArrayList<>(first.subList(0, 3));
    tuple.add(JsonInteger.of(0));
    tuple.add(JsonInteger.of(1));
    evidence.put("rows", new JsonArray(List.of(new JsonArray(tuple))));
    evidence.put("states", new JsonArray(List.of(new JsonObject(after))));
    evidence.remove("comparisons");
    var manifest = PlanFiles.withoutInfo(files.get("manifest.json")).orElseThrow();
    evidence.put("roles", manifest.members().get("roles"));
    return evidence;
  }

  /// Use the same state in the companion and its numerical owner record.
  private IndexManifest installFirstStageIndex(String id, Map<String, JsonValue> evidence)
      throws IOException {
    var directory = root.resolve(".ae-world/ownership");
    var chunk = Chunk.of(acting.dimension(), Coordinates.toSync(P));
    var file = directory.resolve(chunk.path());
    Files.createDirectories(file.getParent());
    Files.write(file, ChunkFile.write(List.of(IndexRecord.live(Coordinates.toSync(P), 1, 1, 1))));
    var companion = directory.resolve(chunk.claimsPath());
    var body = new TreeMap<>(evidence);
    body.remove("roles");
    body.remove("assembly");
    var row = (JsonArray) ((JsonArray) body.get("rows")).elements().getFirst();
    body.put("rows", firstApplyChunkRow(row.elements(), (JsonArray) body.remove("states")));
    Files.write(companion, CanonicalJson.write(new JsonObject(body)));
    return new IndexManifest(
        new TreeMap<>(Map.of("amber.b", 1)),
        new TreeMap<>(Map.of("core:base", new IndexManifest.Role("body", 1, false))),
        2,
        2,
        new TreeMap<>(Map.of(chunk.path(), fingerprint(file).value())),
        Optional.of(id),
        Optional.of(new TreeMap<>(Map.of(chunk.claimsPath(), fingerprint(companion).value()))));
  }

  /// These first applies each install a single claim. Chunk companions use its full unit.
  private static JsonArray firstApplyChunkRow(List<JsonValue> tuple, JsonArray states) {
    var at = new JsonArray(tuple.subList(0, 3));
    int id = Math.toIntExact(((JsonInteger) tuple.get(4)).value());
    var state = new TreeMap<>(((JsonObject) states.elements().get(id - 1)).members());
    var claims = (JsonArray) state.get("claims");
    var claim = new TreeMap<>(((JsonObject) claims.elements().getFirst()).members());
    if (claim.get("unit") == JsonNull.NULL) claim.put("unit", new JsonArray(List.of(at)));
    state.put("claims", new JsonArray(List.of(new JsonObject(claim))));
    return new JsonArray(List.of(new JsonObject(Map.of("at", at, "state", new JsonObject(state)))));
  }

  @Test
  void stopsSupportReadsAtThePreviousChangeInALongChain() throws IOException {
    write(
        "amber/top.ae",
        "cells amber.c { box = { min = [1,2,1] max = [1,15,1] } block = \"minecraft:grass\" }");
    var comparison = planner.planShared(snapshot, registry, 1);
    var checked = checked(comparison);
    assertEquals(15, checked.plan().staging().orElseThrow().stages().size());
    assertEquals(29, checked.rows().size());
    for (int stage = 1; stage < 15; stage++) {
      int index = stage;
      assertEquals(
          List.of(new Position(1, stage, 1), new Position(1, stage + 1, 1)),
          checked.rows().stream()
              .filter(row -> row.stage() == index)
              .map(row -> row.at())
              .toList());
    }
    var built = comparison.files();
    var claims =
        new String(built.files().get("claims.json"), java.nio.charset.StandardCharsets.UTF_8);
    int start = claims.indexOf(",[", claims.indexOf("\"rows\":["));
    int end = claims.indexOf(",[", start + 1);
    refusesChange(built, "claims.json", claims.substring(start, end), "");
  }

  @Test
  void refusesRehashedStageOrderAndMissingStageReads() throws IOException {
    write(
        "amber/top.ae",
        "cells amber.c { box = { min = [1,2,1] max = [1,2,1] } block = \"minecraft:grass\" }");
    var built = planner.planShared(snapshot, registry, 1).files();
    refusesChange(built, "order.json", "[[1,1,1]],[[1,2,1]]", "[[1,2,1]],[[1,1,1]]");
    refusesChange(built, "stages.json", "\"max_cells\":1", "\"max_cells\":2");
    var claims =
        new String(built.files().get("claims.json"), java.nio.charset.StandardCharsets.UTF_8);
    int start = claims.indexOf(",[", claims.indexOf("\"rows\":["));
    int end = claims.indexOf(",[", start + 1);
    refusesChange(built, "claims.json", claims.substring(start, end), "");
    refusesChange(built, "claims.json", "\"stage\":1", "\"stage\":2");
  }

  @Test
  void keepsAnIndexOnlyChangeInStageZero() throws IOException {
    var chunk =
        new SnapshotChunk.Ok(
            new ChunkPos(0, 0), List.of(PlanData.STONE), List.of(new SnapshotChunk.Run(0, 4096)));
    var captured =
        new Snapshot(
            "minecraft:overworld", 0, 0, 16, new Snapshot.Area(0, 0, 1, 1), List.of(chunk));
    snapshot = store(StoredKind.SNAPSHOT, captured.toBytes());
    var checked = checked(planner.planShared(snapshot, registry, 1));
    assertTrue(checked.plan().staging().orElseThrow().stages().isEmpty());
    assertTrue(checked.plan().cells().units().isEmpty());
    assertEquals(1, checked.plan().cells().confirms().size());
    assertEquals(0, checked.rows().getFirst().stage());
    assertNotEquals(checked.rows().getFirst().before(), checked.rows().getFirst().after());
    var id = planner.publishShared(snapshot, registry, 1, FileDurability.SYSTEM);
    assertEquals(checked.rows(), Planner.preflightShared(acting, id, 0).rows());
    assertThrows(ClaimDesign.Refusal.class, () -> Planner.preflightShared(acting, id, 1));
  }

  @Test
  void refusesAnOversizeVisibleUnitBeforePublishing() throws IOException {
    write(
        "amber/dabs.ae",
        "cells amber.b { box = { min = [1,1,1] max = [1,2,1] } block = \"minecraft:tall_grass\" }");
    var refusal =
        assertThrows(
            ClaimDesign.Refusal.class,
            () -> planner.publishShared(snapshot, registry, 1, FileDurability.SYSTEM));
    assertTrue(refusal.getMessage().contains("AE5260"), refusal.getMessage());
    var reported =
        assertInstanceOf(
            SharedPlanning.Refused.class,
            SharedPlanning.publish(planner, snapshot, registry, OptionalInt.of(1), () -> {}));
    var finding = assertInstanceOf(Finding.Named.class, reported.findings().getFirst());
    assertEquals(Code.PLAN_STAGE, finding.code());
    assertEquals(Cause.UNIT_CELLS, finding.cause());
    assertEquals("1", finding.name());
    assertFalse(Files.exists(root.resolve(".ae-world/plans")));
  }

  @Test
  void refusesRehashedStagesMissingRowsAndUnprovedForeignOwners() throws IOException {
    var built = plan().files();
    refusesChange(built, "claims.json", "\"stage\":0", "\"stage\":1");
    refusesChange(built, "claims.json", "\"world\":\"hall\"", "\"world\":\"elsewhere\"");
    refusesChange(built, "claims.json", "\"features\":[\"shared_claims\"]", "\"features\":[]");
    refusesChange(built, "claims.json", "core:base", "test:missing");
    refusesChange(built, "cells/c.0.0.json", "amber.b", "blue.b");
    refusesChange(built, "cells/c.0.0.json", "minecraft:stone", "minecraft:dirt");
    refusesChange(built, "order.json", "[1,1,1]", "[1,1,2]");
    var missing = new TreeMap<>(built.files());
    missing.remove("claims.json");
    assertTrue(
        SharedCells.readShared(acting, built.planId(), missing) instanceof Reading.Refused<?>);
  }

  /// A finished rival supplies the intended winner but cannot place its own block.
  @Test
  void comparesBothCompositionsUnderTheWorldLock() throws IOException {
    header("blue", 0, 0);
    dab("blue", 1, 1, "dirt");
    var conflict = plan().claims();
    assertTrue(conflict.blocked());
    var issue = conflict.findings().getFirst();
    assertEquals("AE4401", issue.code());
    assertTrue(
        issue.message().contains("ae plan --assembly amber --snapshot <hash> --registry <hash>"));
    assertEquals(P, issue.at());
    SharedFindingExamples.check(
        issue.code(), "amber.b and blue.b set different blocks at [1, 1, 1].");
    assertTrue(conflict.rows().getFirst().after().isEmpty());
    write("world.ae", "world hall { format = 2 language = 1 } yields amber { to = [blue] }");
    var checked = plan().claims();
    assertFalse(checked.blocked());
    assertEquals(List.of("amber.b"), checked.selected());
    assertEquals(List.of("core:base"), List.copyOf(checked.roles().keySet()));
    var warning = checked.findings().getFirst();
    assertEquals("AE4402", warning.code());
    assertTrue(warning.message().contains("amber.b gives way to blue.b"));
    assertTrue(warning.message().contains("ae apply <plan> --servers <file> --server <name>"));
    SharedFindingExamples.check(
        warning.code(), Files.readString(root.resolve("world.ae")).split(" } ", 2)[1]);
    var row = checked.rows().getFirst();
    assertEquals(P, row.at());
    assertEquals(0, row.stage());
    assertEquals(PlanData.DIRT, row.intended().orElseThrow().content());
    assertEquals(PlanData.STONE, row.after().orElseThrow().result().content());
    assertEquals(PlanData.AIR, row.after().orElseThrow().original());
    assertFalse(Files.exists(root.resolve(".ae-world/plans")));
  }

  @Test
  void aForeignSupportMustAlreadyBeBuilt() throws IOException {
    header("blue", 0, 0);
    dab("blue", 1, 1, "stone");
    dab("amber", 1, 2, "grass");
    var claims = plan().claims();
    assertEquals(List.of(P, R), claims.rows().stream().map(row -> row.at()).toList());
    assertTrue(claims.blocked());
    var issue = claims.findings().getFirst();
    assertEquals(R, issue.at());
    assertEquals("AE4409", issue.code());
    assertTrue(issue.message().contains("Apply blue to build blue.b first."));
    assertTrue(issue.message().contains("ae plan --assembly blue"));
    assertTrue(issue.message().contains("ae apply <plan> --servers <file> --server <name>"));
    SharedFindingExamples.check(
        issue.code(), issue.element() + " needs the block planned by blue.b at [1, 1, 1].");
    var staged = checked(planner.planShared(snapshot, registry, 1));
    assertTrue(staged.plan().blocking());
    assertTrue(staged.rows().getFirst().after().isEmpty());
  }

  /// The same receipt records supports next to each unit, including the unowned upper cell.
  private static StoredReceipt applyUnits(ReceiptStore store, String dimension, Position distant)
      throws IOException {
    String id = "p-0123456789abcdef";
    var distantSupport = new Position(256, 1, 1);
    var inputs =
        new ReceiptStore.ApplyInputs(
            id,
            "sandbox",
            List.of(),
            List.of(),
            List.of(
                Coordinates.toSync(P),
                Coordinates.toSync(distantSupport),
                Coordinates.toSync(ABOVE)),
            Optional.empty());
    var unit =
        List.of(
            new Cell(Coordinates.toSync(R), PlanData.AIR, PlanData.STONE),
            new Cell(Coordinates.toSync(UPPER), PlanData.AIR, PlanData.STONE));
    var prepared =
        store.prepare(
            inputs,
            receipt ->
                new TransactionRequest(
                    id + ":" + receipt,
                    dimension,
                    10,
                    Map.of(),
                    List.of(
                        unit,
                        List.of(
                            new Cell(Coordinates.toSync(distant), PlanData.AIR, PlanData.STONE)))));
    var result =
        new TransactionState(
            prepared.sentRequest().key(),
            new TransactionState.Request.Recorded(prepared.requestFingerprint()),
            3,
            3,
            new Progress.Done(2));
    return store.complete(prepared, new StoredReceipt.Status.Done(result));
  }

  private void installEarlierUnit() throws IOException {
    installEarlierUnit(new IndexManifest.Role("body", 1, false));
  }

  /// Two units share one earlier receipt. Only the near unit survives the later release.
  private void installEarlierUnit(IndexManifest.Role role) throws IOException {
    installEarlierUnit(role, EarlierMembers.LOWER_ONLY);
  }

  /// The earlier unit can include an unowned upper member.
  private enum EarlierMembers {
    LOWER_ONLY,
    BOTH
  }

  /// The current design has moved. Only the earlier request and live span can supply the seed.
  @Test
  void preparesOnlyLiveOwnershipWithoutWritingHistory() throws IOException {
    Files.delete(shares());
    var chunk =
        buildEarlierUnit(new IndexManifest.Role("body", 1, false), EarlierMembers.LOWER_ONLY);
    header("amber", 0, 0);
    dab("amber", 5, 1, "dirt");
    var existing = OpenedWorld.open(root);
    var directory = root.resolve(".ae-world/ownership");
    var manifest = directory.resolve(IndexManifest.NAME);
    var before = Files.readAllBytes(manifest);
    var receipt = root.resolve(".ae-world/history/entries/r-000000000001/receipt.json");
    var recorded = Files.readAllBytes(receipt);
    var preview = Planner.prepareActivation(existing).ownership();
    assertEquals(Optional.of(Fingerprint.of(before)), preview.previous());
    assertFalse(preview.removeScope());
    assertEquals(
        Set.of(
            IndexManifest.NAME,
            chunk.claimsPath(),
            "heads/r-000000000001.json",
            "heads/r-000000000002.json"),
        preview.files().keySet());
    assertArrayEquals(before, Files.readAllBytes(manifest));
    assertArrayEquals(recorded, Files.readAllBytes(receipt));
    assertFalse(Files.exists(directory.resolve(chunk.claimsPath())));
    var request = receipt.resolveSibling("request.json");
    var bytes = Files.readAllBytes(request);
    Files.delete(request);
    assertThrows(ClaimDesign.Refusal.class, () -> Planner.prepareActivation(existing));
    Files.write(request, bytes);
    seedEarlierCompanion(chunk, EarlierMembers.LOWER_ONLY);
    Files.createDirectory(directory.resolve("heads"));
    for (var entry : preview.files().entrySet()) {
      if (entry.getKey().startsWith("heads/"))
        Files.write(directory.resolve(entry.getKey()), entry.getValue());
    }
    var fields = fields(manifest);
    var projected =
        (JsonObject)
            ((ReadResult.Accepted) CanonicalJson.read(preview.files().get(IndexManifest.NAME)))
                .value();
    fields.put("heads", projected.members().get("heads"));
    fields.put("last", projected.members().get("last"));
    Files.write(manifest, CanonicalJson.write(new JsonObject(fields)));
    for (var file : preview.files().entrySet())
      assertArrayEquals(Files.readAllBytes(directory.resolve(file.getKey())), file.getValue());
  }

  /// Acceptance ends the first ownership at R. The neighboring span still starts at the first
  /// apply.
  @Test
  void restoresTheOriginalAfterAcceptanceAndReclaim() throws IOException {
    Files.delete(shares());
    var chunk = buildEarlierUnit(new IndexManifest.Role("body", 1, false), EarlierMembers.BOTH);
    header("amber", 0, 0);
    dab("amber", 1, 2, "stone");
    var existing = OpenedWorld.open(root);
    var store = new ReceiptStore(existing);
    var history = ((Reading.Accepted<List<StoredReceipt>>) store.read()).value();
    var index = ((Reading.Accepted<IndexView>) IndexReader.whole(existing, history)).value();
    var record = index.records(chunk).getFirst();
    var change = IndexChange.accept(index, new TreeMap<>(Map.of(chunk.path(), List.of(record))));
    var manifest = change.manifest();
    var accepted =
        new IndexAcceptance.Accepted(
            record.position(),
            List.of(),
            "amber.b",
            PlanData.STONE,
            PlanData.DIRT,
            "core:base",
            history.getFirst().id());
    var acceptance =
        new IndexAcceptance(
            Fingerprint.of(manifest.bytes(existing)).text(),
            existing.dimension(),
            manifest.receipt(),
            List.of(accepted),
            BUILD,
            4);
    try (var lock = IndexFiles.lock(existing)) {
      IndexFiles.accept(lock, root, store, history, change, IndexAcceptance.path(1), acceptance);
      reclaim(store, lock, history, manifest, chunk, change.chunks().get(chunk.path()));
    }
    var preview = Planner.prepareActivation(existing);
    var directory = root.resolve(IndexReader.directory(existing));
    Files.createDirectory(directory.resolve("heads"));
    for (var file : preview.ownership().files().entrySet()) {
      Files.write(directory.resolve(file.getKey()), file.getValue());
    }
    Files.write(shares(), ProtectionShareFile.write(preview.protections()));
    write(
        ".ae-world/format.json",
        "{\"features\":[\"shared_claims\"],\"format\":2,\"world\":\"hall\"}");
    selectAssembly("amber");
    captureStone();
    Files.delete(root.resolve("amber/dabs.ae"));
    var release = plan();
    assertFalse(release.claims().blocked());
    var restored = new TreeMap<Position, Content>();
    for (var unit : release.units()) {
      for (var cell : unit) restored.put(cell.at(), cell.to());
    }
    assertEquals(Map.of(R, PlanData.DIRT, UPPER, PlanData.AIR), restored);
  }

  /// The new request starts from the observed dirt, after the prior span has been removed.
  private void reclaim(
      ReceiptStore store,
      IndexFiles.Lock lock,
      List<StoredReceipt> history,
      IndexManifest manifest,
      Chunk chunk,
      List<IndexRecord> remaining)
      throws IOException {
    String id = "p-2222222222222222";
    var inputs =
        new ReceiptStore.ApplyInputs(
            id, "sandbox", List.of(), List.of(), List.of(), Optional.empty());
    var prepared =
        store.prepare(
            inputs,
            receipt ->
                new TransactionRequest(
                    id + ":" + receipt,
                    chunk.dimension(),
                    10,
                    Map.of(),
                    List.of(
                        List.of(new Cell(Coordinates.toSync(R), PlanData.DIRT, PlanData.STONE)))));
    var result =
        new TransactionState(
            prepared.sentRequest().key(),
            new TransactionState.Request.Recorded(prepared.requestFingerprint()),
            1,
            1,
            new Progress.Done(1));
    var done = store.complete(prepared, new StoredReceipt.Status.Done(result));
    var live = new ArrayList<>(remaining);
    live.addFirst(IndexRecord.live(Coordinates.toSync(R), 1, 1, done.number()));
    var next = manifest.with(manifest.files(), done.id());
    var change = IndexChange.of(next, new TreeMap<>(Map.of(chunk.path(), live)));
    var receipts = new ArrayList<>(history);
    receipts.add(done);
    IndexFiles.commit(lock, root, store, receipts, change);
  }

  /// The unchanged design can own both members, or the upper member can be unowned.
  private void installEarlierUnit(IndexManifest.Role role, EarlierMembers members)
      throws IOException {
    var chunk = buildEarlierUnit(role, members);
    var earlier = OpenedWorld.open(root);
    var history =
        ((Reading.Accepted<List<StoredReceipt>>) new ReceiptStore(earlier).read()).value();
    var index = ((Reading.Accepted<IndexView>) IndexReader.whole(earlier, history)).value();
    seedEarlierCompanion(chunk, members);
    write(
        ".ae-world/format.json",
        "{\"features\":[\"shared_claims\"],\"format\":2,\"world\":\"hall\"}");
    var directory = root.resolve(IndexReader.directory(acting));
    var manifest = index.manifest();
    var shared =
        new IndexManifest(
            manifest.elements(),
            manifest.roles(),
            manifest.nextElement(),
            manifest.nextRole(),
            manifest.files(),
            manifest.writtenBy(),
            Optional.of(
                new TreeMap<>(
                    Map.of(
                        chunk.claimsPath(),
                        fingerprint(directory.resolve(chunk.claimsPath())).value()))));
    Files.write(
        directory.resolve(IndexManifest.NAME),
        HistoryFixtures.headed(acting, shared, List.of()).bytes(acting));
  }

  /// Keep the ordinary manifest in place until the test supplies its own activation evidence.
  private Chunk buildEarlierUnit(IndexManifest.Role role, EarlierMembers members)
      throws IOException {
    boolean both = members == EarlierMembers.BOTH;
    write(".ae-world/format.json", "{\"features\":[],\"format\":2,\"world\":\"hall\"}");
    header("amber", 0, 2);
    write(
        "amber/assembly.ae",
        Files.readString(root.resolve("amber/assembly.ae")).replace("15,15,15", "271,15,15"));
    var world = WorldLayout.open(root);
    var store = new ReceiptStore(world);
    var distant = new Position(256, 2, 1);
    var done = applyUnits(store, world.dimension(), distant);
    var manifest =
        new IndexManifest(
            new TreeMap<>(Map.of("amber.b", 1, "amber.c", 2, "amber.d", 3)),
            new TreeMap<>(Map.of("core:base", role)),
            4,
            2,
            new TreeMap<>(),
            done.id());
    var live =
        IndexRecord.live(Coordinates.toSync(R), 1, 1, done.number(), both ? List.of() : List.of(2));
    var near = new ArrayList<>(List.of(live));
    if (both) near.add(IndexRecord.live(Coordinates.toSync(UPPER), 1, 1, done.number()));
    var chunk = Chunk.of(world.dimension(), live.position());
    var old = IndexRecord.live(Coordinates.toSync(distant), 1, 3, done.number());
    var farChunk = Chunk.of(world.dimension(), old.position());
    var change =
        IndexChange.of(
            manifest, new TreeMap<>(Map.of(chunk.path(), near, farChunk.path(), List.of(old))));
    try (var lock = IndexFiles.lock(world)) {
      var committed = IndexFiles.commit(lock, root, store, List.of(done), change);
      var release =
          store.prepareIndexOnly(
              new ReceiptStore.IndexOnlyInputs(
                  "p-1111111111111111",
                  "sandbox",
                  world.dimension(),
                  List.of(),
                  List.of(new StoredReceipt.ConfirmChunk(farChunk.cx(), farChunk.cz()))),
              new ReceiptStore.Review(Optional.empty()));
      var retired = store.complete(release, new StoredReceipt.Status.Done(Optional.empty()));
      var next = change.manifest().with(change.manifest().files(), retired.id());
      var updated =
          IndexChange.of(
              next,
              new TreeMap<>(Map.of(farChunk.path(), List.of(old.withUntil(retired.number())))));
      IndexFiles.commit(lock, root, store, List.of(committed.getFirst(), retired), updated);
    }
    return chunk;
  }

  /// Model the feature boundary with an incomplete state and an unchanged earlier apply.
  private void seedEarlierCompanion(Chunk chunk, EarlierMembers members) throws IOException {
    var directory = root.resolve(".ae-world/ownership");
    var companion = directory.resolve(chunk.claimsPath());
    var row =
        "{\"at\":[1,2,1],\"state\":{\"claims\":[],\"legacy\":\"r-000000000001\","
            + "\"original\":{\"block\":\"minecraft:air\",\"properties\":{}},\"refresh\":null,"
            + "\"result\":{\"co_owners\":[\"amber.c\"],\"content\":{\"block\":\"minecraft:stone\",\"properties\":{}},"
            + "\"owner\":{\"element\":\"amber.b\",\"role\":\"core:base\"}}}}";
    if (members == EarlierMembers.BOTH) {
      row = row.replace("\"amber.c\"", "");
      row += "," + row.replace("[1,2,1]", "[1,3,1]");
    }
    Files.writeString(
        companion,
        "{\"dimension\":\"minecraft:overworld\",\"features\":[\"shared_claims\"],\"format\":2,\"rows\":["
            + row
            + "],\"world\":\"hall\"}");
    var manifest = directory.resolve("manifest.json");
    var fields = fields(manifest);
    fields.put("features", new JsonArray(List.of(new JsonString("shared_claims"))));
    fields.put("claims", new JsonObject(Map.of(chunk.claimsPath(), fingerprint(companion))));
    Files.write(manifest, CanonicalJson.write(new JsonObject(fields)));
  }

  private static Map<String, JsonValue> fields(Path file) throws IOException {
    var value = ((ReadResult.Accepted) CanonicalJson.read(Files.readAllBytes(file))).value();
    return new TreeMap<>(((JsonObject) value).members());
  }

  private static JsonString fingerprint(Path file) throws IOException {
    return new JsonString(Fingerprint.of(Files.readAllBytes(file)).text());
  }

  /// The removed setter and its support remain relevant after a move of the assembly's bounds.
  @Test
  void reachesEarlierUnitsAndSupportsWithoutReconstructingTheRemovedDesign() throws IOException {
    Files.delete(root.resolve("amber/dabs.ae"));
    installEarlierUnit();
    header("amber", 256, 0);
    // The surviving lower cell still holds the earlier receipt's stone.
    captureStone();
    var first = plan();
    assertEquals(List.of(P, R, UPPER, ABOVE), first.coverage().footprint());
    assertEquals(List.of("amber.b", "amber.c"), first.claims().releases());
    assertEquals(Map.of("amber.b", 1, "amber.c", 1), first.claims().takeOuts());
    assertEquals(first.claims().releases(), checked(first).plan().releases().names());
    assertFalse(
        PlanFiles.withoutInfo(first.files().files().get("manifest.json"))
            .orElseThrow()
            .members()
            .containsKey("released_through"));
    assertEquals(List.of("AE4405"), first.claims().findings().stream().map(f -> f.code()).toList());
    assertTrue(first.claims().rows().get(1).after().orElseThrow().claims().isEmpty());
    assertEquals(List.of("amber"), List.copyOf(first.coverage().candidates().keySet()));
    header("blue", 0, 0);
    write(
        "blue/assembly.ae",
        Files.readString(root.resolve("blue/assembly.ae")).replace("15,15,15", "15,0,15"));
    assertEquals(List.of("amber", "blue"), List.copyOf(plan().coverage().candidates().keySet()));
  }

  /// A refresh of the last built design can exceed both transaction limits in its claim rows.
  @Test
  void unchangedEarlierDesignRefreshesWithoutWriteUnits() throws IOException {
    installUnchangedDesign();
    var comparison = planner.planShared(snapshot, registry, 1);
    var warning = comparison.claims().findings().getFirst();
    assertEquals("AE4405", warning.code());
    assertEquals(R, warning.at());
    assertRepeatApply(warning.message());
    SharedFindingExamples.check(
        warning.code(), "Apply amber again with " + warning.element() + " unchanged at [1, 2, 1].");
    var checked = checked(comparison);
    assertFalse(checked.plan().blocking());
    assertTrue(checked.plan().releases().names().isEmpty());
    assertTrue(comparison.units().isEmpty());
    assertEquals(
        new Outcome.Done<>(new Staging(1, List.of())), Staging.split(1, 1, comparison.units()));
    assertTrue(comparison.files().files().get("claims.json").length > 1);
    assertEquals(
        List.of(R, UPPER),
        checked.rows().stream()
            .filter(row -> row.before().flatMap(state -> state.legacy()).isPresent())
            .map(row -> row.at())
            .toList());
    assertEquals(checked(plan()).rows(), checked.rows());
    var id = planner.publishShared(snapshot, registry, 1, FileDurability.SYSTEM);
    assertEquals(checked.rows(), Planner.preflightShared(acting, id, 0).rows());
    var review = publishWithReview(OptionalInt.of(1)).review();
    assertEquals(comparison.claims().findings(), review.findings());
    assertFalse(review.blocking());
    assertTrue(review.cells().stream().noneMatch(WriteCell.class::isInstance));
    var ownership = root.resolve(IndexReader.directory(acting));
    var chunk = Chunk.of(acting.dimension(), Coordinates.toSync(R));
    var visible = Files.readAllBytes(ownership.resolve(chunk.path()));
    var receipt = Planner.refreshShared(acting, id, "sandbox", FileDurability.SYSTEM).orElseThrow();
    assertTrue(receipt.indexOnly());
    assertEquals("r-000000000003", receipt.id());
    assertEquals(
        Optional.of(fingerprint(ownership.resolve("manifest.json")).value()), receipt.indexAfter());
    assertArrayEquals(visible, Files.readAllBytes(ownership.resolve(chunk.path())));
    var directory = root.resolve(new ReceiptStore(acting).directory()).resolve(receipt.id());
    assertFalse(Files.exists(directory.resolve("request.json")));
    assertFalse(fields(directory.resolve("receipt.json")).containsKey("stage"));
    assertTrue(Files.size(directory.resolve("claims.json")) > 1);
    assertEquals(
        fingerprint(directory.resolve("claims.json")),
        fields(directory.resolve("receipt.json")).get("claims"));
    assertEquals(
        List.of(R, UPPER),
        checked(plan()).rows().stream()
            .filter(row ->
                row.before().flatMap(state -> state.refresh()).equals(Optional.of(receipt.id())))
            .map(row -> row.at())
            .toList());
    var repeated = planner.publishShared(snapshot, registry, 1, FileDurability.SYSTEM);
    assertTrue(
        Planner.preflightShared(acting, repeated, 0).rows().stream()
            .allMatch(row -> row.before().equals(row.after())));
    assertEquals(
        Optional.empty(),
        Planner.refreshShared(acting, repeated, "sandbox", FileDurability.SYSTEM));
    assertEquals(3, receipts().size());
    assertFalse(Files.exists(root.resolve(IndexReader.pending(acting))));
  }

  /// A missing plan and a missing assembly cannot change the identity of an offline inverse.
  @ParameterizedTest
  @ValueSource(strings = {"direct", "staged", "prepared", "target", "chunk", "manifest", "indexed"})
  void reversesTheFirstClaimOnceWithoutThePlanOrDesign(String boundary) throws IOException {
    captureStone();
    var target = applyOffline();
    var directory = root.resolve(IndexReader.directory(acting));
    var chunk = Chunk.of(acting.dimension(), Coordinates.toSync(P));
    var manifest = directory.resolve("manifest.json");
    var before = fields(manifest);
    var firstHead = directory.resolve("heads/" + target.id() + ".json");
    var originalHead = Files.readAllBytes(firstHead);
    var entries = root.resolve(new ReceiptStore(acting).directory());
    var original = entries.resolve(target.id());
    var claims = Files.readAllBytes(original.resolve("claims.json"));
    var marker = directory.resolve("pending.json");
    Files.move(
        root.resolve(PlanPaths.directory(acting, target.planId())), root.resolve("old-plan"));
    Files.delete(root.resolve("amber/assembly.ae"));
    Files.delete(root.resolve("amber/dabs.ae"));
    header("blue", 0, 0);
    selectAssembly("blue");
    if (!boundary.equals("direct")) {
      interruptInverse(boundary, target, chunk, original);
      assertEquals(!boundary.equals("staged"), Files.exists(marker));
      Planner.recoverSharedRefresh(acting);
      Planner.recoverSharedRefresh(acting);
      assertFalse(Files.exists(marker));
      assertEquals(2, receipts().size());
      if (boundary.equals("staged")) {
        assertEquals(target, receipts().getFirst());
        assertInstanceOf(
            StoredReceipt.Status.FailedUnanswered.class, receipts().getLast().status());
        assertEquals(before, fields(manifest));
        assertTrue(Files.exists(directory.resolve(chunk.path())));
        assertTrue(Files.exists(directory.resolve(chunk.claimsPath())));
      }
    }
    if (boundary.equals("staged") || boundary.equals("direct")) undo(target);
    var history = receipts();
    assertEquals(boundary.equals("staged") ? 3 : 2, history.size());
    var inverse = history.getLast();
    assertEquals(new StoredReceipt.Kind.Rollback(target.id(), List.of()), inverse.kind());
    assertEquals(target.request(), inverse.request());
    assertEquals(target.planId(), inverse.planId());
    assertEquals(target.server(), inverse.server());
    assertEquals("amber", inverse.claimEntry().orElseThrow().assembly());
    assertInstanceOf(StoredReceipt.Status.Done.class, inverse.status());
    assertInstanceOf(StoredReceipt.Status.RolledBack.class, history.getFirst().status());
    assertArrayEquals(claims, Files.readAllBytes(original.resolve("claims.json")));
    assertFalse(Files.exists(entries.resolve(inverse.id()).resolve("request.json")));
    assertEquals(Optional.of(fingerprint(manifest).value()), inverse.indexAfter());
    assertArrayEquals(originalHead, Files.readAllBytes(firstHead));
    var pairs = ((JsonArray) fields(manifest).get("heads")).elements();
    var inverseHead = directory.resolve("heads/" + inverse.id() + ".json");
    assertEquals(
        List.of(
            new JsonArray(List.of(new JsonString(target.id()), fingerprint(firstHead))),
            new JsonArray(List.of(new JsonString(inverse.id()), fingerprint(inverseHead)))),
        pairs);
    assertEquals(JsonBoolean.TRUE, fields(inverseHead).get("complete"));
    assertEquals(
        new JsonArray(List.of(new JsonString(chunk.path()))), fields(inverseHead).get("chunks"));
    assertFalse(Files.exists(directory.resolve(chunk.path())));
    assertFalse(Files.exists(directory.resolve(chunk.claimsPath())));
    for (var key : List.of("elements", "roles", "next_element", "next_role")) {
      assertEquals(before.get(key), fields(manifest).get(key));
    }
    assertThrows(ClaimDesign.Refusal.class, () -> undo(target));
    assertEquals(history, receipts());
  }

  /// Force each durable boundary, including the target update before the first chunk removal.
  private void interruptInverse(String boundary, StoredReceipt target, Chunk chunk, Path original)
      throws IOException {
    var directory = root.resolve(IndexReader.directory(acting));
    var marker = directory.resolve("pending.json");
    var manifest = directory.resolve("manifest.json");
    var before = Files.readAllBytes(manifest);
    var entry = original.resolveSibling(ReceiptStore.idOf(receipts().size() + 1));
    FileDurability stop =
        (path, channel) -> {
          channel.force(true);
          boolean interrupt =
              switch (boundary) {
                case "staged" -> path.equals(directory.resolve("staged"));
                case "prepared" -> Files.exists(marker);
                case "target" -> path.equals(original);
                case "chunk" -> !Files.exists(directory.resolve(chunk.path()));
                case "manifest" -> !Arrays.equals(before, Files.readAllBytes(manifest));
                case "indexed" -> path.equals(entry);
                default -> throw new IllegalArgumentException(boundary);
              };
          if (interrupt) throw new IOException("Interrupted at " + boundary);
        };
    assertThrows(EngineIoException.class, () -> SharedRollback.offline(acting, target.id(), stop));
  }

  /// A matching manifest digest cannot substitute for a projection of the checked receipt.
  @ParameterizedTest
  @ValueSource(strings = {"missing", "forged"})
  void refusesAnUnprovedInventoryBeforePlanningOrReversing(String damage) throws IOException {
    captureStone();
    var target = applyOffline();
    var directory = root.resolve(IndexReader.directory(acting));
    var manifest = directory.resolve(IndexManifest.NAME);
    var members = fields(manifest);
    if (damage.equals("missing")) {
      members.remove("heads");
    } else {
      var path = directory.resolve("heads/" + target.id() + ".json");
      var head = fields(path);
      head.put(
          "dependencies", new JsonArray(List.of(new JsonString("test/other/r.0.0/c.0.0.own"))));
      Files.write(path, CanonicalJson.write(new JsonObject(head)));
      var pair = new JsonArray(List.of(new JsonString(target.id()), fingerprint(path)));
      members.put("heads", new JsonArray(List.of(pair)));
    }
    Files.write(manifest, CanonicalJson.write(new JsonObject(members)));
    var receipt =
        root.resolve(new ReceiptStore(acting).directory())
            .resolve(target.id())
            .resolve("receipt.json");
    var body = fields(receipt);
    body.put("index", new JsonObject(Map.of("after", fingerprint(manifest))));
    Files.write(receipt, CanonicalJson.write(new JsonObject(body)));
    assertTrue(assertThrows(ClaimDesign.Refusal.class, this::plan).getMessage().contains("AE4407"));
    assertTrue(
        assertThrows(ClaimDesign.Refusal.class, () -> undo(target))
            .getMessage()
            .contains("AE4407"));
    assertEquals(1, receipts().size());
    assertFalse(Files.exists(directory.resolve("pending.json")));
  }

  /// A visible done rename can still be volatile. A second interruption at its directory force must
  /// leave the target done so that either version of the inverse can be read on retry.
  @Test
  void forcesTheReplayedInverseBeforeMarkingItsTarget() throws IOException {
    captureStone();
    var target = applyOffline();
    var store = new ReceiptStore(acting);
    var entries = root.resolve(store.directory());
    var chunk = Chunk.of(acting.dimension(), Coordinates.toSync(P));
    interruptInverse("prepared", target, chunk, entries.resolve(target.id()));
    var prepared = receipts().getLast();
    var inverse = entries.resolve(prepared.id());
    var done = store.complete(prepared, new StoredReceipt.Status.Done(Optional.empty()));
    FileDurability stop =
        (path, channel) -> {
          if (path.equals(inverse)) throw new IOException("Interrupted inverse directory force");
          channel.force(true);
        };
    try (var lock = IndexFiles.sharedLock(acting, stop)) {
      assertThrows(EngineIoException.class, () -> lock.recover(new SharedRefresh()));
    }
    assertEquals(List.of(target, done), receipts());
    var marker = root.resolve(IndexReader.pending(acting));
    assertTrue(Files.exists(marker));
    assertTrue(Files.exists(marker.resolveSibling(chunk.path())));
    Planner.recoverSharedRefresh(acting);
    Planner.recoverSharedRefresh(acting);
    assertFalse(Files.exists(marker));
    assertEquals(2, receipts().size());
    assertInstanceOf(StoredReceipt.Status.RolledBack.class, receipts().getFirst().status());
    assertEquals(done.id(), receipts().getLast().id());
    assertTrue(receipts().getLast().indexAfter().isPresent());
  }

  /// A damaged decision or an altered inverse cannot publish even the first removal.
  @ParameterizedTest
  @ValueSource(strings = {"target", "claims", "server", "missing-removal"})
  void refusesInconsistentInverseRecovery(String damage) throws IOException {
    captureStone();
    var target = applyOffline();
    var directory = root.resolve(IndexReader.directory(acting));
    var chunk = Chunk.of(acting.dimension(), Coordinates.toSync(P));
    var entries = root.resolve(new ReceiptStore(acting).directory());
    var original = entries.resolve(target.id());
    interruptInverse("prepared", target, chunk, original);
    var marker = directory.resolve("pending.json");
    var pending = fields(marker);
    assertEquals(new JsonString(target.id()), pending.get("rolls_back"));
    var inverse = entries.resolve(receipts().getLast().id());
    switch (damage) {
      case "target" -> pending.remove("rolls_back");
      case "claims" -> Files.writeString(inverse.resolve("claims.json"), "{}");
      case "server" -> {
        var file = inverse.resolve("receipt.json");
        var metadata = fields(file);
        metadata.put("server", new JsonString("other"));
        Files.write(file, CanonicalJson.write(new JsonObject(metadata)));
      }
      case "missing-removal" -> {
        var files = new TreeMap<>(((JsonObject) pending.get("files")).members());
        files.remove(chunk.path());
        pending.put("files", new JsonObject(files));
      }
      default -> throw new IllegalArgumentException(damage);
    }
    var bytes = CanonicalJson.write(new JsonObject(pending));
    Files.write(marker, bytes);
    assertThrows(IOException.class, () -> Planner.recoverSharedRefresh(acting));
    assertArrayEquals(bytes, Files.readAllBytes(marker));
    assertTrue(Files.exists(directory.resolve(chunk.path())));
    assertTrue(Files.exists(directory.resolve(chunk.claimsPath())));
    assertEquals(new JsonString("done"), fields(original.resolve("receipt.json")).get("state"));
    assertEquals(new JsonString("prepared"), fields(inverse.resolve("receipt.json")).get("state"));
  }

  /// Refuse a later claim-only blocker, then restore the preceding numerical and companion bytes.
  @Test
  void restoresTheExactPriorSpanAndHiddenSourceAfterHandover() throws IOException {
    captureStone();
    var first = applyOffline();
    header("blue", 0, 0);
    dab("blue", 1, 1, "stone");
    write("world.ae", "world hall { format = 2 language = 1 } yields blue { to = [amber] }");
    selectAssembly("blue");
    var hidden = applyOffline();
    var directory = root.resolve(IndexReader.directory(acting));
    var chunk = Chunk.of(acting.dimension(), Coordinates.toSync(P));
    var prior = Files.readAllBytes(directory.resolve(chunk.path()));
    var states = Files.readAllBytes(directory.resolve(chunk.claimsPath()));
    selectAssembly("amber");
    Files.delete(root.resolve("amber/dabs.ae"));
    var handover = applyOffline();
    var blocked = assertThrows(ClaimDesign.Refusal.class, () -> undo(hidden));
    assertTrue(blocked.getMessage().contains("Undo " + handover.id() + " first."));
    assertEquals(3, receipts().size());
    undo(handover);
    assertArrayEquals(prior, Files.readAllBytes(directory.resolve(chunk.path())));
    assertArrayEquals(states, Files.readAllBytes(directory.resolve(chunk.claimsPath())));
    undo(hidden);
    assertArrayEquals(prior, Files.readAllBytes(directory.resolve(chunk.path())));
    undo(first);
    assertFalse(Files.exists(directory.resolve(chunk.path())));
  }

  /// Refreshing an earlier share changes a span. Undo restores the old evidence but preserves the
  /// immutable boundary for earlier rollbacks.
  @Test
  void restoresAnEarlierShareAndPreservesTheRefreshBoundary() throws IOException {
    installEarlierUnit();
    header("amber", 0, 0);
    dab("amber", 1, 2, "stone");
    captureStone();
    var directory = root.resolve(IndexReader.directory(acting));
    var chunk = Chunk.of(acting.dimension(), Coordinates.toSync(R));
    var prior = Files.readAllBytes(directory.resolve(chunk.path()));
    var states = Files.readAllBytes(directory.resolve(chunk.claimsPath()));
    var refresh = applyOffline();
    undo(refresh);
    assertArrayEquals(prior, Files.readAllBytes(directory.resolve(chunk.path())));
    assertArrayEquals(states, Files.readAllBytes(directory.resolve(chunk.claimsPath())));
    var blocked = assertThrows(ClaimDesign.Refusal.class, () -> undo(receipts().getFirst()));
    assertTrue(blocked.getMessage().contains(refresh.id()));
    assertTrue(blocked.getMessage().contains("applying this assembly again prevents undo"));
    assertTrue(blocked.getMessage().contains("AE4408"));
    assertTrue(blocked.getMessage().contains("ae plan --assembly amber"));
    SharedFindingExamples.check(
        "AE4408", "Undo the repeat apply of amber, then try to undo the earlier apply.");
    assertEquals(4, receipts().size());
  }

  /// Use the internal offline entry without a server or a plan.
  private StoredReceipt undo(StoredReceipt target) throws IOException {
    return SharedRollback.offline(acting, target.id(), FileDurability.SYSTEM);
  }

  /// Releasing the primary owner promotes a hidden contribution without replacing its source.
  @Test
  void handsOverEqualContentAndRetainsTheSurvivingSource() throws IOException {
    captureStone();
    var original = applyOffline();
    header("blue", 0, 0);
    dab("blue", 1, 1, "stone");
    write("world.ae", "world hall { format = 2 language = 1 } yields blue { to = [amber] }");
    selectAssembly("blue");
    var shared = applyOffline();
    var both = checked(plan()).rows().getFirst().before().orElseThrow();
    assertEquals(PlanData.STONE, both.original());
    assertEquals("amber.b", both.result().owner().orElseThrow().element());
    assertEquals(2, both.claims().size());
    selectAssembly("amber");
    Files.delete(root.resolve("amber/dabs.ae"));
    assertTrue(plan().claims().takeOuts().isEmpty());
    var released = applyOffline();
    var apply = (StoredReceipt.Kind.Apply) released.kind();
    var chunk = new StoredReceipt.ConfirmChunk(0, 0);
    assertEquals(List.of(chunk), apply.confirmChunks());
    assertEquals(List.of(chunk), apply.releaseChunks());
    selectAssembly("blue");
    var after = checked(plan()).rows().getFirst().before().orElseThrow();
    assertEquals(PlanData.STONE, after.original());
    assertEquals("blue.b", after.result().owner().orElseThrow().element());
    assertEquals(List.of(), after.result().coOwners());
    assertEquals(Optional.of(shared.id()), after.claims().getFirst().source());
    var index = ((Reading.Accepted<IndexView>) IndexReader.shared(acting, receipts())).value();
    var at = Coordinates.toSync(P);
    assertEquals(
        List.of(
            IndexRecord.live(at, 1, 1, original.number()).withUntil(released.number()),
            IndexRecord.live(at, 1, 2, released.number())),
        index.records(Chunk.of(acting.dimension(), at)));
    assertEquals(
        Optional.empty(),
        Planner.refreshShared(acting, publish(), "sandbox", FileDurability.SYSTEM));
    assertEquals(3, receipts().size());
  }

  /// An earlier co-owner can leave without changing the primary owner's block or original.
  @Test
  void retiresAnEarlierShareDuringRefresh() throws IOException {
    installEarlierUnit();
    header("amber", 0, 0);
    dab("amber", 1, 2, "stone");
    captureStone();
    var receipt = applyOffline();
    var apply = (StoredReceipt.Kind.Apply) receipt.kind();
    assertEquals(List.of(new StoredReceipt.ConfirmChunk(0, 0)), apply.confirmChunks());
    assertEquals(List.of(new StoredReceipt.ConfirmChunk(0, 0)), apply.releaseChunks());
    var state =
        checked(plan()).rows().stream()
            .filter(row -> row.at().equals(R))
            .findFirst()
            .orElseThrow()
            .before()
            .orElseThrow();
    assertEquals(PlanData.AIR, state.original());
    assertTrue(state.result().coOwners().isEmpty());
    assertEquals(Optional.of(receipt.id()), state.refresh());
    var index = ((Reading.Accepted<IndexView>) IndexReader.shared(acting, receipts())).value();
    var at = Coordinates.toSync(R);
    assertEquals(
        List.of(
            IndexRecord.live(at, 1, 1, 1, List.of(2)).withUntil(receipt.number()),
            IndexRecord.live(at, 1, 1, receipt.number())),
        index.records(Chunk.of(acting.dimension(), at)));
  }

  /// A losing assembly can replace and remove a hidden contribution without retiring the winner.
  @Test
  void updatesAndReleasesAHiddenContributionWithoutChangingTheSpan() throws IOException {
    captureStone();
    var visible = applyOffline();
    header("blue", 0, 0);
    dab("blue", 1, 1, "dirt");
    write("world.ae", "world hall { format = 2 language = 1 } yields blue { to = [amber] }");
    selectAssembly("blue");
    var path =
        root.resolve(IndexReader.directory(acting))
            .resolve(Chunk.of(acting.dimension(), Coordinates.toSync(P)).path());
    var before = Files.readAllBytes(path);
    applyOffline();
    dab("blue", 1, 1, "grass");
    var hidden = applyOffline();
    var state =
        checked(plan()).rows().stream()
            .filter(row -> row.at().equals(P))
            .findFirst()
            .orElseThrow()
            .before()
            .orElseThrow();
    assertEquals(Optional.of(visible.id()), state.claims().getFirst().source());
    assertEquals(Optional.of(hidden.id()), state.claims().getLast().source());
    Files.delete(root.resolve("blue/dabs.ae"));
    assertTrue(plan().claims().takeOuts().isEmpty());
    var removed = applyOffline();
    assertTrue(((StoredReceipt.Kind.Apply) removed.kind()).releaseChunks().isEmpty());
    assertArrayEquals(before, Files.readAllBytes(path));
    selectAssembly("amber");
    assertEquals(
        List.of(state.claims().getFirst()),
        checked(plan()).rows().getFirst().before().orElseThrow().claims());
  }

  /// The last release leaves a retired span but no companion in the chunk.
  @ParameterizedTest
  @ValueSource(strings = {"staged", "prepared", "chunk", "manifest", "indexed"})
  void recoversLastReleaseWithoutThePlan(String boundary) throws IOException {
    captureStone();
    var initial = applyOffline();
    Files.delete(root.resolve("amber/dabs.ae"));
    var id = publish();
    var chunk = Chunk.of(acting.dimension(), Coordinates.toSync(P));
    var directory = root.resolve(IndexReader.directory(acting));
    var companion = directory.resolve(chunk.claimsPath());
    var before = Files.readAllBytes(directory.resolve(chunk.path()));
    interruptRefresh(id, boundary);
    Files.move(root.resolve(PlanPaths.directory(acting, id)), root.resolve("removed-plan"));
    Planner.recoverSharedRefresh(acting);
    Planner.recoverSharedRefresh(acting);
    var last = receipts().getLast();
    assertEquals(2, receipts().size());
    assertFalse(Files.exists(directory.resolve("pending.json")));
    if (boundary.equals("staged")) {
      assertTrue(last.status() instanceof StoredReceipt.Status.FailedUnanswered);
      assertTrue(Files.exists(companion));
      assertArrayEquals(before, Files.readAllBytes(directory.resolve(chunk.path())));
      return;
    }
    assertTrue(last.indexAfter().isPresent());
    assertFalse(Files.exists(companion));
    assertEquals(
        List.of(
            IndexRecord.live(Coordinates.toSync(P), 1, 1, initial.number())
                .withUntil(last.number())),
        ChunkFile.read(Files.readAllBytes(directory.resolve(chunk.path()))).orElseThrow());
    assertTrue(checked(plan()).rows().isEmpty());
  }

  /// A release includes positions acquired after publication even if their name is unchanged.
  @Test
  void refusesAStaleReleaseWithNewOwnershipOutsideItsRows() throws IOException {
    captureStone();
    applyOffline();
    Files.delete(root.resolve("amber/dabs.ae"));
    var release = publish();
    write(
        "amber/dabs.ae",
        "cells amber.b { box = { min = [1,1,1] max = [2,1,1] } block = \"minecraft:stone\" }");
    applyOffline();
    Files.delete(root.resolve("amber/dabs.ae"));
    var refused =
        assertThrows(
            ClaimDesign.Refusal.class,
            () -> Planner.refreshShared(acting, release, "sandbox", FileDurability.SYSTEM));
    assertTrue(refused.getMessage().contains("AE4406"));
    assertEquals(2, receipts().size());
    assertFalse(Files.exists(root.resolve(IndexReader.pending(acting))));
  }

  /// The staged fingerprint alone cannot prove the previous owner of a retired record.
  @ParameterizedTest
  @ValueSource(strings = {"owner", "role", "shares", "start"})
  void refusesARehashedRetirementThatDisagreesWithTheFormerOwner(String field) throws IOException {
    captureStone();
    applyOffline();
    header("blue", 0, 0);
    dab("blue", 1, 1, "stone");
    write("world.ae", "world hall { format = 2 language = 1 } yields blue { to = [amber] }");
    selectAssembly("blue");
    applyOffline();
    selectAssembly("amber");
    Files.delete(root.resolve("amber/dabs.ae"));
    interruptRefresh(publish(), "prepared");
    var marker = root.resolve(IndexReader.pending(acting));
    var path = Chunk.of(acting.dimension(), Coordinates.toSync(R)).path();
    var staged = marker.resolveSibling("staged");
    var record = fields(marker);
    var files = new TreeMap<>(((JsonObject) record.get("files")).members());
    var numerical = staged.resolve(((JsonString) files.get(path)).value().substring(7));
    var rows = new ArrayList<>(ChunkFile.read(Files.readAllBytes(numerical)).orElseThrow());
    var original = rows.getFirst();
    var changed =
        IndexRecord.live(
            original.position(),
            field.equals("role") ? 2 : 1,
            field.equals("owner") ? 2 : 1,
            field.equals("start") ? 2 : 1,
            field.equals("shares") ? List.of(2) : List.of());
    rows.set(0, changed.withUntil(original.until()));
    var bytes = ChunkFile.write(rows);
    var print = new JsonString(Fingerprint.of(bytes).text());
    Files.write(staged.resolve(print.value().substring(7)), bytes);
    files.put(path, print);
    var manifest =
        fields(staged.resolve(((JsonString) files.get("manifest.json")).value().substring(7)));
    var listed = new TreeMap<>(((JsonObject) manifest.get("files")).members());
    listed.put(path, print);
    manifest.put("files", new JsonObject(listed));
    if (field.equals("role")) {
      var roles = new TreeMap<>(((JsonObject) manifest.get("roles")).members());
      roles.put(
          "test:other",
          new JsonObject(
              Map.of(
                  "id",
                  new JsonInteger(2),
                  "class",
                  new JsonString("body"),
                  "scoped",
                  JsonBoolean.FALSE)));
      manifest.put("roles", new JsonObject(roles));
      manifest.put("next_role", new JsonInteger(3));
    }
    var proposed = CanonicalJson.write(new JsonObject(manifest));
    var after = new JsonString(Fingerprint.of(proposed).text());
    Files.write(staged.resolve(after.value().substring(7)), proposed);
    files.put("manifest.json", after);
    record.put("after", after);
    record.put("files", new JsonObject(files));
    Files.write(marker, CanonicalJson.write(new JsonObject(record)));
    var prior = Files.readAllBytes(marker.resolveSibling(path));
    assertThrows(IOException.class, () -> Planner.recoverSharedRefresh(acting));
    assertTrue(Files.exists(marker));
    assertArrayEquals(prior, Files.readAllBytes(marker.resolveSibling(path)));
    assertTrue(receipts().getLast().status() instanceof StoredReceipt.Status.Prepared);
  }

  /// A pending release cannot proceed without its exact numerical retirement.
  @ParameterizedTest
  @ValueSource(strings = {"missing", "damaged", "omitted"})
  void refusesInvalidNumericalEvidenceBeforeRemovingACompanion(String damage) throws IOException {
    captureStone();
    applyOffline();
    Files.delete(root.resolve("amber/dabs.ae"));
    interruptRefresh(publish(), "prepared");
    var marker = root.resolve(IndexReader.pending(acting));
    var chunk = Chunk.of(acting.dimension(), Coordinates.toSync(P));
    var record = fields(marker);
    var files = new TreeMap<>(((JsonObject) record.get("files")).members());
    var digest = ((JsonString) files.get(chunk.path())).value().substring(7);
    var staged = marker.resolveSibling("staged").resolve(digest);
    if (damage.equals("missing")) Files.delete(staged);
    else if (damage.equals("damaged")) Files.writeString(staged, "{}");
    else {
      files.remove(chunk.path());
      record.put("files", new JsonObject(files));
      Files.write(marker, CanonicalJson.write(new JsonObject(record)));
    }
    var old = Files.readAllBytes(marker.resolveSibling(chunk.path()));
    assertThrows(IOException.class, () -> Planner.recoverSharedRefresh(acting));
    assertTrue(Files.exists(marker));
    assertTrue(Files.exists(marker.resolveSibling(chunk.claimsPath())));
    assertArrayEquals(old, Files.readAllBytes(marker.resolveSibling(chunk.path())));
    assertTrue(receipts().getLast().status() instanceof StoredReceipt.Status.Prepared);
  }

  /// A request that would change the block cannot take the offline path.
  @Test
  void refusesWritesBeforePreparingOfflineEvidence() throws IOException {
    var id = publish();
    assertThrows(
        ClaimDesign.Refusal.class,
        () -> Planner.refreshShared(acting, id, "sandbox", FileDurability.SYSTEM));
    assertTrue(receipts().isEmpty());
  }

  /// Reopen the current world as a sibling with the same checked snapshot.
  private void selectAssembly(String name) throws IOException {
    acting = OpenedWorld.readAssembly(root, name);
    planner = new Planner(acting, BUILD, new ComponentRegistry.Session(), new SnapshotCache());
  }

  /// Publish and apply through the locked path and require an indexed, unstaged receipt.
  private StoredReceipt applyOffline() throws IOException {
    var receipt =
        Planner.refreshShared(acting, publish(), "sandbox", FileDurability.SYSTEM).orElseThrow();
    assertTrue(receipt.indexOnly());
    assertTrue(receipt.indexAfter().isPresent());
    assertTrue(((StoredReceipt.Kind.Apply) receipt.kind()).stage().isEmpty());
    return receipt;
  }

  /// A first claim and its final release must persist all affected ancestors before publication.
  @Test
  void forcesTheNewChunkAndItsRemovalBeforePublishingEachManifest() throws IOException {
    installFixtureComponent(
        Path.of(System.getProperty("assembly.fixtureRoot"), "lowering", "base", "site"),
        "fixture.shapes");
    write(
        "amber/dabs.ae",
        "piece amber.cut { at = { min = [1,1,1] max = [1,1,1] } block = \"minecraft:air\" role = 4"
            + " }");
    var directory = root.resolve(IndexReader.directory(acting));
    var chunk = Chunk.of(acting.dimension(), Coordinates.toSync(P));
    var companion = directory.resolve(chunk.claimsPath());
    var parent = companion.getParent();
    assertFalse(Files.exists(parent));
    assertChunkDurableBeforeManifest(directory, parent);
    assertTrue(Files.exists(companion));
    assertFalse(Files.exists(directory.resolve(chunk.path())));
    Files.delete(root.resolve("amber/dabs.ae"));
    assertChunkDurableBeforeManifest(directory, parent);
    assertFalse(Files.exists(parent));
  }

  /// Record only forces after the chunk changed and before the new manifest appeared.
  private void assertChunkDurableBeforeManifest(Path directory, Path parent) throws IOException {
    var manifest = directory.resolve("manifest.json");
    var original = Files.exists(manifest) ? Files.readAllBytes(manifest) : new byte[0];
    boolean creating = !Files.exists(parent);
    var forced = new ArrayList<Path>();
    FileDurability durability =
        (path, channel) -> {
          channel.force(true);
          if (Files.exists(parent) == creating
              && (!Files.exists(manifest)
                  || Arrays.equals(original, Files.readAllBytes(manifest)))) {
            forced.add(path);
          }
        };
    assertTrue(Planner.refreshShared(acting, publish(), "sandbox", durability).isPresent());
    var expected = new ArrayList<Path>();
    for (var path = parent; !path.equals(directory); path = path.getParent()) {
      if (creating) expected.add(path);
    }
    expected.add(directory);
    assertEquals(expected, forced.stream().filter(expected::contains).distinct().toList());
  }

  /// A clear of already empty space adds a claim without changing the effective owner or content.
  @ParameterizedTest
  @ValueSource(strings = {"direct", "prepared", "chunk"})
  void refreshesLegacyOwnersAndAnOwnerlessClear(String boundary) throws IOException {
    installUnchangedDesign();
    var clear = new Position(15, 15, 15);
    installFixtureComponent(
        Path.of(System.getProperty("assembly.fixtureRoot"), "lowering", "base", "site"),
        "fixture.shapes");
    write(
        "amber/clear.ae",
        "piece amber.cut { at = { min = [15,15,15] max = [15,15,15] } block = \"minecraft:air\""
            + " role = 4 }");
    var chunk =
        new SnapshotChunk.Ok(
            new ChunkPos(0, 0),
            List.of(PlanData.STONE, PlanData.AIR),
            List.of(new SnapshotChunk.Run(0, 4095), new SnapshotChunk.Run(1, 1)));
    var captured =
        new Snapshot(
            "minecraft:overworld", 0, 0, 16, new Snapshot.Area(0, 0, 1, 1), List.of(chunk));
    snapshot = store(StoredKind.SNAPSHOT, captured.toBytes());
    var id = publish();
    var checked = Planner.preflightShared(acting, id, 0);
    assertTrue(checked.plan().cells().units().isEmpty());
    assertTrue(checked.plan().cells().confirms().isEmpty());
    assertTrue(checked.plan().releases().names().isEmpty());
    var row =
        checked.rows().stream().filter(each -> each.at().equals(clear)).findFirst().orElseThrow();
    assertTrue(row.before().isEmpty());
    assertTrue(row.after().orElseThrow().result().owner().isEmpty());
    assertEquals(PlanData.AIR, row.after().orElseThrow().original());
    var ownership =
        root.resolve(IndexReader.directory(acting))
            .resolve(Chunk.of(acting.dimension(), Coordinates.toSync(R)).path());
    var visible = Files.readAllBytes(ownership);
    if (boundary.equals("direct")) {
      assertTrue(Planner.refreshShared(acting, id, "sandbox", FileDurability.SYSTEM).isPresent());
    } else {
      interruptRefresh(id, boundary);
      Files.move(root.resolve(PlanPaths.directory(acting, id)), root.resolve("removed-plan"));
      Planner.recoverSharedRefresh(acting);
    }
    assertArrayEquals(visible, Files.readAllBytes(ownership));
    var receipt = receipts().getLast();
    assertTrue(receipt.indexOnly());
    assertTrue(receipt.indexAfter().isPresent());
    var repeated = publish();
    var rows = Planner.preflightShared(acting, repeated, 0).rows();
    assertTrue(rows.stream().allMatch(each -> each.before().equals(each.after())));
    var state =
        rows.stream()
            .filter(each -> each.at().equals(clear))
            .findFirst()
            .orElseThrow()
            .before()
            .orElseThrow();
    assertEquals(Optional.of(receipt.id()), state.claims().getFirst().source());
    assertTrue(state.result().owner().isEmpty());
    assertEquals(
        Optional.empty(),
        Planner.refreshShared(acting, repeated, "sandbox", FileDurability.SYSTEM));
    assertEquals(3, receipts().size());
  }

  /// Competing publications block both cancellation and completion before either can mutate data.
  @ParameterizedTest
  @CsvSource({"staged,ordinary", "staged,shared", "prepared,ordinary", "prepared,shared"})
  void refusesCompetingPublicationBeforeRecovery(String boundary, String publication)
      throws IOException {
    interruptRefresh(boundary);
    var path =
        publication.equals("ordinary") ? PlanPaths.pending(acting) : PlanPaths.SHARED_PENDING;
    write(path, "{}");
    var marker = root.resolve(IndexReader.pending(acting));
    var entry = root.resolve(new ReceiptStore(acting).directory()).resolve("r-000000000003");
    var receipt = entry.resolve("receipt.json");
    var before = Files.readAllBytes(receipt);
    var manifest = marker.resolveSibling("manifest.json");
    var ownership = Files.readAllBytes(manifest);
    var staged = marker.resolveSibling("staged");
    List<Path> files;
    try (var listing = Files.list(staged)) {
      files = listing.toList();
    }
    var refusal = assertThrows(IOException.class, () -> Planner.recoverSharedRefresh(acting));
    assertTrue(refusal.getMessage().contains(path));
    assertTrue(refusal.getMessage().contains("ae world settle"));
    assertArrayEquals(before, Files.readAllBytes(receipt));
    assertArrayEquals(ownership, Files.readAllBytes(manifest));
    assertEquals(boundary.equals("prepared"), Files.exists(marker));
    assertTrue(files.stream().allMatch(Files::exists));
    assertEquals("{}", Files.readString(root.resolve(path)));
    Files.delete(root.resolve(path));
    Planner.recoverSharedRefresh(acting);
    assertEquals(boundary.equals("prepared"), receipts().getLast().indexAfter().isPresent());
  }

  /// An informational change must survive settlement without altering the pending identity.
  @ParameterizedTest
  @ValueSource(strings = {"prepared", "indexed"})
  void preservesInformationalVersionAcrossRecovery(String boundary) throws IOException {
    interruptRefresh(boundary);
    var marker = root.resolve(IndexReader.pending(acting));
    var receipt =
        root.resolve(new ReceiptStore(acting).directory()).resolve("r-000000000003/receipt.json");
    var metadata = fields(receipt);
    var label = new JsonString("fixture-release");
    metadata.put("ae_version", label);
    Files.write(receipt, CanonicalJson.write(new JsonObject(metadata)));
    metadata.remove("index");
    metadata.remove("ae_version");
    metadata.put("state", new JsonString("prepared"));
    assertEquals(
        new JsonString(Fingerprint.of(CanonicalJson.write(new JsonObject(metadata))).text()),
        fields(marker).get("prepared"));
    Planner.recoverSharedRefresh(acting);
    assertFalse(Files.exists(marker));
    assertEquals(label, fields(receipt).get("ae_version"));
    assertTrue(receipts().getLast().indexAfter().isPresent());
  }

  /// Interrupt the decision and each publication boundary, then settle without the plan.
  @ParameterizedTest
  @ValueSource(strings = {"staged", "prepared", "chunk", "manifest", "indexed"})
  void recoversAnInterruptedRefresh(String boundary) throws IOException {
    var id = interruptRefresh(boundary);
    var marker = root.resolve(IndexReader.pending(acting));
    var committed = Files.exists(marker);
    assertEquals(!boundary.equals("staged"), committed);
    var staging = marker.resolveSibling("staged");
    if (boundary.equals("indexed")) {
      // Only the retained predecessor is still mandatory after the manifest is installed.
      var before = (JsonString) fields(marker).get("before");
      var retained = staging.resolve(before.value().substring(7));
      var bytes = Files.readAllBytes(retained);
      try (var files = Files.list(staging)) {
        for (var file : files.toList()) Files.delete(file);
      }
      assertThrows(IOException.class, () -> Planner.recoverSharedRefresh(acting));
      assertTrue(Files.exists(marker));
      Files.write(retained, bytes);
    }
    Files.move(root.resolve(PlanPaths.directory(acting, id)), root.resolve("removed-plan"));
    var settlement = WorldSettlement.select(root);
    assertEquals(new Outcome.Done<>(true), settlement.settle("absent.json"));
    assertEquals(new Outcome.Done<>(false), settlement.settle("absent.json"));
    assertFalse(Files.exists(marker));
    try (var files = Files.list(staging)) {
      assertEquals(0, files.count());
    }
    var history = receipts();
    assertEquals(3, history.size());
    var last = history.getLast();
    assertEquals(committed, last.indexAfter().isPresent());
    assertEquals(committed, last.status() instanceof StoredReceipt.Status.Done);
    assertEquals(!committed, last.status() instanceof StoredReceipt.Status.FailedUnanswered);
    var rows = checked(plan()).rows();
    assertEquals(committed, rows.stream().allMatch(row -> row.before().equals(row.after())));
    if (!committed) {
      Files.move(root.resolve("removed-plan"), root.resolve(PlanPaths.directory(acting, id)));
      var retry = publish();
      assertEquals(
          "r-000000000004",
          Planner.refreshShared(acting, retry, "sandbox", FileDurability.SYSTEM)
              .orElseThrow()
              .id());
      assertTrue(checked(plan()).rows().stream().allMatch(row -> row.before().equals(row.after())));
    }
  }

  /// The new head is still staged, so the finding must identify the digest file.
  @Test
  void reportsTheDamagedStagedHeadDuringRefreshRecovery() throws IOException {
    interruptRefresh("prepared");
    var marker = root.resolve(IndexReader.pending(acting));
    var files = ((JsonObject) fields(marker).get("files")).members();
    var print = (JsonString) files.get("heads/r-000000000003.json");
    var staged = marker.resolveSibling("staged").resolve(print.value().substring(7));
    var original = Files.readAllBytes(staged);
    Files.writeString(staged, "{}");
    assertSettlementRefusesWithoutChanges(staged);
    Files.write(staged, original);
    var settled = Engine.settle(WorldLayout.discoverForSettlement(root), "absent.json");
    assertEquals(
        new Outcome.Done<>(List.of("r-000000000001", "r-000000000002", "r-000000000003")), settled);
    assertFalse(Files.exists(marker));
  }

  /// Damage to the decision or the evidence leaves the marker and prior ownership in place.
  @ParameterizedTest
  @ValueSource(strings = {"receipt", "claims", "prepared", "chunk", "manifest", "missing", "prior"})
  void refusesAmbiguousRefreshRecovery(String damage) throws IOException {
    interruptRefresh("prepared");
    var marker = root.resolve(IndexReader.pending(acting));
    var directory = root.resolve(new ReceiptStore(acting).directory()).resolve("r-000000000003");
    var manifest = marker.resolveSibling("manifest.json");
    var record = fields(marker);
    var files = ((JsonObject) record.get("files")).members();
    var chunk = Chunk.of(acting.dimension(), Coordinates.toSync(R)).claimsPath();
    var staged = marker.resolveSibling("staged");
    switch (damage) {
      case "receipt" -> {
        var receipt = directory.resolve("receipt.json");
        var metadata = fields(receipt);
        metadata.put("server", new JsonString("other"));
        Files.write(receipt, CanonicalJson.write(new JsonObject(metadata)));
      }
      case "claims" -> Files.delete(directory.resolve("claims.json"));
      case "prepared" -> {
        record.put("prepared", new JsonString(BUILD));
        Files.write(marker, CanonicalJson.write(new JsonObject(record)));
      }
      case "chunk" ->
          Files.writeString(
              staged.resolve(((JsonString) files.get(chunk)).value().substring(7)), "{}");
      case "manifest" ->
          Files.delete(
              staged.resolve(((JsonString) files.get("manifest.json")).value().substring(7)));
      case "missing" -> {
        record.put("files", new JsonObject(Map.of("manifest.json", files.get("manifest.json"))));
        Files.write(marker, CanonicalJson.write(new JsonObject(record)));
      }
      case "prior" -> Files.writeString(manifest, "{}");
      default -> throw new IllegalArgumentException(damage);
    }
    var pending = Files.readAllBytes(marker);
    var before = Files.readAllBytes(manifest);
    assertThrows(IOException.class, () -> Planner.recoverSharedRefresh(acting));
    assertArrayEquals(pending, Files.readAllBytes(marker));
    assertArrayEquals(before, Files.readAllBytes(manifest));
    assertEquals(
        new JsonString("prepared"), fields(directory.resolve("receipt.json")).get("state"));
  }

  /// The ordinary writer and shared planning handle cannot be used to bypass preflight.
  @Test
  void refreshRequiresExclusiveSharedAccessAndCurrentEvidence() throws IOException {
    installUnchangedDesign();
    var id = publish();
    assertThrows(EngineIoException.class, () -> IndexFiles.lock(acting));
    try (var _ = IndexFiles.planningLock(acting)) {
      assertThrows(
          EngineIoException.class,
          () -> Planner.refreshShared(acting, id, "sandbox", FileDurability.SYSTEM));
    }
    dab("amber", 1, 1, "stone");
    assertThrows(
        ClaimDesign.Refusal.class,
        () -> Planner.refreshShared(acting, id, "sandbox", FileDurability.SYSTEM));
    assertEquals(2, receipts().size());
    write(".ae-world/format.json", "{\"features\":[],\"format\":2,\"world\":\"hall\"}");
    assertThrows(
        EngineIoException.class,
        () -> Planner.refreshShared(acting, id, "sandbox", FileDurability.SYSTEM));
    assertThrows(EngineIoException.class, () -> Planner.recoverSharedRefresh(acting));
  }

  /// Interrupt a real refresh at a named durability boundary.
  private String interruptRefresh(String boundary) throws IOException {
    installUnchangedDesign();
    var id = publish();
    interruptRefresh(id, boundary);
    return id;
  }

  /// Stop after the requested durable file or directory has been forced.
  private void interruptRefresh(String id, String boundary) throws IOException {
    var marker = root.resolve(IndexReader.pending(acting));
    var entry =
        root.resolve(new ReceiptStore(acting).directory())
            .resolve(ReceiptStore.idOf(receipts().size() + 1));
    var chunk =
        marker.resolveSibling(Chunk.of(acting.dimension(), Coordinates.toSync(R)).claimsPath());
    var manifest = marker.resolveSibling("manifest.json");
    var before = Files.readAllBytes(manifest);
    var old = Files.readAllBytes(chunk);
    FileDurability stop =
        (path, channel) -> {
          channel.force(true);
          boolean interrupt =
              switch (boundary) {
                case "staged" -> path.equals(marker.resolveSibling("staged"));
                case "prepared" -> Files.exists(marker);
                case "chunk" ->
                    !Files.exists(chunk) || !Arrays.equals(old, Files.readAllBytes(chunk));
                case "manifest" -> !Arrays.equals(before, Files.readAllBytes(manifest));
                case "indexed" -> path.equals(entry);
                default -> throw new IllegalArgumentException(boundary);
              };
          if (interrupt) throw new IOException("Interrupted at " + boundary);
        };
    assertThrows(EngineIoException.class, () -> Planner.refreshShared(acting, id, "sandbox", stop));
    if (boundary.equals("chunk")) assertArrayEquals(before, Files.readAllBytes(manifest));
  }

  /// Inspect the complete receipt sequence after recovery.
  private List<StoredReceipt> receipts() throws IOException {
    return ((Reading.Accepted<List<StoredReceipt>>) new ReceiptStore(acting).read()).value();
  }

  /// Both visible cells retain their earlier owner, content and original.
  private void installUnchangedDesign() throws IOException {
    installEarlierUnit(new IndexManifest.Role("body", 1, false), EarlierMembers.BOTH);
    header("amber", 0, 0);
    write(
        "amber/dabs.ae",
        "cells amber.b { box = { min = [1,2,1] max = [1,3,1] } block = \"minecraft:stone\" }");
    captureStone();
  }

  /// A later refresh cannot omit the unowned member and the support outside its visible unit.
  @Test
  void refusesARefreshSplitAcrossWriteStagesBeforePublishing() throws IOException {
    installEarlierUnit();
    header("amber", 0, 0);
    write(
        "amber/dabs.ae",
        "cells amber.b { box = { min = [1,1,1] max = [1,2,1] } block = \"minecraft:dirt\" }");
    captureStone();
    var whole = checked(plan());
    assertEquals(List.of(P, R, UPPER, ABOVE), whole.rows().stream().map(row -> row.at()).toList());
    var refusal =
        assertThrows(
            ClaimDesign.Refusal.class,
            () -> planner.publishShared(snapshot, registry, 1, FileDurability.SYSTEM));
    assertTrue(refusal.getMessage().contains("Apply the last built design of amber"));
    assertTrue(refusal.getMessage().contains("split the change"));
    assertFalse(Files.exists(root.resolve(".ae-world/plans")));
    var id = planner.publishShared(snapshot, registry, 2, FileDurability.SYSTEM);
    assertEquals(whole.rows(), Planner.preflightShared(acting, id, 0).rows());
  }

  /// A write to the unowned member still reaches the other assembly's incomplete record.
  @Test
  void refusesStagedForeignLegacyDependenciesOnlyWhenThereAreWrites() throws IOException {
    installEarlierUnit();
    header("amber", 0, 0);
    dab("amber", 1, 2, "stone");
    header("blue", 0, 0);
    dab("blue", 1, 3, "dirt");
    captureStone();
    var blue = OpenedWorld.readAssembly(root, "blue");
    planner = new Planner(blue, BUILD, new ComponentRegistry.Session(), new SnapshotCache());
    var refusal =
        assertThrows(
            ClaimDesign.Refusal.class,
            () -> planner.publishShared(snapshot, registry, 1, FileDurability.SYSTEM));
    assertTrue(refusal.getMessage().contains("Apply amber again before staging this plan"));
    assertFalse(Files.exists(root.resolve(".ae-world/plans")));
    dab("blue", 1, 3, "stone");
    var noWrites = checked(planner.planShared(snapshot, registry, 1));
    assertTrue(noWrites.plan().staging().orElseThrow().stages().isEmpty());
    assertEquals(checked(plan()).rows(), noWrites.rows());
  }

  /// Every position in the captured chunk has the same content.
  private void captureStone() throws IOException {
    capture(PlanData.STONE);
  }

  /// Capture one uniform chunk for a before or after image.
  private void capture(Content content) throws IOException {
    var chunk =
        new SnapshotChunk.Ok(
            new ChunkPos(0, 0), List.of(content), List.of(new SnapshotChunk.Run(0, 4096)));
    var captured =
        new Snapshot(
            "minecraft:overworld", 0, 0, 16, new Snapshot.Area(0, 0, 1, 1), List.of(chunk));
    snapshot = store(StoredKind.SNAPSHOT, captured.toBytes());
  }

  @Test
  void foreignOwnershipIsNeverALocalRelease() throws IOException {
    Files.delete(root.resolve("amber/dabs.ae"));
    installEarlierUnit();
    header("blue", 0, 0);
    dab("blue", 5, 1, "stone");
    var blue = OpenedWorld.readAssembly(root, "blue");
    planner = new Planner(blue, BUILD, new ComponentRegistry.Session(), new SnapshotCache());
    var distant = plan().claims();
    assertFalse(distant.blocked());
    assertEquals(List.of("blue.b"), distant.selected());
    assertTrue(distant.releases().isEmpty());
    dab("blue", 1, 1, "stone");
    var support = plan().claims();
    assertTrue(support.blocked());
    assertEquals("AE4409", support.findings().getFirst().code());
    assertTrue(support.findings().getFirst().message().contains("Apply amber again"));
    assertTrue(support.findings().getFirst().message().contains("blue"));
    dab("blue", 1, 2, "stone");
    var overlap = plan().claims();
    assertTrue(overlap.blocked());
    assertEquals("AE4404", overlap.findings().getFirst().code());
    assertTrue(overlap.findings().getFirst().message().contains("Apply amber again"));
    var issue = overlap.findings().getFirst();
    assertEquals(R, issue.at());
    assertRepeatApply(issue.message());
    SharedFindingExamples.check(
        issue.code(),
        "blue.b reaches " + issue.element() + " at [1, 2, 1] before amber is applied again.");
    var row = overlap.rows().get(1);
    assertEquals(row.before(), row.after());
  }

  private static void assertRepeatApply(String message) {
    for (var part :
        List.of(
            "ae plan --assembly amber --snapshot <hash> --registry <hash>",
            "ae apply <plan> --servers <file> --server <name>",
            "writes no blocks when nothing changed",
            "lose undo for r-000000000001 and earlier changes touching this cell",
            "even if you undo the repeat apply")) {
      assertTrue(message.contains(part), message);
    }
  }

  /// Rehashing a seed cannot replace the preimage in the original request.
  @Test
  void rejectsARewrittenEarlierOriginal() throws IOException {
    Files.delete(root.resolve("amber/dabs.ae"));
    installEarlierUnit();
    var directory = root.resolve(".ae-world/ownership");
    var chunk = Chunk.of(acting.dimension(), Coordinates.toSync(R));
    var file = directory.resolve(chunk.claimsPath());
    var before = Files.readString(file);
    var change = before.replace("minecraft:air", "minecraft:dirt");
    Files.writeString(file, change);
    var manifest = directory.resolve("manifest.json");
    var fields = fields(manifest);
    fields.put("claims", new JsonObject(Map.of(chunk.claimsPath(), fingerprint(file))));
    Files.write(manifest, CanonicalJson.write(new JsonObject(fields)));
    assertTrue(assertThrows(ClaimDesign.Refusal.class, this::plan).getMessage().contains("AE4407"));
  }

  /// A skipped restoration makes the original uncertain only in the affected dimension.
  @Test
  void checksSkippedRestorationByDimension() throws IOException {
    Files.delete(root.resolve("amber/dabs.ae"));
    installEarlierUnit();
    String id = "r-000000000003";
    String plan = "p-0123456789abcdef";
    var entries = root.resolve(".ae-world/history/entries");
    var directory = Files.createDirectory(entries.resolve(id));
    for (String dimension : List.of("test:other", acting.dimension())) {
      var at = Coordinates.toSync(R);
      var request =
          new TransactionRequest(
              plan + ":" + id,
              dimension,
              10,
              Map.of(),
              List.of(List.of(new Cell(at, PlanData.STONE, PlanData.AIR))));
      Files.write(directory.resolve("request.json"), request.toBytes());
      String print = Fingerprint.of(request.toBytes()).text();
      var failure = new Failure(FailureCode.STOPPED, "stopped", List.of(), 0);
      var answer =
          new TransactionState(
              request.key(),
              new TransactionState.Request.Recorded(print),
              1,
              1,
              new Progress.Failed(failure, 4, List.of(at)));
      var metadata = fields(entries.resolve("r-000000000001/receipt.json"));
      metadata.remove("index");
      metadata.remove("supports");
      metadata.remove("rollback_order");
      metadata.put("plan_id", new JsonString(plan));
      metadata.put("receipt_id", new JsonString(id));
      metadata.put("state", new JsonString("failed"));
      metadata.put("request", new JsonString(print));
      metadata.put("result", ((ReadResult.Accepted) CanonicalJson.read(answer.toBytes())).value());
      Files.write(directory.resolve("receipt.json"), CanonicalJson.write(new JsonObject(metadata)));
      if (!dimension.equals(acting.dimension()))
        assertTrue(plan().coverage().footprint().contains(R));
      else
        assertTrue(
            assertThrows(ClaimDesign.Refusal.class, this::plan)
                .getMessage()
                .contains("uncertain original"));
    }
  }

  /// A retired unit's old support must never admit a stale design near that unit alone.
  @Test
  void ignoresAStaleNeighborOfARetiredUnitInTheSameReceipt() throws IOException {
    Files.delete(root.resolve("amber/dabs.ae"));
    installEarlierUnit();
    header("amber", 0, 2);
    installStaleNeighbor();
    var reads = new ArrayList<String>();
    var result = PhysicalReads.observe(reads, this::plan);
    assertEquals(List.of(P, R, UPPER, ABOVE), result.coverage().footprint());
    assertEquals(List.of("amber"), List.copyOf(result.coverage().candidates().keySet()));
    assertEquals(
        List.of("blue/assembly.ae"),
        reads.stream().filter(path -> path.startsWith("blue/")).toList());
    header("blue", 0, 0);
    var refusal = assertThrows(ClaimDesign.Refusal.class, this::plan);
    assertTrue(refusal.getMessage().contains("AE4403 blue"), refusal.getMessage());
  }

  /// Compare every file, including the manifest's metadata outside the hashed identity.
  private static void sameBytes(Planner.SharedPlan first, Planner.SharedPlan second) {
    var before = first.files();
    var after = second.files();
    assertEquals(before.planId(), after.planId());
    assertEquals(before.files().keySet(), after.files().keySet());
    before
        .files()
        .forEach((path, bytes) -> assertArrayEquals(bytes, after.files().get(path), path));
  }

  /// Settlement, replay and the local release all need the earlier unit's evidence.
  @Test
  void sharesHistoryOnlyWithinOneLockedPlan() throws IOException {
    Files.delete(root.resolve("amber/dabs.ae"));
    installEarlierUnit();
    var entries = root.resolve(".ae-world/history/entries");
    var request = entries.resolve("r-000000000001/request.json");
    var expected = new ArrayList<Path>();
    try (var files = Files.walk(root.resolve(".ae-world/ownership"))) {
      expected.addAll(
          files
              .filter(Files::isRegularFile)
              .filter(p -> p.toString().endsWith(".json") || p.toString().endsWith(Chunk.ENDING))
              .toList());
    }
    expected.add(request);
    expected.add(request.resolveSibling("receipt.json"));
    expected.add(entries.resolve("r-000000000002/receipt.json"));
    var reads = new ArrayList<Path>();
    var first = PhysicalHistoryReads.observe(reads, this::plan);
    assertEquals(expected.stream().sorted().toList(), reads.stream().sorted().toList());
    reads.clear();
    var second = PhysicalHistoryReads.observe(reads, this::plan);
    assertEquals(expected.stream().sorted().toList(), reads.stream().sorted().toList());
    sameBytes(first, second);
    assertEquals(first.claims().rows(), second.claims().rows());
    assertEquals(first.coverage().footprint(), second.coverage().footprint());
    var original = Files.readString(request);
    Files.writeString(request, original.replace("minecraft:stone", "minecraft:dirt"));
    var refusal = assertThrows(ClaimDesign.Refusal.class, this::plan);
    assertTrue(refusal.getMessage().contains("AE4407"), refusal.getMessage());
  }

  /// Send one write through the normal receipt and index publishers.
  private String applyDab(String name, int x, ScriptedMod mod) throws IOException {
    selectAssembly(name);
    int chunk = Math.floorDiv(x, 16);
    if (chunk != 0) {
      var air =
          new Snapshot(
              acting.dimension(),
              0,
              0,
              16,
              new Snapshot.Area(chunk, 0, 1, 1),
              List.of(PlanData.air(chunk, 0, 16)));
      snapshot = store(StoredKind.SNAPSHOT, air.toBytes());
    }
    var id = publish();
    var key = id + ":" + ReceiptStore.idOf(receipts().size() + 1);
    mod.on("POST /v1/transactions", writeResult(key, 202, new Progress.Done(3)));
    var result = send(id, FileDurability.SYSTEM);
    assertTrue(result instanceof Outcome.Done<StoredReceipt>, result.toString());
    var receipt = ((Outcome.Done<StoredReceipt>) result).value();
    assertTrue(receipt.indexAfter().isPresent());
    return receipt.id();
  }

  private String applyFar(ScriptedMod mod) throws IOException {
    header("far", 256, 0);
    dab("far", 256, 1, "stone");
    return applyDab("far", 256, mod);
  }

  /// Capture stone at local [1,1,1] and air everywhere else in the chunk.
  private static SnapshotChunk capturedDab(int chunk) {
    return new SnapshotChunk.Ok(
        new ChunkPos(chunk, 0),
        List.of(PlanData.AIR, PlanData.STONE),
        List.of(
            new SnapshotChunk.Run(0, 273),
            new SnapshotChunk.Run(1, 1),
            new SnapshotChunk.Run(0, 4096 - 274)));
  }

  /// Keep the old block and the empty destination visible in the same fixed snapshot.
  private void moveAmber() throws IOException {
    selectAssembly("amber");
    dab("amber", 2, 1, "stone");
    var captured =
        new Snapshot(
            acting.dimension(), 0, 0, 16, new Snapshot.Area(0, 0, 1, 1), List.of(capturedDab(0)));
    snapshot = store(StoredKind.SNAPSHOT, captured.toBytes());
  }

  /// Count every physical read, including duplicates across settlement and compilation.
  private <T> T selectedReads(
      Set<String> selected, ScopedValue.CallableOp<T, IOException> operation) throws IOException {
    var entries = root.resolve(ReceiptStore.directory(acting));
    var ownership = root.resolve(IndexReader.directory(acting));
    var expected = new ArrayList<Path>();
    try (var files = Files.walk(ownership)) {
      expected.addAll(
          files.filter(Files::isRegularFile).filter(file -> !file.endsWith("lock")).toList());
    }
    try (var files = Files.walk(entries)) {
      expected.addAll(
          files
              .filter(Files::isRegularFile)
              .filter(file ->
                  file.endsWith("receipt.json")
                      || selected.contains(file.getParent().getFileName().toString()))
              .toList());
    }
    var reads = new ArrayList<Path>();
    var result = PhysicalHistoryReads.observe(reads, operation);
    assertEquals(
        expected.stream().sorted().toList(),
        reads.stream()
            .filter(file -> file.startsWith(entries) || file.startsWith(ownership))
            .sorted()
            .toList());
    return result;
  }

  private SharedPlanning.Response preview(Planner source) throws IOException {
    return SharedPlanning.preview(source, snapshot, registry, OptionalInt.empty());
  }

  private SharedPlanning.Response publish(Planner source) throws IOException {
    return SharedPlanning.publish(source, snapshot, registry, OptionalInt.empty(), () -> {});
  }

  /// Compare the prospective bytes and proof, then the actual published files and review.
  private void compareHistorySelection(Set<String> selected, boolean fullFirst) throws IOException {
    var full = planner.fullHistoryForTest();
    var expected = full.previewShared(snapshot, registry, OptionalInt.empty());
    var actual =
        selectedReads(
            selected, () -> planner.previewShared(snapshot, registry, OptionalInt.empty()));
    sameBytes(expected, actual);
    assertEquals(expected.claims().rows(), actual.claims().rows());
    assertEquals(expected.claims().findings(), actual.claims().findings());
    assertEquals(expected.files().findings(), actual.files().findings());
    var files = expected.files();
    var proof = CoverageProof.build(PlanFiles.manifest(files.files()), expected.coverage());
    assertArrayEquals(
        proof, CoverageProof.build(PlanFiles.manifest(actual.files().files()), actual.coverage()));
    var review = assertInstanceOf(SharedPlanning.Preview.class, preview(full));
    assertEquals(review, selectedReads(selected, () -> preview(planner)));
    if (fullFirst) {
      var installed = assertInstanceOf(SharedPlanning.Published.class, publish(full));
      assertPublishedBytes(files, proof, installed);
    }
    var published =
        assertInstanceOf(
            SharedPlanning.Published.class, selectedReads(selected, () -> publish(planner)));
    assertEquals(review.planId(), published.plan().planId());
    assertEquals(review.findings(), published.plan().findings());
    assertPublishedBytes(files, proof, published);
    assertEquals(published, publish(full));
    assertEquals(published, selectedReads(selected, () -> publish(planner)));
    assertPublishedBytes(files, proof, published);
  }

  private void assertPublishedBytes(
      PlanFiles.Built files, byte[] proof, SharedPlanning.Published published) throws IOException {
    var directory = root.resolve(published.plan().path());
    for (var file : files.files().entrySet()) {
      assertArrayEquals(file.getValue(), Files.readAllBytes(directory.resolve(file.getKey())));
    }
    assertArrayEquals(proof, Files.readAllBytes(coverage(files.planId())));
  }

  /// A chunk selects evidence, while only the exact footprint admits a design.
  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void readsTheSharedChunkWithoutAdmittingItsOtherDesign(boolean fullFirst) throws IOException {
    try (var mod = new ScriptedMod()) {
      configure(mod);
      var amber = applyDab("amber", 1, mod);
      moveAmber();
      var baseline = plan();
      var fixed = snapshot;
      applyFar(mod);
      selectAssembly("amber");
      snapshot = fixed;
      write("far/dabs.ae", "invalid");
      var inputs = new ArrayList<String>();
      var distant = PhysicalReads.observe(inputs, () -> selectedReads(Set.of(amber), this::plan));
      assertEquals(
          List.of("far/assembly.ae"),
          inputs.stream().filter(path -> path.startsWith("far/")).toList());
      sameBytes(baseline, distant);
      assertEquals(
          Optional.of(ReceiptStore.idOf(1)),
          distant.claims().rows().getFirst().before().orElseThrow().claims().getFirst().source());
      compareHistorySelection(Set.of(amber), fullFirst);
      write(
          "edge/assembly.ae",
          "assembly edge { dimension = \"minecraft:overworld\" "
              + "bounds = { min = [15,1,1] max = [15,1,1] } }");
      dab("edge", 15, 1, "stone");
      var edge = applyDab("edge", 15, mod);
      selectAssembly("amber");
      var neighbor = selectedReads(Set.of(amber, edge), this::plan);
      sameBytes(baseline, neighbor);
      assertEquals(baseline.coverage().footprint(), neighbor.coverage().footprint());
      assertEquals(Set.of("amber"), neighbor.coverage().candidates().keySet());
      assertEquals(baseline.coverage().candidates(), neighbor.coverage().candidates());
      compareHistorySelection(Set.of(amber, edge), fullFirst);
    }
  }

  /// A foreign dependent discovered at x = 16 brings the next chunk into the comparison.
  @Test
  void readsTheNextChunkAfterAdmittingAForeignDependent() throws IOException {
    var base = PlanData.supported();
    var blocks = new TreeMap<>(base.blocks());
    var support = new Registry.Rule(Registry.Direction.WEST, Map.of());
    var traits = new Registry.Traits(false, List.of(support), List.of(), List.of(), false, false);
    blocks.put(
        "minecraft:grass",
        new Registry.Family("minecraft", new Registry.States(Map.of(), Map.of()), traits));
    registry = store(StoredKind.REGISTRY, new Registry(base.game(), base.mods(), blocks).toBytes());
    header("cyan", 17, 0);
    dab("cyan", 17, 1, "stone");
    String cyan;
    try (var mod = new ScriptedMod()) {
      configure(mod);
      cyan = applyDab("cyan", 17, mod);
      applyFar(mod);
    }
    header("blue", 16, 0);
    dab("blue", 16, 1, "grass");
    dab("amber", 15, 1, "stone");
    selectAssembly("amber");
    var captured =
        new Snapshot(
            acting.dimension(),
            0,
            0,
            16,
            new Snapshot.Area(0, 0, 2, 1),
            List.of(PlanData.air(0, 0, 16), capturedDab(1)));
    snapshot = store(StoredKind.SNAPSHOT, captured.toBytes());
    var comparison = selectedReads(Set.of(cyan), this::plan);
    assertEquals(
        List.of(new Position(15, 1, 1), new Position(16, 1, 1)), comparison.coverage().footprint());
    assertEquals(Set.of("amber", "blue", "cyan"), comparison.coverage().candidates().keySet());
    compareHistorySelection(Set.of(cyan), true);
  }

  /// A rollback can affect the snapshot boundary without reaching the comparison's positions.
  @Test
  void leavesADisconnectedApplyAndInverseUnread() throws IOException {
    var amberSnapshot = snapshot;
    try (var mod = new ScriptedMod()) {
      configure(mod);
      applyFar(mod);
      var target = receipts().getFirst();
      mod.on("GET /v1/info", serverInfo())
          .on(
              "POST /v1/transactions",
              writeResult(target.planId() + ":" + ReceiptStore.idOf(2), 202, new Progress.Done(4)));
      assertInstanceOf(RollbackOutcome.RolledBack.class, reverse(acting, FileDurability.SYSTEM));
    }
    selectAssembly("amber");
    snapshot = amberSnapshot;
    compareHistorySelection(Set.of(), false);
  }

  /// The narrowed assembly still has a hidden contribution outside its new bounds.
  @Test
  void selectsAHiddenReleaseWithoutItsFormerNeighborsHeader() throws IOException {
    header("far", 256, 0);
    dab("far", 257, 1, "stone");
    String visible;
    try (var mod = new ScriptedMod()) {
      configure(mod);
      visible = applyDab("far", 257, mod);
    }
    header("blue", 256, 0);
    dab("blue", 257, 1, "dirt");
    write("world.ae", "world hall { format = 2 language = 1 } yields blue { to = [far] }");
    selectAssembly("blue");
    var captured =
        new Snapshot(
            acting.dimension(), 0, 0, 16, new Snapshot.Area(16, 0, 1, 1), List.of(capturedDab(16)));
    snapshot = store(StoredKind.SNAPSHOT, captured.toBytes());
    var hidden = applyOffline();
    Files.delete(root.resolve("far/assembly.ae"));
    Files.delete(root.resolve("far/dabs.ae"));
    Files.delete(root.resolve("far"));
    write("world.ae", "world hall { format = 2 language = 1 }");
    header("blue", 0, 0);
    Files.delete(root.resolve("blue/dabs.ae"));
    selectAssembly("blue");
    var selected = Set.of(visible, hidden.id());
    var deletion = selectedReads(selected, this::plan);
    assertEquals(List.of(new Position(257, 1, 1)), deletion.coverage().footprint());
    assertEquals(List.of("blue.b"), deletion.claims().releases());
    assertTrue(deletion.units().isEmpty());
    compareHistorySelection(selected, true);
  }

  /// Keep the damaged file present with its original size and modification time.
  private static void damageByte(Path file) throws IOException {
    var modified = Files.getLastModifiedTime(file);
    var bytes = Files.readAllBytes(file);
    bytes[0] ^= 1;
    Files.write(file, bytes);
    Files.setLastModifiedTime(file, modified);
  }

  private static void assertHistoryRefusal(SharedPlanning.Response result, Path file) {
    var refusal = assertInstanceOf(SharedPlanning.Refused.class, result);
    assertTrue(refusal.message().contains("AE4407"), refusal.message());
    assertTrue(refusal.message().contains(file.getFileName().toString()), refusal.message());
  }

  /// The disconnected body can be skipped only until a comparison needs its chunk.
  @ParameterizedTest
  @ValueSource(strings = {"request.json", "claims.json"})
  void skipsOnlyDisconnectedBodyBytes(String name) throws IOException {
    var amberSnapshot = snapshot;
    String far;
    try (var mod = new ScriptedMod()) {
      configure(mod);
      far = applyFar(mod);
    }
    var farSnapshot = snapshot;
    selectAssembly("amber");
    snapshot = amberSnapshot;
    var baseline = planner.previewShared(snapshot, registry, OptionalInt.empty());
    var published = assertInstanceOf(SharedPlanning.Published.class, publish(planner));
    var proof = Files.readAllBytes(coverage(published.plan().planId()));
    var file = root.resolve(ReceiptStore.directory(acting)).resolve(far).resolve(name);
    damageByte(file);
    var preview =
        selectedReads(
            Set.of(), () -> planner.previewShared(snapshot, registry, OptionalInt.empty()));
    sameBytes(baseline, preview);
    assertEquals(published, selectedReads(Set.of(), () -> publish(planner)));
    assertArrayEquals(proof, Files.readAllBytes(coverage(published.plan().planId())));
    assertHistoryRefusal(preview(planner.fullHistoryForTest()), file);
    selectAssembly("far");
    snapshot = farSnapshot;
    assertHistoryRefusal(preview(planner), file);
    assertHistoryRefusal(publish(planner), file);
    assertFalse(Files.exists(root.resolve(SharedPublication.PENDING)));
  }

  /// Inventory checks still cover the whole world, including a distant head and its files.
  @ParameterizedTest
  @ValueSource(strings = {"missing request", "receipt", "head", "chunk", "companion"})
  void refusesDistantInventoryDamageOnRenewal(String damage) throws IOException {
    var amberSnapshot = snapshot;
    String far;
    try (var mod = new ScriptedMod()) {
      configure(mod);
      far = applyFar(mod);
    }
    selectAssembly("amber");
    snapshot = amberSnapshot;
    var id = publish();
    var proof = Files.readAllBytes(coverage(id));
    var entry = root.resolve(ReceiptStore.directory(acting)).resolve(far);
    var ownership = root.resolve(IndexReader.directory(acting));
    var chunk = Chunk.of(acting.dimension(), Coordinates.toSync(new Position(256, 1, 1)));
    var file =
        switch (damage) {
          case "missing request" -> entry.resolve("request.json");
          case "receipt" -> entry.resolve("receipt.json");
          case "head" -> ownership.resolve("heads/" + far + ".json");
          case "chunk" -> ownership.resolve(chunk.path());
          case "companion" -> ownership.resolve(chunk.claimsPath());
          default -> throw new IllegalArgumentException(damage);
        };
    if (damage.equals("missing request")) Files.delete(file);
    else damageByte(file);
    assertInstanceOf(SharedPlanning.Refused.class, preview(planner));
    assertInstanceOf(SharedPlanning.Refused.class, publish(planner));
    assertArrayEquals(proof, Files.readAllBytes(coverage(id)));
    assertFalse(Files.exists(root.resolve(SharedPublication.PENDING)));
  }

  /// Head projection and claim replay both need the checked receipt's companion.
  @Test
  void sharesTheAppliedClaimFileWithHeadVerification() throws IOException {
    captureStone();
    var receipt = applyOffline();
    var claims =
        root.resolve(new ReceiptStore(acting).directory())
            .resolve(receipt.id())
            .resolve("claims.json");
    var reads = new ArrayList<Path>();
    PhysicalHistoryReads.observe(reads, this::plan);
    assertEquals(List.of(claims), reads.stream().filter(claims::equals).toList());
  }

  /// Removing the middle of a column leaves its unplanned top floating. Placement needs the
  /// original request to prove that the top still belongs to the design.
  @Test
  void sharesTheEarlierRequestWithFloatingOwnershipChecks() throws IOException {
    installEarlierUnit(new IndexManifest.Role("body", 1, false), EarlierMembers.BOTH);
    header("amber", 0, 0);
    dab("amber", 1, 2, "air");
    var runs = new ArrayList<SnapshotChunk.Run>();
    for (int y = 0; y < 4; y++) {
      runs.add(new SnapshotChunk.Run(0, y == 0 ? 17 : 255));
      runs.add(new SnapshotChunk.Run(1, 1));
    }
    runs.add(new SnapshotChunk.Run(0, 4096 - 3 * 256 - 18));
    var chunk =
        new SnapshotChunk.Ok(new ChunkPos(0, 0), List.of(PlanData.AIR, PlanData.STONE), runs);
    var captured =
        new Snapshot(acting.dimension(), 10, 0, 16, new Snapshot.Area(0, 0, 1, 1), List.of(chunk));
    snapshot = store(StoredKind.SNAPSHOT, captured.toBytes());
    var request = root.resolve(".ae-world/history/entries/r-000000000001/request.json");
    var reads = new ArrayList<Path>();
    var comparison = PhysicalHistoryReads.observe(reads, this::plan);
    assertEquals(List.of(request), reads.stream().filter(request::equals).toList());
    assertEquals(Set.of(Coordinates.toSync(UPPER)), checked(comparison).plan().floating());
  }

  /// A move into the footprint must still be detected after repeated negative checks.
  @Test
  void distantAssembliesCostExactlyOneHeaderReadEach() throws IOException {
    var before = plan();
    var headers = new ArrayList<String>();
    for (int i = 0; i < 24; i++) {
      int x = 256 + i * 16;
      String name = "far_" + i;
      header(name, x, 0);
      dab(name, x, 1, "stone");
      write(name + "/data/input.txt", "data");
      headers.add(name + "/assembly.ae");
    }
    var nested = List.of("far_0/data/world.ae", "far_0/sub/world.ae");
    for (String block : List.of("stone", "grass")) {
      dab("far_0", 256, 1, block);
      write(nested.getFirst(), "data for " + block);
      write(
          nested.getLast(),
          "cells far_0.other { box = { min = [257,1,1] max = [257,1,1] } "
              + "block = \"minecraft:"
              + block
              + "\" }");
      var reads = new ArrayList<String>();
      var after = PhysicalReads.observe(reads, this::plan);
      var distant = reads.stream().filter(path -> path.startsWith("far_")).sorted().toList();
      assertEquals(
          headers.stream().sorted().toList(),
          distant.stream().filter(path -> path.endsWith("/assembly.ae")).toList());
      assertEquals(
          nested, distant.stream().filter(path -> !path.endsWith("/assembly.ae")).toList());
      assertEquals(1, reads.stream().filter("amber/assembly.ae"::equals).count());
      assertEquals(1, reads.stream().filter("world.ae"::equals).count());
      assertEquals(List.of("amber"), List.copyOf(after.coverage().candidates().keySet()));
      assertEquals(List.of(P), after.coverage().footprint());
      sameBytes(before, after);
    }
    for (String path : nested) {
      var ordinary = Files.readString(root.resolve(path));
      write(path, "world other { format = 2 language = 1 }");
      assertEquals(path, assertThrows(WorldView.Invalid.class, this::plan).path());
      write(path, ordinary);
    }
    header("far_0", 0, 0);
    write(
        nested.getLast(),
        "cells far_0.other { box = { min = [2,1,1] max = [2,1,1] } "
            + "block = \"minecraft:stone\" }");
    dab("far_0", 1, 1, "stone");
    assertTrue(plan().coverage().candidates().containsKey("far_0"));
    assertFalse(Files.exists(root.resolve(".ae-world/plans")));
  }

  /// Use the exact hashed manifest from the locked comparison.
  private static byte[] sharedManifest(Planner.SharedPlan comparison) {
    return comparison.files().files().get("manifest.json");
  }

  /// Recheck from disk without a planner or a component session.
  private void verify(byte[] manifest) throws IOException {
    var views = OpenedWorld.readAll(root);
    Planner.verifyCoverage(views.getFirst(), manifest, Set.of(P), views);
  }

  /// Remove one selected file at a time so each refusal identifies its own lookup.
  private void checkMissingStoredInputs(byte[] manifest) throws IOException {
    var snapshotName = snapshot.digits() + ".json";
    var snapshotPath = ".ae-world/snapshots/" + snapshotName;
    var registryPath = ".ae-world/registry/" + registry.digits() + ".json";
    for (var path : List.of(snapshotPath, registryPath)) {
      var file = root.resolve(path);
      var bytes = Files.readAllBytes(file);
      Files.delete(file);
      var refusal = assertThrows(ClaimDesign.Refusal.class, () -> verify(manifest));
      var message = refusal.getMessage();
      assertTrue(message.startsWith("AE4407 amber "), message);
      assertTrue(message.contains(path), message);
      if (path.equals(snapshotPath)) {
        assertTrue(message.contains(".ae-world/manifests/" + snapshotName), message);
      }
      Files.write(file, bytes);
      verify(manifest);
    }
  }

  /// Only a fresh comparison can renew evidence for an unchanged plan ID.
  @Test
  void checksEveryCandidateAndIgnoresDistantEdits() throws IOException {
    header("blue", 0, 0);
    dab("blue", 2, 1, "stone");
    var first = plan();
    var manifest = sharedManifest(first);
    var local = first.local().files().files().get("manifest.json");
    assertThrows(ClaimDesign.Refusal.class, () -> CoverageProof.build(local, first.coverage()));
    var proof = CoverageProof.build(manifest, first.coverage());
    var fields = (JsonObject) ((ReadResult.Accepted) CanonicalJson.read(manifest)).value();
    var id = ((JsonString) fields.members().get("plan_id")).value();
    var path = root.resolve(".ae-world/plans/" + id + ".coverage.json");
    Files.createDirectories(path.getParent());
    Files.write(path, proof);
    verify(manifest);
    checkMissingStoredInputs(manifest);
    header("far", 256, 0);
    dab("far", 256, 1, "grass");
    verify(manifest);
    var distant = plan();
    sameBytes(first, distant);
    assertArrayEquals(proof, CoverageProof.build(sharedManifest(distant), distant.coverage()));
    var design = root.resolve("blue/dabs.ae");
    var time = Files.getLastModifiedTime(design);
    dab("blue", 2, 1, "grass");
    Files.setLastModifiedTime(design, time);
    var changed = assertThrows(ClaimDesign.Refusal.class, () -> verify(manifest));
    assertTrue(changed.getMessage().contains("blue"));
    var next = plan();
    sameBytes(first, next);
    assertArrayEquals(manifest, sharedManifest(next));
    var renewed = CoverageProof.build(manifest, next.coverage());
    assertFalse(Arrays.equals(proof, renewed));
    Files.write(path, renewed);
    verify(manifest);
    var reserved = Files.createDirectories(root.resolve("blue/data/solved/unused"));
    assertThrows(ClaimDesign.Refusal.class, () -> verify(manifest));
    Files.delete(reserved);
    verify(manifest);
    var views = OpenedWorld.readAll(root);
    var directory = root.resolve("blue");
    Files.move(directory, root.resolve("moved"));
    var failure =
        assertThrows(
            ClaimDesign.Refusal.class,
            () -> Planner.verifyCoverage(views.getFirst(), manifest, Set.of(P), views));
    assertTrue(failure.getMessage().contains("AE4407 blue blue/"), failure.getMessage());
    Files.move(root.resolve("moved"), directory);
    write(".ae-world/bindings/blue.json", "{}");
    assertThrows(ClaimDesign.Refusal.class, () -> verify(manifest));
    var bound = plan();
    assertFalse(Arrays.equals(renewed, CoverageProof.build(manifest, bound.coverage())));
    header("blue", 256, 0);
    assertThrows(ClaimDesign.Refusal.class, () -> verify(manifest));
    var removed = plan();
    header("far", 0, 0);
    dab("far", 2, 1, "stone");
    Files.write(path, CoverageProof.build(manifest, removed.coverage()));
    assertThrows(ClaimDesign.Refusal.class, () -> verify(manifest));
  }

  /// An edit with the same size and timestamp still changes coverage evidence.
  @Test
  void retainsAnEmptyCandidateAndRenewedInputsOutsidePlanIdentity() throws IOException {
    header("blue", 0, 0);
    dab("blue", 2, 1, "stone");
    write("blue/data/input.bin", "first");
    write("blue/data/example.aekit", "unused");
    var first = plan();
    var evidence = first.coverage().candidates().get("blue");
    assertEquals(List.of(P), first.coverage().footprint());
    var inputs = evidence.files();
    for (String path :
        List.of(
            "world.ae",
            "blue/assembly.ae",
            "blue/dabs.ae",
            "blue/data/input.bin",
            "blue/data/example.aekit")) {
      var digest = StoreReader.digest(Files.readAllBytes(root.resolve(path)));
      assertTrue(
          inputs.stream()
              .anyMatch(
                  input -> input.path().equals(path) && input.digest().equals(Optional.of(digest))),
          path);
    }
    assertTrue(inputs.contains(new EditorResult.Input("lock", "world.lock", Optional.empty())));
    assertTrue(
        inputs.contains(
            new EditorResult.Input("data", ".ae-world/bindings/blue.json", Optional.empty())));
    assertTrue(
        inputs.stream()
            .anyMatch(input ->
                input.kind().equals("snapshot")
                    && input.digest().equals(Optional.of(snapshot.digits()))));
    assertTrue(
        inputs.stream()
            .anyMatch(input ->
                input.kind().equals("registry")
                    && input.digest().equals(Optional.of(registry.digits()))));
    var path = root.resolve("blue/dabs.ae");
    var time = Files.getLastModifiedTime(path);
    dab("blue", 2, 1, "grass");
    Files.setLastModifiedTime(path, time);
    var next = plan();
    sameBytes(first, next);
    var manifest = first.files().files().get("manifest.json");
    assertFalse(
        Arrays.equals(
            CoverageProof.build(manifest, first.coverage()),
            CoverageProof.build(manifest, next.coverage())));
    assertNotEquals(evidence, next.coverage().candidates().get("blue"));
    write(".ae-world/bindings/blue.json", "{}");
    assertNotEquals(next.coverage().candidates(), plan().coverage().candidates());
  }

  /// A second candidate touches the newly reached position alone.
  @Test
  void closesOverADependentOutsideTheActingDesign() throws IOException {
    header("blue", 0, 2);
    dab("blue", 1, 2, "grass");
    header("cyan", 0, 3);
    dab("cyan", 1, 3, "stone");
    var coverage = plan().coverage();
    assertEquals(List.of(P, R), coverage.footprint());
    assertEquals(List.of("amber", "blue", "cyan"), List.copyOf(coverage.candidates().keySet()));
  }

  /// Supply the fixture's registered kinds to the shared world.
  private void installFixtureComponent(Path fixture, String name) throws IOException {
    Files.copy(fixture.resolve("ae.lock"), root.resolve("world.lock"));
    var components = Files.createDirectory(root.resolve(".ae-world/components"));
    try (var files = Files.list(fixture.resolve(".ae/components"))) {
      for (var file : files.toList()) Files.copy(file, components.resolve(file.getFileName()));
    }
    write("world.ae", "world hall { format = 2 language = 1 uses = [\"" + name + "\"] }");
  }

  /// Install a fixture whose saved result lacks a current binding.
  private void installStaleNeighbor() throws IOException {
    var fixture =
        Path.of(
            System.getProperty("assembly.fixtureRoot"), "plan", "planned-solved-over-file", "site");
    installFixtureComponent(fixture, "fixture.looks");
    header("blue", 256, 0);
    write(
        "blue/pane.ae",
        Files.readString(fixture.resolve("pane.ae")).replace("pane front", "pane blue.front"));
    write("blue/data/pane.txt", "sample");
    Files.createDirectory(root.resolve("blue/data/solved"));
    Files.copy(
        fixture.resolve("data/solved/front.solved"), root.resolve("blue/data/solved/front.solved"));
  }

  /// The fixture lowerer waits for a saved member. The planner must never supply a solve.
  @Test
  void refusesMissingAndStaleSolutionsOnlyForAdmittedCandidates() throws IOException {
    installStaleNeighbor();
    assertEquals(List.of("amber"), List.copyOf(plan().coverage().candidates().keySet()));
    header("blue", 0, 0);
    var stale = assertThrows(ClaimDesign.Refusal.class, this::plan);
    assertTrue(stale.getMessage().contains("AE4403 blue"), stale.getMessage());
    Files.delete(root.resolve("blue/data/solved/front.solved"));
    var missing = assertThrows(ClaimDesign.Refusal.class, this::plan);
    assertTrue(missing.getMessage().contains("AE4403 blue"), missing.getMessage());
    // A named file in the reserved directory fails during binding, before lowering.
    var design = Files.readString(root.resolve("blue/pane.ae"));
    write("blue/pane.ae", design.replace("pane.txt", "solved/missing.txt"));
    var reported =
        assertInstanceOf(
            SharedPlanning.Refused.class,
            SharedPlanning.preview(planner, snapshot, registry, OptionalInt.empty()));
    assertTrue(reported.message().contains("AE4403 blue"), reported.message());
    assertTrue(reported.findings().stream().anyMatch(f -> f.code() == Code.DATA_FILE));
  }

  /// The comparison can run only in a settled world and has no publication authority.
  @Test
  void holdsTheWorldLockAndRefusesPendingWorkAndPublication()
      throws IOException, InterruptedException {
    var lock = root.resolve(".ae-world/ownership/lock");
    try (var _ = IndexFiles.planningLock(acting)) {
      assertThrows(EngineIoException.class, this::plan);
      assertTrue(LockHolder.exclusivelyHeld(lock));
    }
    assertFalse(LockHolder.held(lock));
    assertThrows(EngineIoException.class, () -> IndexFiles.lock(acting));
    assertThrows(EngineIoException.class, () -> planner.plan(snapshot, registry));
    write(".ae-world/ownership/pending.json", "{}");
    var pending = assertThrows(ClaimDesign.Refusal.class, this::plan);
    assertTrue(pending.getMessage().contains("settle"));
    assertFalse(Files.exists(root.resolve(".ae-world/plans")));
  }
}
