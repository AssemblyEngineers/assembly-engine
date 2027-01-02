package org.assemblyengine.engine.plan.cells;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.SharedFindingExamples;
import org.assemblyengine.engine.apply.DriftJudge;
import org.assemblyengine.engine.command.ComponentsRemoved;
import org.assemblyengine.engine.command.DiffOutcome;
import org.assemblyengine.engine.command.DigestPrefix;
import org.assemblyengine.engine.command.DriftAccepted;
import org.assemblyengine.engine.conversion.evidence.HistoryReads;
import org.assemblyengine.engine.conversion.evidence.PhysicalHistoryReads;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.distribution.ComponentRemover;
import org.assemblyengine.engine.history.PendingOperation;
import org.assemblyengine.engine.index.Chunk;
import org.assemblyengine.engine.index.ChunkFile;
import org.assemblyengine.engine.index.IndexAcceptance;
import org.assemblyengine.engine.index.IndexFiles;
import org.assemblyengine.engine.index.IndexManifest;
import org.assemblyengine.engine.index.IndexReader;
import org.assemblyengine.engine.index.IndexRecord;
import org.assemblyengine.engine.index.IndexView;
import org.assemblyengine.engine.language.OpenedWorld;
import org.assemblyengine.engine.language.SiteDirectory;
import org.assemblyengine.engine.plan.PlanData;
import org.assemblyengine.engine.plan.cells.ClaimEvidence.ChunkRow;
import org.assemblyengine.engine.plan.cells.ClaimEvidence.Contribution;
import org.assemblyengine.engine.plan.cells.ClaimEvidence.HistoryRow;
import org.assemblyengine.engine.plan.cells.ClaimEvidence.PlanRow;
import org.assemblyengine.engine.plan.cells.ClaimEvidence.Result;
import org.assemblyengine.engine.plan.cells.ClaimEvidence.State;
import org.assemblyengine.engine.plan.compose.Composition.Setter;
import org.assemblyengine.engine.plan.compose.Lowered.Standing;
import org.assemblyengine.engine.plan.compose.PlanCell.Owner;
import org.assemblyengine.engine.plan.compose.PlanCell.Role;
import org.assemblyengine.engine.reader.Reading;
import org.assemblyengine.engine.receipt.ReceiptStore;
import org.assemblyengine.engine.receipt.StoredReceipt;
import org.assemblyengine.engine.registry.CarriedLibrary;
import org.assemblyengine.engine.registry.SiteLock;
import org.assemblyengine.engine.store.FileDurability;
import org.assemblyengine.engine.store.StoreLocks;
import org.assemblyengine.engine.store.StoreReader;
import org.assemblyengine.engine.store.StoredKind;
import org.assemblyengine.engine.world.IndexDrift;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.sync.protocol.Cell;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Failure;
import org.assemblyengine.sync.protocol.FailureCode;
import org.assemblyengine.sync.protocol.Progress;
import org.assemblyengine.sync.protocol.Snapshot;
import org.assemblyengine.sync.protocol.TransactionRequest;
import org.assemblyengine.sync.protocol.TransactionState;
import org.assemblyengine.world.Coordinates;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Exercise the locked reader with canonical files, including changes that never send a request.
class ClaimHistoryTest {
  private static final String FIRST = "r-000000000001";
  private static final String SECOND = "r-000000000002";
  private static final String THIRD = "r-000000000003";
  private static final String FOURTH = "r-000000000004";
  private static final String DIMENSION = "minecraft:overworld";
  private static final Position P = new Position(1, 1, 1);
  private static final Chunk CHUNK = new Chunk(DIMENSION, 0, 0);
  private static final Role BODY = new Role("test:body", "body", false);
  private static final Map<String, Role> ROLES = Map.of(BODY.name(), BODY);
  private static final ClaimFiles.Identity IDENTITY =
      new ClaimFiles.Identity("hall", DIMENSION, List.of("shared_claims"));
  private static final JsonArray FEATURES = new JsonArray(List.of(new JsonString("shared_claims")));
  @TempDir Path root;
  private OpenedWorld world;
  private Path ownership;
  private List<IndexAcceptance> acceptances = List.of();
  private Path entries;
  private State visible;
  private State hidden;
  private Map<String, Role> declarations = ROLES;
  private Map<String, Integer> elements = Map.of("gone.b", 1, "amber.a", 2);

  /// The first owner's design is gone. The second assembly contributes a hidden ownerless clear.
  @BeforeEach
  void setup() throws IOException {
    Files.writeString(root.resolve("world.ae"), "world hall { format = 2 language = 1 }");
    var assembly = Files.createDirectories(root.resolve("amber"));
    Files.writeString(
        assembly.resolve("assembly.ae"),
        "assembly amber { dimension = \"minecraft:overworld\" bounds = { min = [0,0,0] max = [15,15,15] } }");
    var store = Files.createDirectories(root.resolve(".ae-world"));
    Files.writeString(
        store.resolve("format.json"),
        "{\"features\":[\"shared_claims\"],\"format\":2,\"world\":\"hall\"}");
    world = OpenedWorld.readAssembly(root, "amber");
    ownership = Files.createDirectories(store.resolve("ownership"));
    entries = Files.createDirectories(store.resolve("history/entries"));
    var owner = new Owner("gone.b", BODY);
    var setter =
        new Setter(owner.element(), PlanData.STONE, Optional.of(owner), Standing.STRUCTURE);
    var body =
        new Contribution(setter, List.of(P), List.of(), Optional.of(FIRST), Optional.empty());
    var clear = new Setter("amber.a", PlanData.AIR, Optional.empty(), Standing.AIR);
    var air = new Contribution(clear, List.of(P), List.of(), Optional.of(SECOND), Optional.empty());
    var result = new Result(PlanData.STONE, Optional.of(owner), List.of());
    visible = new State(PlanData.STONE, List.of(body), result, Optional.empty(), Optional.empty());
    hidden =
        new State(PlanData.STONE, List.of(air, body), result, Optional.empty(), Optional.empty());
    receipt(FIRST, "gone", "done", new HistoryRow(P, Optional.empty(), Optional.of(visible)));
    receipt(SECOND, "amber", "done", new HistoryRow(P, Optional.of(visible), Optional.of(hidden)));
    install(SECOND, hidden, List.of(IndexRecord.live(Coordinates.toSync(P), 1, 1, 1)));
  }

  /// Keep the metadata and companion independent so tests can corrupt one without the other.
  private void receipt(String id, String assembly, String status, HistoryRow row)
      throws IOException {
    var directory = Files.createDirectories(entries.resolve(id));
    var claims = ClaimFiles.writeReceipt(IDENTITY, assembly, declarations, List.of(row));
    Files.write(directory.resolve("claims.json"), claims);
    var fields = new TreeMap<String, JsonValue>();
    fields.put("format", new JsonInteger(2));
    fields.put("world", new JsonString("hall"));
    fields.put("assembly", new JsonString(assembly));
    fields.put("features", FEATURES);
    fields.put("claims", new JsonString(Fingerprint.of(claims).text()));
    fields.put("dimension", new JsonString(DIMENSION));
    fields.put("kind", new JsonString("apply"));
    fields.put("plan_id", new JsonString("p-0123456789abcdef"));
    fields.put("receipt_id", new JsonString(id));
    fields.put("server", new JsonString("sandbox"));
    fields.put("state", new JsonString(status));
    if (row.changesOwnership()
        && row.after().flatMap(state -> state.result().owner()).isPresent()) {
      fields.put(
          "confirm_chunks",
          new JsonArray(
              List.of(
                  new JsonArray(
                      List.of(new JsonInteger(CHUNK.cx()), new JsonInteger(CHUNK.cz()))))));
    }
    if (status.equals("done"))
      fields.put(
          "index", new JsonObject(Map.of("after", new JsonString(Fingerprint.of(claims).text()))));
    Files.write(directory.resolve("receipt.json"), CanonicalJson.write(new JsonObject(fields)));
  }

  /// A confirmation cannot disappear or appear on a hidden change in the earlier chain.
  @Test
  void rejectsIncorrectOfflineConfirmationChunks() throws IOException {
    var first = entries.resolve(FIRST).resolve("receipt.json");
    var second = entries.resolve(SECOND).resolve("receipt.json");
    var original = Files.readAllBytes(first);
    var visibleReceipt = fields(original);
    var chunks = visibleReceipt.remove("confirm_chunks");
    Files.write(first, CanonicalJson.write(new JsonObject(visibleReceipt)));
    assertThrows(ClaimDesign.Refusal.class, this::read);
    Files.write(first, original);
    var hiddenReceipt = fields(Files.readAllBytes(second));
    hiddenReceipt.put("confirm_chunks", chunks);
    Files.write(second, CanonicalJson.write(new JsonObject(hiddenReceipt)));
    assertThrows(ClaimDesign.Refusal.class, this::read);
  }

  /// Bind the exact ownership bytes to the latest receipt, including when no numerical file exists.
  private void install(String latest, State state, List<IndexRecord> records) throws IOException {
    install(latest, List.of(new ChunkRow(P, state)), records);
  }

  /// Bind all claim rows to the same manifest as the numerical records.
  private void install(String latest, List<ChunkRow> rows, List<IndexRecord> records)
      throws IOException {
    var file = ownership.resolve(CHUNK.path());
    Files.createDirectories(file.getParent());
    var files = new TreeMap<String, String>();
    if (records.isEmpty()) Files.deleteIfExists(file);
    else {
      var bytes = ChunkFile.write(records);
      Files.write(file, bytes);
      files.put(CHUNK.path(), Fingerprint.of(bytes).text());
    }
    var roles = new TreeMap<String, IndexManifest.Role>();
    roles.put(
        BODY.name(),
        new IndexManifest.Role(declarations.get(BODY.name()).spatialClass(), 1, false));
    declarations.forEach((name, role) -> {
      if (!name.equals(BODY.name())) {
        roles.put(name, new IndexManifest.Role(role.spatialClass(), roles.size() + 1, false));
      }
    });
    var manifest =
        new IndexManifest(
            new TreeMap<>(elements), roles, elements.size() + 1, roles.size() + 1, files, latest);
    var companions = new TreeMap<String, String>();
    var grouped = new TreeMap<String, List<ChunkRow>>();
    for (var row : rows) {
      var path = Chunk.of(DIMENSION, Coordinates.toSync(row.at())).claimsPath();
      grouped.computeIfAbsent(path, _ -> new ArrayList<>()).add(row);
    }
    for (var entry : grouped.entrySet()) {
      var claims = ClaimFiles.writeChunk(IDENTITY, declarations, entry.getValue());
      var companion = ownership.resolve(entry.getKey());
      Files.createDirectories(companion.getParent());
      Files.write(companion, claims);
      companions.put(entry.getKey(), Fingerprint.of(claims).text());
    }
    var shared =
        new IndexManifest(
            manifest.elements(),
            roles,
            manifest.nextElement(),
            manifest.nextRole(),
            files,
            manifest.writtenBy(),
            Optional.of(companions));
    var bytes = HistoryFixtures.headed(world, shared, acceptances).bytes(world);
    Files.write(ownership.resolve("manifest.json"), bytes);
    var receipt = entries.resolve(latest).resolve("receipt.json");
    var metadata = fields(Files.readAllBytes(receipt));
    metadata.put(
        "index", new JsonObject(Map.of("after", new JsonString(Fingerprint.of(bytes).text()))));
    Files.write(receipt, CanonicalJson.write(new JsonObject(metadata)));
  }

  private static Map<String, JsonValue> fields(byte[] bytes) {
    var value = ((ReadResult.Accepted) CanonicalJson.read(bytes)).value();
    return new TreeMap<>(((JsonObject) value).members());
  }

  /// Read the same metadata and numerical index that the planner supplies to the claim reader.
  private Map<Position, State> read() throws IOException {
    try (var _ = IndexFiles.planningLock(world)) {
      return readLocked();
    }
  }

  /// The caller holds the world lock throughout the receipt, index and companion checks.
  private Map<Position, State> readLocked() throws IOException {
    return verify("").current();
  }

  /// Capture checked inputs before exercising the replay boundary. Count only reads within replay,
  /// after the fixture has supplied the accepted metadata, heads and request outlines.
  private IndexReader.Inventory inventory() throws IOException {
    return ((Reading.Accepted<IndexReader.Inventory>) IndexReader.inventory(world)).value();
  }

  /// Supply the sparse bodies in receipt order, preserving the boundary of the full history.
  private Map<Position, State> selected(
      IndexReader.Inventory inventory, List<HistoryHead> heads, Set<Chunk> seeds)
      throws IOException {
    var index = inventory.index();
    var receipts = inventory.receipts();
    var selection = HistorySelection.select(heads, receipts, index.acceptances(), seeds, Set.of());
    var bodies = receipts.stream().filter(r -> selection.ids().contains(r.id())).toList();
    int earlier =
        (int)
            receipts.stream()
                .takeWhile(r -> r.claimEntry().orElseThrow().fingerprint().isEmpty())
                .count();
    return ClaimHistory.readSelected(world, index, bodies, heads, selection, earlier);
  }

  /// Replay the history reached from the fixture's primary chunk under the world lock.
  private Map<Position, State> selected() throws IOException {
    try (var _ = IndexFiles.planningLock(world)) {
      var inventory = inventory();
      var heads = HistoryInventory.project(world, inventory.index(), inventory.receipts()).heads();
      return selected(inventory, heads, Set.of(CHUNK));
    }
  }

  /// An ownerless clear has only a companion. Its request and claims can stay unread, but the
  /// companion still belongs to the checked inventory.
  @Test
  void readsOnlyConnectedBodiesAndChecksEveryCompanion() throws IOException {
    var at = new Position(256, 1, 1);
    var far = Chunk.of(DIMENSION, Coordinates.toSync(at));
    var state = installDistantClear(at);
    assertEquals(Map.of(P, hidden, at, state), read());
    try (var _ = IndexFiles.planningLock(world);
        var _ = StoreLocks.sharedPlan(world)) {
      var inventory = inventory();
      var heads = HistoryInventory.project(world, inventory.index(), inventory.receipts()).heads();
      var reads = new ArrayList<Path>();
      var request = entries.resolve(THIRD).resolve("request.json");
      var claims = entries.resolve(THIRD).resolve("claims.json");
      var original = Files.readAllBytes(request);
      Files.writeString(request, "damaged");
      Files.writeString(claims, "damaged");
      assertEquals(
          Map.of(P, hidden),
          PhysicalHistoryReads.observe(
              reads,
              () -> HistoryReads.planning(world, () -> selected(inventory, heads, Set.of(CHUNK)))));
      assertFalse(reads.contains(request));
      assertFalse(reads.contains(claims));
      assertTrue(reads.contains(ownership.resolve(far.claimsPath())));
      for (var id : List.of(FIRST, SECOND)) {
        var file = entries.resolve(id).resolve("claims.json");
        assertEquals(1, reads.stream().filter(file::equals).count());
      }
      var damaged =
          assertThrows(ClaimDesign.Refusal.class, () -> selected(inventory, heads, Set.of(far)));
      assertTrue(damaged.getMessage().contains(THIRD + "/request.json"));
      Files.write(request, original);
      var damagedClaims =
          assertThrows(ClaimDesign.Refusal.class, () -> selected(inventory, heads, Set.of(far)));
      assertTrue(damagedClaims.getMessage().contains(THIRD + "/claims.json"));
      Files.writeString(ownership.resolve(far.claimsPath()), "damaged");
      assertThrows(ClaimDesign.Refusal.class, () -> selected(inventory, heads, Set.of(CHUNK)));
    }
  }

  /// Add a separate request with a companion and no numerical span.
  private State installDistantClear(Position at) throws IOException {
    var clear = new Setter("blue.c", PlanData.AIR, Optional.empty(), Standing.AIR);
    var claim =
        new Contribution(clear, List.of(at), List.of(), Optional.of(THIRD), Optional.empty());
    var state =
        new State(
            PlanData.STONE,
            List.of(claim),
            new Result(PlanData.AIR, Optional.empty(), List.of()),
            Optional.empty(),
            Optional.empty());
    receipt(THIRD, "blue", "done", new HistoryRow(at, Optional.empty(), Optional.of(state)));
    sent(THIRD, List.of(List.of(new Cell(Coordinates.toSync(at), PlanData.STONE, PlanData.AIR))));
    install(
        THIRD,
        List.of(new ChunkRow(P, hidden), new ChunkRow(at, state)),
        List.of(IndexRecord.live(Coordinates.toSync(P), 1, 1, 1)));
    return state;
  }

  @Test
  void expandsCheckedHistoryWithoutReopeningBodiesOrCompanions() throws IOException {
    var at = new Position(256, 1, 1);
    var far = Chunk.of(DIMENSION, Coordinates.toSync(at));
    var state = installDistantClear(at);
    var reads = new ArrayList<Path>();
    var request = entries.resolve(THIRD).resolve("request.json");
    var claims = entries.resolve(THIRD).resolve("claims.json");
    try (var _ = IndexFiles.planningLock(world);
        var _ = StoreLocks.sharedPlan(world)) {
      PhysicalHistoryReads.observe(
          reads,
          () ->
              HistoryReads.planning(
                  world,
                  () -> {
                    var history = PlanningHistory.open(world);
                    var first = history.select(Set.of(P));
                    assertEquals(Map.of(P, hidden), first.states());
                    assertEquals(Set.of(CHUNK.path()), first.paths());
                    assertEquals(
                        List.of(FIRST, SECOND),
                        first.receipts().stream().map(StoredReceipt::id).toList());
                    assertFalse(reads.contains(request));
                    assertFalse(reads.contains(claims));
                    var extended = history.select(Set.of(at));
                    assertEquals(Map.of(P, hidden, at, state), extended.states());
                    assertEquals(Set.of(CHUNK.path(), far.path()), extended.paths());
                    assertEquals(extended, history.full());
                    return extended;
                  }));
    }
    for (var file :
        List.of(
            request,
            claims,
            entries.resolve(FIRST).resolve("claims.json"),
            entries.resolve(SECOND).resolve("claims.json"),
            ownership.resolve(CHUNK.claimsPath()),
            ownership.resolve(far.claimsPath()),
            ownership.resolve(CHUNK.path()))) {
      assertEquals(1, reads.stream().filter(file::equals).count(), file.toString());
    }
  }

  @Test
  void unboundedChecksRefuseDamageOutsideTheFootprint() throws IOException {
    installDistantClear(new Position(256, 1, 1));
    Files.writeString(entries.resolve(THIRD).resolve("claims.json"), "damaged");
    try (var _ = IndexFiles.planningLock(world)) {
      HistoryReads.planning(
          world,
          () -> {
            var history = PlanningHistory.open(world);
            assertEquals(Map.of(P, hidden), history.select(Set.of(P)).states());
            var refused = assertThrows(ClaimDesign.Refusal.class, history::full);
            assertTrue(refused.getMessage().contains(THIRD + "/claims.json"));
            return refused;
          });
    }
  }

  /// A projection can still select the right position after losing an entire dependency list.
  @Test
  void refusesASelectedHeadWithAnOmittedDependency() throws IOException {
    try (var _ = IndexFiles.planningLock(world)) {
      var inventory = inventory();
      var heads =
          new ArrayList<>(
              HistoryInventory.project(world, inventory.index(), inventory.receipts()).heads());
      var head = heads.getFirst();
      heads.set(
          0,
          new HistoryHead(
              head.world(),
              head.id(),
              head.kind(),
              head.dimension(),
              head.complete(),
              head.chunks(),
              List.of(),
              head.previous(),
              head.body(),
              head.claims(),
              head.request()));
      var failure =
          assertThrows(ClaimDesign.Refusal.class, () -> selected(inventory, heads, Set.of(CHUNK)));
      assertTrue(failure.getMessage().contains(head.path()));
    }
  }

  /// A failure has no head. Its proposed before state still needs the committed chain at P.
  @Test
  void includesThePredecessorsOfAFailedProposal() throws IOException {
    receipt(THIRD, "amber", "failed", new HistoryRow(P, Optional.of(hidden), Optional.of(visible)));
    try (var _ = IndexFiles.planningLock(world)) {
      var inventory = inventory();
      var heads = HistoryInventory.project(world, inventory.index(), inventory.receipts()).heads();
      var seeds = ClaimHistory.failedChunks(world, inventory.index(), inventory.receipts());
      assertEquals(Set.of(CHUNK), seeds);
      assertEquals(Map.of(P, hidden), selected(inventory, heads, seeds));
      var checked =
          HistoryReads.planning(world, () -> PlanningHistory.open(world).select(Set.of()));
      assertEquals(Map.of(P, hidden), checked.states());
      assertEquals(
          List.of(FIRST, SECOND, THIRD),
          checked.receipts().stream().map(StoredReceipt::id).toList());
      assertThrows(ClaimDesign.Refusal.class, () -> selected(inventory, heads, Set.of()));
      Files.writeString(entries.resolve(THIRD).resolve("claims.json"), "damaged");
      assertThrows(ClaimDesign.Refusal.class, () -> selected(inventory, heads, seeds));
    }
  }

  private SharedRollback.Result rollback(String id) throws IOException {
    try (var _ = IndexFiles.planningLock(world)) {
      return SharedRollback.check(world, id);
    }
  }

  /// An inverse of an ownerless clear preserves the entire numerical chunk and the original
  /// declaration, including the contribution that survived under a different assembly.
  @Test
  void publishesTheCheckedHiddenInverseWithoutChangingTheSpan() throws IOException {
    var path = ownership.resolve(CHUNK.path());
    var before = Files.readAllBytes(path);
    var expected = ((SharedRollback.Ready) rollback(SECOND)).inverse(Set.of());
    var undo = SharedRollback.offline(world, SECOND, FileDurability.SYSTEM);
    assertEquals(THIRD, undo.id());
    assertArrayEquals(expected, Files.readAllBytes(entries.resolve(THIRD).resolve("claims.json")));
    assertArrayEquals(before, Files.readAllBytes(path));
    assertEquals(Map.of(P, visible), read());
    assertEquals(Map.of(P, visible), selected());
    var receipts = ((Reading.Accepted<List<StoredReceipt>>) new ReceiptStore(world).read()).value();
    var heads = new HistoryHeads(world, ROLES);
    var transition = new HistoryHeads.Transition(Optional.of(receipts.get(1)), Optional.empty());
    var head = heads.receipt(receipts.getLast(), transition).orElseThrow();
    assertTrue(head.complete());
    assertTrue(head.request().isEmpty());
    assertEquals(List.of(CHUNK.path()), head.chunks());
    assertEquals(List.of(CHUNK.path()), head.dependencies());
    assertThrows(
        ClaimDesign.Refusal.class,
        () -> SharedRollback.offline(world, THIRD, FileDurability.SYSTEM));
    assertEquals(Map.of(P, visible), read());
  }

  /// Only the changed row belongs in chunks. Both sides of that row supply dependencies even where
  /// a contribution is hidden and the support lies outside the assembly.
  @Test
  void includesOffChunkDependenciesOnBothSidesOfAHiddenChange() throws IOException {
    var at = new Position(15, 1, 1);
    var prior = visible.claims().getFirst();
    var body =
        new Contribution(
            prior.setter(),
            List.of(at),
            List.of(new Position(-1, 1, 1)),
            prior.source(),
            prior.place());
    var clear =
        new Contribution(
            hidden.claims().getFirst().setter(),
            List.of(at, new Position(16, 1, 1)),
            List.of(),
            Optional.of(SECOND),
            Optional.empty());
    var before =
        new State(
            PlanData.STONE, List.of(body), visible.result(), Optional.empty(), Optional.empty());
    var after =
        new State(
            PlanData.STONE,
            List.of(clear, body),
            visible.result(),
            Optional.empty(),
            Optional.empty());
    receipt(FIRST, "gone", "done", new HistoryRow(at, Optional.empty(), Optional.of(before)));
    receipt(SECOND, "amber", "done", new HistoryRow(at, Optional.of(before), Optional.of(after)));
    var receipts = ((Reading.Accepted<List<StoredReceipt>>) new ReceiptStore(world).read()).value();
    var head =
        new HistoryHeads(world, ROLES)
            .receipt(receipts.getLast(), HistoryHeads.Transition.APPLY)
            .orElseThrow();
    assertEquals(List.of(CHUNK.path()), head.chunks());
    assertEquals(
        List.of(
            new Chunk(DIMENSION, -1, 0).path(), CHUNK.path(), new Chunk(DIMENSION, 1, 0).path()),
        head.dependencies());
  }

  /// Neither the visible block nor the numerical record changes with the hidden clear.
  @Test
  void reportsHiddenChangeAndUsesTheOriginalAssemblyForTheInverse() throws IOException {
    var blocked = (SharedRollback.Blocked) rollback(FIRST);
    assertEquals(
        List.of(
            new SharedRollback.Blocker(
                SECOND, "amber", DIMENSION, P, SharedRollback.Cause.CLAIM, false)),
        blocked.blockers());
    assertEquals(Optional.of(SECOND), blocked.firstToUndo());
    assertTrue(blocked.message().contains("Undo " + SECOND + " first."));
    var ready = (SharedRollback.Ready) rollback(SECOND);
    var inverse = ClaimFiles.readForRecovery(IDENTITY, "amber", ROLES, ready.inverse(Set.of()));
    assertEquals(ROLES, inverse.roles());
    assertEquals(
        List.of(new HistoryRow(P, Optional.of(hidden), Optional.of(visible))), inverse.rows());
    assertThrows(ClaimDesign.Refusal.class, () -> ready.inverse(Set.of(P)));
    inverse(hidden);
    install(THIRD, visible, List.of(IndexRecord.live(Coordinates.toSync(P), 1, 1, 1)));
    var first = (SharedRollback.Ready) rollback(FIRST);
    assertEquals(
        List.of(new HistoryRow(P, Optional.of(visible), Optional.empty())),
        ClaimFiles.readReceipt(IDENTITY, "gone", ROLES, first.inverse(Set.of())));
    assertThrows(ClaimDesign.Refusal.class, () -> rollback(SECOND));
  }

  /// An offline dependent can have a support outside its own changed rows.
  @Test
  void reportsEverySurvivingCauseInReceiptOrder() throws IOException {
    var q = new Position(1, 2, 1);
    var clear = new Setter("blue.a", PlanData.AIR, Optional.empty(), Standing.AIR);
    var dependent =
        new Contribution(clear, List.of(q), List.of(P), Optional.of(THIRD), Optional.empty());
    var other =
        new State(
            PlanData.AIR,
            List.of(dependent),
            new Result(PlanData.AIR, Optional.empty(), List.of()),
            Optional.empty(),
            Optional.empty());
    receipt(THIRD, "blue", "done", new HistoryRow(q, Optional.empty(), Optional.of(other)));
    var extra = new Setter("gray.a", PlanData.AIR, Optional.empty(), Standing.AIR);
    var proposed =
        new State(
            PlanData.STONE,
            List.of(
                hidden.claims().getFirst(),
                hidden.claims().getLast(),
                new Contribution(
                    extra, List.of(P), List.of(), Optional.of(FOURTH), Optional.empty())),
            hidden.result(),
            Optional.empty(),
            Optional.empty());
    receipt(
        FOURTH, "gray", "failed", new HistoryRow(P, Optional.of(hidden), Optional.of(proposed)));
    install(
        THIRD,
        List.of(new ChunkRow(P, hidden), new ChunkRow(q, other)),
        List.of(IndexRecord.live(Coordinates.toSync(P), 1, 1, 1)));
    var blocked = (SharedRollback.Blocked) rollback(FIRST);
    assertEquals(
        List.of(
            new SharedRollback.Blocker(
                SECOND, "amber", DIMENSION, P, SharedRollback.Cause.CLAIM, false),
            new SharedRollback.Blocker(
                THIRD, "blue", DIMENSION, P, SharedRollback.Cause.SUPPORT, false)),
        blocked.blockers());
    assertEquals(Optional.of(THIRD), blocked.firstToUndo());
    Files.delete(entries.resolve(FOURTH).resolve("claims.json"));
    assertThrows(ClaimDesign.Refusal.class, () -> rollback(FIRST));
  }

  /// A visible placement can rely on a block outside every changed row of its own receipt.
  private static State supported(Position at, String id) {
    var owner = new Owner("amber.a", BODY);
    var setter =
        new Setter(owner.element(), PlanData.STONE, Optional.of(owner), Standing.STRUCTURE);
    var condition =
        new ClaimEvidence.SupportCondition(
            org.assemblyengine.sync.protocol.Registry.Direction.DOWN,
            false,
            List.of("minecraft:stone"),
            false,
            false);
    var claim =
        new Contribution(
            setter, List.of(at), List.of(P), Optional.of(id), Optional.empty(), List.of(condition));
    return new State(
        PlanData.STONE,
        List.of(claim),
        new Result(PlanData.STONE, Optional.of(owner), List.of()),
        Optional.empty(),
        Optional.empty());
  }

  /// Restoring a released dependent would require the support removed by a later write.
  @Test
  void refusesToRestoreAReleasedDependentWithoutItsSupport() throws IOException {
    var q = new Position(1, 2, 1);
    var prior = supported(q, FIRST);
    receipt(FIRST, "amber", "done", new HistoryRow(q, Optional.empty(), Optional.of(prior)));
    receipt(SECOND, "amber", "done", new HistoryRow(q, Optional.of(prior), Optional.empty()));
    var clear = new Setter("gone.a", PlanData.AIR, Optional.empty(), Standing.AIR);
    var removed =
        new State(
            PlanData.STONE,
            List.of(
                new Contribution(
                    clear, List.of(P), List.of(), Optional.of(THIRD), Optional.empty())),
            new Result(PlanData.AIR, Optional.empty(), List.of()),
            Optional.empty(),
            Optional.empty());
    receipt(THIRD, "gone", "done", new HistoryRow(P, Optional.empty(), Optional.of(removed)));
    sent(THIRD, PlanData.STONE, PlanData.AIR);
    install(THIRD, removed, List.of(IndexRecord.live(Coordinates.toSync(q), 1, 2, 1).withUntil(2)));
    var blocked = (SharedRollback.Blocked) rollback(SECOND);
    assertEquals(
        List.of(
            new SharedRollback.Blocker(
                THIRD, "gone", DIMENSION, P, SharedRollback.Cause.SUPPORT, false)),
        blocked.blockers());
    assertEquals(Optional.of(THIRD), blocked.firstToUndo());
  }

  /// The handover, rather than the earlier hidden contribution, introduced the live dependency.
  @Test
  void detectsTheOlderDependentExposedByAnOwnershipOnlyHandover() throws IOException {
    var q = new Position(1, 2, 1);
    var priorClaim =
        new Contribution(
            visible.claims().getFirst().setter(),
            List.of(q),
            List.of(),
            Optional.of(FIRST),
            Optional.empty());
    var prior =
        new State(
            PlanData.STONE,
            List.of(priorClaim),
            visible.result(),
            Optional.empty(),
            Optional.empty());
    var dependent = supported(q, SECOND);
    var covered =
        new State(
            PlanData.STONE,
            List.of(dependent.claims().getFirst(), priorClaim),
            prior.result(),
            Optional.empty(),
            Optional.empty());
    var support =
        new State(
            PlanData.AIR,
            List.of(
                new Contribution(
                    priorClaim.setter(),
                    List.of(P),
                    List.of(),
                    Optional.of(THIRD),
                    Optional.empty())),
            visible.result(),
            Optional.empty(),
            Optional.empty());
    receipt(FIRST, "gone", "done", new HistoryRow(q, Optional.empty(), Optional.of(prior)));
    receipt(SECOND, "amber", "done", new HistoryRow(q, Optional.of(prior), Optional.of(covered)));
    receipt(THIRD, "gone", "done", new HistoryRow(P, Optional.empty(), Optional.of(support)));
    sent(THIRD, PlanData.AIR, PlanData.STONE);
    receipt(
        FOURTH, "gone", "done", new HistoryRow(q, Optional.of(covered), Optional.of(dependent)));
    install(
        FOURTH,
        List.of(new ChunkRow(P, support), new ChunkRow(q, dependent)),
        List.of(
            IndexRecord.live(Coordinates.toSync(P), 1, 1, 3),
            IndexRecord.live(Coordinates.toSync(q), 1, 1, 1).withUntil(4),
            IndexRecord.live(Coordinates.toSync(q), 1, 2, 4)));
    var blocked = (SharedRollback.Blocked) rollback(THIRD);
    assertEquals(
        List.of(
            new SharedRollback.Blocker(
                FOURTH, "gone", DIMENSION, P, SharedRollback.Cause.SUPPORT, false)),
        blocked.blockers());
    var ready = (SharedRollback.Ready) rollback(FOURTH);
    assertEquals(
        List.of(new HistoryRow(q, Optional.of(dependent), Optional.of(covered))),
        ClaimFiles.readReceipt(IDENTITY, "gone", ROLES, ready.inverse(Set.of())));
  }

  /// Observe only the commits retained after checking both the history and the index.
  private ClaimHistory.Verified verify(String plan) throws IOException {
    var history = new ReceiptStore(world).read();
    if (history instanceof Reading.Refused<?> refused)
      throw new ClaimDesign.Refusal(refused.refusal().reason());
    var receipts = ((Reading.Accepted<List<StoredReceipt>>) history).value();
    var index = IndexReader.shared(world, receipts);
    if (index instanceof Reading.Refused<?> refused)
      throw new ClaimDesign.Refusal(refused.refusal().reason());
    return ClaimHistory.verify(
        world, ((Reading.Accepted<IndexView>) index).value(), receipts, plan);
  }

  /// Only the role prefix matters. A missing jar cannot prevent the check.
  private byte[] lockComponent(String component) throws IOException {
    var components = new TreeMap<String, Fingerprint>();
    components.put(component, Fingerprint.of(new byte[0]));
    var bytes = SiteLock.text(components, new TreeMap<>());
    Files.write(root.resolve("world.lock"), bytes);
    return bytes;
  }

  /// A refusal must preserve the exact lock bytes even when the component jar is absent.
  private Finding removalRefusal(String component) throws IOException {
    var bytes = lockComponent(component);
    var outcome = new ComponentRemover(world).remove(List.of(component));
    assertArrayEquals(bytes, Files.readAllBytes(root.resolve("world.lock")));
    var findings = ((Outcome.Refused<?>) outcome).findings();
    assertEquals(1, findings.size());
    return findings.getFirst();
  }

  @Test
  void eachCoOwnerUsesItsOwnRoleForComponentRemoval() throws IOException {
    var overlay = new Role(BODY.name(), "overlay", false);
    var surface = new Role("other:ground", "surface", false);
    declarations = Map.of(overlay.name(), overlay, surface.name(), surface);
    var owner = new Owner("gone.b", overlay);
    var primary =
        new Setter(owner.element(), PlanData.STONE, Optional.of(owner), Standing.STRUCTURE);
    var first =
        new Contribution(primary, List.of(P), List.of(), Optional.of(FIRST), Optional.empty());
    var initial =
        new State(
            PlanData.STONE,
            List.of(first),
            new Result(PlanData.STONE, Optional.of(owner), List.of()),
            Optional.empty(),
            Optional.empty());
    var share = new Owner("amber.a", surface);
    var setter = new Setter(share.element(), PlanData.DIRT, Optional.of(share), Standing.STRUCTURE);
    var second =
        new Contribution(setter, List.of(P), List.of(), Optional.of(SECOND), Optional.empty());
    var shared =
        new State(
            PlanData.STONE,
            List.of(second, first),
            new Result(PlanData.STONE, Optional.of(owner), List.of(share.element())),
            Optional.empty(),
            Optional.empty());
    receipt(FIRST, "gone", "done", new HistoryRow(P, Optional.empty(), Optional.of(initial)));
    receipt(SECOND, "amber", "done", new HistoryRow(P, Optional.of(initial), Optional.of(shared)));
    var prior = IndexRecord.live(Coordinates.toSync(P), 1, 1, 1);
    var current = IndexRecord.live(Coordinates.toSync(P), 1, 1, 2, List.of(2));
    install(SECOND, shared, List.of(prior.withUntil(2), current));
    assertEquals(Map.of(P, shared), read());

    try (var _ = IndexFiles.planningLock(world)) {
      var receipts =
          ((Reading.Accepted<List<StoredReceipt>>) new ReceiptStore(world).read()).value();
      var index = ((Reading.Accepted<IndexView>) IndexReader.shared(world, receipts)).value();
      assertEquals(1, ClaimHistory.ownedBlocks(world, index, receipts, "gone"));
      assertEquals(1, ClaimHistory.ownedBlocks(world, index, receipts, "amber"));
      assertEquals(0, ClaimHistory.ownedBlocks(world, index, receipts, "am"));
    }

    var primaryFinding = removalRefusal("fixture.test");
    assertEquals(Cause.BUILT, primaryFinding.cause());
    assertTrue(primaryFinding.message().contains("element gone.b"));
    assertFalse(primaryFinding.message().contains("amber.a"));
    var shareFinding = removalRefusal("fixture.other");
    assertEquals(Cause.BUILT, shareFinding.cause());
    assertTrue(shareFinding.message().contains("element amber.a"));
    assertFalse(shareFinding.message().contains("gone.b"));
  }

  @Test
  void withdrawingACarriedLibraryMatchesLocalNamesInSiblingAssemblies() throws IOException {
    var bay = Files.createDirectories(root.resolve("bay"));
    Files.writeString(
        bay.resolve("assembly.ae"),
        "assembly bay { dimension = \"minecraft:overworld\" bounds = { min = [0,0,0] max = [15,15,15] } }");
    world = OpenedWorld.readAssembly(root, "amber");
    var clear = new Setter("bay.arch", PlanData.AIR, Optional.empty(), Standing.AIR);
    var air = new Contribution(clear, List.of(P), List.of(), Optional.of(SECOND), Optional.empty());
    var state =
        new State(
            PlanData.STONE,
            List.of(air, visible.claims().getFirst()),
            visible.result(),
            Optional.empty(),
            Optional.empty());
    receipt(SECOND, "bay", "done", new HistoryRow(P, Optional.of(visible), Optional.of(state)));
    install(SECOND, state, List.of(IndexRecord.live(Coordinates.toSync(P), 1, 1, 1)));
    assertEquals(Map.of(P, state), read());
    lockLibrary("post arch {}\npost amber.b {}\n");

    var outcome = new ComponentRemover(world).remove(List.of("fixture.kit"));
    var removed = ((Outcome.Done<ComponentsRemoved>) outcome).value();
    assertEquals(List.of("bay.arch"), removed.withdrawn());
  }

  /// Store the same library bytes under the jar and library fingerprints named by the lock.
  private void lockLibrary(String design) throws IOException {
    var bytes = new ByteArrayOutputStream();
    try (var zip = new ZipOutputStream(bytes)) {
      zip.putNextEntry(new ZipEntry("META-INF/assembly/library/library.json"));
      zip.write("{\"uses\":[\"fixture.kit\"]}".getBytes(StandardCharsets.UTF_8));
      zip.closeEntry();
      zip.putNextEntry(new ZipEntry("META-INF/assembly/library/posts.ae"));
      zip.write(design.getBytes(StandardCharsets.UTF_8));
      zip.closeEntry();
    }
    var jar = Fingerprint.of(bytes.toByteArray());
    var library = CarriedLibrary.of(bytes.toByteArray()).orElseThrow();
    Files.write(
        Files.createDirectories(world.store().resolve("components")).resolve(jar.digits() + ".jar"),
        bytes.toByteArray());
    var directory =
        Files.createDirectories(
            world.store().resolve("libraries").resolve(library.fingerprint().digits()));
    for (var file : library.files().entrySet()) {
      Files.write(directory.resolve(file.getKey()), file.getValue());
    }
    Files.write(
        world.lock(),
        SiteLock.text(
            new TreeMap<>(Map.of("fixture.kit", jar)),
            new TreeMap<>(Map.of("fixture.kit", library.fingerprint()))));
  }

  @Test
  void hiddenRoleKeepsItsComponentEvenWhenOnlyAnotherRoleOwnsTheBlock() throws IOException {
    var role = new Role("other:surface", "body", false);
    declarations = Map.of(BODY.name(), BODY, role.name(), role);
    var owner = new Owner("amber.a", role);
    var setter = new Setter(owner.element(), PlanData.STONE, Optional.of(owner), Standing.ENVELOPE);
    var claim =
        new Contribution(setter, List.of(P), List.of(), Optional.of(SECOND), Optional.empty());
    var state =
        new State(
            PlanData.STONE,
            List.of(claim, visible.claims().getFirst()),
            visible.result(),
            Optional.empty(),
            Optional.empty());
    receipt(SECOND, "amber", "done", new HistoryRow(P, Optional.of(visible), Optional.of(state)));
    install(SECOND, state, List.of(IndexRecord.live(Coordinates.toSync(P), 1, 1, 1)));
    assertEquals(Map.of(P, state), read());

    var finding = removalRefusal("fixture.other");
    assertEquals(Cause.BUILT, finding.cause());
    assertTrue(finding.message().contains("amber.a"));
    assertTrue(removalRefusal("fixture.test").message().contains("gone.b"));
  }

  @Test
  void componentRemovalRefusesRehashedLossOfAHiddenClaimEvenForAnUnrelatedRole()
      throws IOException {
    install(SECOND, visible, List.of(IndexRecord.live(Coordinates.toSync(P), 1, 1, 1)));
    var finding = removalRefusal("fixture.other");
    assertEquals(Code.SHARED_EVIDENCE, finding.code());
    assertTrue(finding.message().contains(CHUNK.claimsPath()));
  }

  /// Both commands must identify the missing head before changing the index or the component lock.
  @Test
  void reportsTheMissingHeadForDriftAndComponentRemoval() throws IOException {
    var missing = ownership.resolve("heads/" + FIRST + ".json");
    Files.delete(missing);
    var drift = (Outcome.Refused<?>) acceptAt(10, FileDurability.SYSTEM);
    assertEquals(1, drift.findings().size());
    var path = root.relativize(missing).toString();
    for (var failure : List.of(drift.findings().getFirst(), removalRefusal("fixture.other"))) {
      var finding = (Finding.Named) failure;
      assertEquals(Code.SHARED_EVIDENCE, finding.code());
      assertEquals(path, finding.name());
      assertEquals("missing history head", finding.reason());
    }
    assertFalse(Files.exists(ownership.resolve("pending.json")));
    assertFalse(Files.exists(ownership.resolve("accepted")));
  }

  /// A hidden change has the same owner and visible block as the earlier state.
  @Test
  void bindsTheWholeHiddenTransitionAndExcludesUndoneOrFailedEvidence() throws IOException {
    var plan = "p-0123456789abcdef";
    try (var _ = IndexFiles.planningLock(world)) {
      var verified = verify(plan);
      assertEquals(1, verified.commits().size());
      var commit = verified.commits().getFirst();
      var clear = hidden.claims().getFirst();
      var proposed =
          new Contribution(
              clear.setter(), clear.unit(), clear.supports(), Optional.empty(), clear.place());
      var after =
          new State(
              hidden.original(),
              List.of(proposed, visible.claims().getFirst()),
              hidden.result(),
              Optional.empty(),
              Optional.empty());
      var row =
          new PlanRow(
              P,
              0,
              List.of(),
              Optional.empty(),
              List.of(),
              Optional.of(visible),
              Optional.of(after));
      var expected = new TreeMap<Position, State>();
      ClaimPreflight.bind(List.of(row), commit, expected);
      assertEquals(Map.of(P, hidden), expected);
      assertThrows(
          ClaimDesign.Refusal.class, () -> ClaimPreflight.bind(List.of(), commit, expected));
      assertTrue(verify("p-1111111111111111").commits().isEmpty());
    }
    inverse(hidden);
    install(THIRD, visible, List.of(IndexRecord.live(Coordinates.toSync(P), 1, 1, 1)));
    try (var _ = IndexFiles.planningLock(world)) {
      assertTrue(verify(plan).commits().isEmpty());
    }
  }

  /// Settlement and replay both need the shared companions, including the hidden contribution.
  @Test
  void sharesCompanionsAcrossSettlementAndReplay() throws IOException {
    var reads = new ArrayList<Path>();
    try (var _ = IndexFiles.planningLock(world);
        var _ = StoreLocks.sharedPlan(world)) {
      var result =
          PhysicalHistoryReads.observe(
              reads,
              () ->
                  HistoryReads.sharing(
                      world,
                      () -> {
                        assertTrue(PendingOperation.read(world).isEmpty());
                        return readLocked();
                      }));
      assertEquals(Map.of(P, hidden), result);
    }
    assertEquals(
        List.of(
                entries.resolve(FIRST).resolve("receipt.json"),
                entries.resolve(FIRST).resolve("claims.json"),
                entries.resolve(SECOND).resolve("receipt.json"),
                entries.resolve(SECOND).resolve("claims.json"),
                ownership.resolve("manifest.json"),
                ownership.resolve(CHUNK.path()),
                ownership.resolve(CHUNK.claimsPath()))
            .stream()
            .sorted()
            .toList(),
        reads.stream().sorted().toList());
  }

  /// Claim replay consumes both kinds of companion. A later solver may still need the receipt.
  @Test
  void releasesCheckedPayloadsDuringPlanningAndRefusesChangedBytes() throws IOException {
    var receipt = entries.resolve(FIRST).resolve("receipt.json");
    var companions =
        List.of(
            entries.resolve(FIRST).resolve("claims.json"),
            ownership.resolve(CHUNK.path()),
            ownership.resolve(CHUNK.claimsPath()));
    try (var _ = IndexFiles.planningLock(world);
        var _ = StoreLocks.sharedPlan(world)) {
      HistoryReads.planning(
          world,
          () -> {
            assertTrue(PendingOperation.read(world).isEmpty());
            assertEquals(Map.of(P, hidden), readLocked());
            var inputs = HistoryReads.inputs(world);
            for (var file : companions) {
              var bytes = Files.readAllBytes(file);
              assertEquals(Fingerprint.of(bytes), inputs.get(SiteDirectory.relative(root, file)));
              assertArrayEquals(bytes, HistoryReads.read(file));
              Files.writeString(file, "changed");
              assertThrows(IOException.class, () -> HistoryReads.read(file));
            }
            var original = Files.readAllBytes(receipt);
            Files.writeString(receipt, "changed");
            assertArrayEquals(original, HistoryReads.read(receipt));
            HistoryReads.finishPlanning();
            assertThrows(IOException.class, () -> HistoryReads.read(receipt));
            assertEquals(inputs, HistoryReads.inputs(world));
            return null;
          });
      assertArrayEquals(Files.readAllBytes(receipt), HistoryReads.read(receipt));
    }
  }

  /// Preflight and recovery can need the bytes again even after a complete replay.
  @Test
  void keepsTheOriginalBytesOutsidePlanning() throws IOException {
    var file = entries.resolve(FIRST).resolve("claims.json");
    var bytes = Files.readAllBytes(file);
    try (var _ = IndexFiles.planningLock(world);
        var _ = StoreLocks.sharedPlan(world)) {
      HistoryReads.sharing(
          world,
          () -> {
            assertEquals(Map.of(P, hidden), readLocked());
            Files.writeString(file, "changed");
            assertArrayEquals(bytes, HistoryReads.read(file));
            return null;
          });
    }
  }

  @Test
  void preservesHiddenClaimsAndIgnoresFailedProposals() throws IOException {
    assertEquals(Map.of(P, hidden), read());
    receipt(THIRD, "amber", "failed", new HistoryRow(P, Optional.of(hidden), Optional.of(visible)));
    assertEquals(Map.of(P, hidden), read());
    try (var _ = IndexFiles.planningLock(world)) {
      var commits = verify("p-0123456789abcdef").commits();
      assertEquals(List.of(SECOND), commits.stream().map(commit -> commit.receipt().id()).toList());
    }
    Files.delete(entries.resolve(THIRD).resolve("claims.json"));
    assertThrows(ClaimDesign.Refusal.class, this::read);
  }

  /// A stored capture covers the entire chunk, including cells claimed by a missing assembly.
  private SharedDrift.Decision accept(FileDurability durability) throws IOException {
    var result = acceptAt(10, durability);
    if (result instanceof Outcome.Refused<?> refused)
      throw new ClaimDesign.Refusal(refused.findings().getFirst().message());
    return ((Outcome.Done<SharedDrift.Decision>) result).value();
  }

  /// The selected capture can predate the write that established a later owner's content.
  private Outcome<SharedDrift.Decision> acceptAt(long tick, FileDurability durability)
      throws IOException {
    try (var lock = IndexFiles.sharedLock(world, durability)) {
      return DriftJudge.acceptShared(lock, airSnapshot(tick));
    }
  }

  /// Store a snapshot in which every previously owned block in the chunk has disappeared.
  private DigestPrefix airSnapshot(long tick) throws IOException {
    var air = PlanData.airChunk();
    var bytes = new Snapshot(DIMENSION, tick, 0, 16, air.box(), air.chunks()).toBytes();
    var digest = StoreReader.digest(bytes);
    var directory = Files.createDirectories(root.resolve(StoredKind.SNAPSHOT.directory(world)));
    Files.write(directory.resolve(digest + ".json"), bytes);
    return new DigestPrefix(digest);
  }

  /// Restore the removed assembly's header when its own records are the intended selection.
  private void selectGone() throws IOException {
    var folder = Files.createDirectories(root.resolve("gone"));
    Files.writeString(
        folder.resolve("assembly.ae"),
        Files.readString(root.resolve("amber/assembly.ae")).replace("amber", "gone"));
    world = OpenedWorld.readAssembly(root, "gone");
  }

  /// A write precedes an equal index-only handover. The new owner inherits its time boundary.
  private State writtenHandover() throws IOException {
    var written =
        new State(
            PlanData.AIR, visible.claims(), visible.result(), Optional.empty(), Optional.empty());
    receipt(FIRST, "gone", "done", new HistoryRow(P, Optional.empty(), Optional.of(written)));
    sent(FIRST, PlanData.AIR, PlanData.STONE);
    var owner = new Owner("amber.a", BODY);
    var setter =
        new Setter(owner.element(), PlanData.STONE, Optional.of(owner), Standing.STRUCTURE);
    var claim =
        new Contribution(setter, List.of(P), List.of(), Optional.of(SECOND), Optional.empty());
    var handed =
        new State(
            PlanData.AIR,
            List.of(claim, visible.claims().getFirst()),
            new Result(PlanData.STONE, Optional.of(owner), List.of()),
            Optional.empty(),
            Optional.empty());
    receipt(SECOND, "amber", "done", new HistoryRow(P, Optional.of(written), Optional.of(handed)));
    var released =
        new State(
            PlanData.AIR, List.of(claim), handed.result(), Optional.empty(), Optional.empty());
    receipt(THIRD, "gone", "done", new HistoryRow(P, Optional.of(handed), Optional.of(released)));
    install(
        THIRD,
        released,
        List.of(
            IndexRecord.live(Coordinates.toSync(P), 1, 1, 1).withUntil(2),
            IndexRecord.live(Coordinates.toSync(P), 1, 2, 2)));
    return released;
  }

  @Test
  void refusesAStaleCaptureAcrossAnIndexOnlyHandover() throws IOException {
    var handed = writtenHandover();
    var bytes = Files.readAllBytes(ownership.resolve("manifest.json"));
    for (long tick : List.of(2L, 3L)) {
      var refused = (Outcome.Refused<SharedDrift.Decision>) acceptAt(tick, FileDurability.SYSTEM);
      var finding = (Finding.Named) refused.findings().getFirst();
      assertEquals(Cause.EARLY_SNAPSHOT, finding.cause());
      assertEquals(FIRST, finding.name());
      assertArrayEquals(bytes, Files.readAllBytes(ownership.resolve("manifest.json")));
      assertFalse(Files.exists(ownership.resolve("accepted")));
      assertFalse(Files.exists(ownership.resolve("pending.json")));
      assertEquals(Map.of(P, handed), read());
    }
    var fresh = (Outcome.Done<SharedDrift.Decision>) acceptAt(4, FileDurability.SYSTEM);
    assertEquals(1, fresh.value().accepted().accepted());
  }

  @Test
  void ordersAcceptanceBetweenAppliesAndNamesTheRetiredOwner() throws IOException {
    writtenHandover();
    assertEquals(1, accept(FileDurability.SYSTEM).accepted().accepted());
    acceptances =
        ((Reading.Accepted<IndexReader.Inventory>) IndexReader.inventory(world))
            .value()
            .index()
            .acceptances();
    var replacement =
        new State(
            PlanData.STONE,
            List.of(
                new Contribution(
                    visible.claims().getFirst().setter(),
                    List.of(P),
                    List.of(),
                    Optional.of(FOURTH),
                    Optional.empty())),
            visible.result(),
            Optional.empty(),
            Optional.empty());
    receipt(FOURTH, "gone", "done", new HistoryRow(P, Optional.empty(), Optional.of(replacement)));
    install(
        FOURTH,
        replacement,
        List.of(
            IndexRecord.live(Coordinates.toSync(P), 1, 1, 1).withUntil(2),
            IndexRecord.live(Coordinates.toSync(P), 1, 1, 4)));
    var blocked = (SharedRollback.Blocked) rollback(FIRST);
    assertEquals(
        List.of(
            new SharedRollback.Blocker(
                SECOND, "amber", DIMENSION, P, SharedRollback.Cause.CLAIM, false),
            new SharedRollback.Blocker(
                THIRD, "gone", DIMENSION, P, SharedRollback.Cause.CLAIM, false),
            new SharedRollback.Blocker(
                IndexAcceptance.id(1),
                "amber",
                DIMENSION,
                P,
                SharedRollback.Cause.ACCEPTANCE,
                true),
            new SharedRollback.Blocker(
                FOURTH, "gone", DIMENSION, P, SharedRollback.Cause.CLAIM, false)),
        blocked.blockers());
    assertEquals(Optional.of(FOURTH), blocked.firstToUndo());
  }

  /// The companion sorts names while the acceptance must preserve the numerical ID order.
  @Test
  void rejectsReorderedSameAssemblySharesInAnAcceptance() throws IOException {
    var role = new Role(BODY.name(), "overlay", false);
    declarations = Map.of(role.name(), role);
    elements = Map.of("gone.b", 1, "amber.a", 2, "gone.d", 3, "gone.c", 4);
    var content = new Content.Plain("test:tile", Map.of("lit", "false"));
    var claims =
        List.of("gone.b", "gone.c", "gone.d").stream()
            .map(name ->
                new Contribution(
                    new Setter(
                        name, content, Optional.of(new Owner(name, role)), Standing.STRUCTURE),
                    List.of(P),
                    List.of(),
                    Optional.of(FIRST),
                    Optional.empty()))
            .toList();
    var state =
        new State(
            content,
            claims,
            new Result(content, claims.getFirst().setter().owner(), List.of("gone.c", "gone.d")),
            Optional.empty(),
            Optional.empty());
    receipt(FIRST, "gone", "done", new HistoryRow(P, Optional.empty(), Optional.of(state)));
    receipt(
        SECOND,
        "amber",
        "failed",
        new HistoryRow(
            P,
            Optional.of(state),
            Optional.of(
                new State(
                    content,
                    List.of(
                        hidden.claims().getFirst(), claims.get(0), claims.get(1), claims.get(2)),
                    state.result(),
                    Optional.empty(),
                    Optional.empty()))));
    install(FIRST, state, List.of(IndexRecord.live(Coordinates.toSync(P), 1, 1, 1, List.of(3, 4))));
    var finding = removalRefusal("fixture.test");
    assertEquals(Cause.BUILT, finding.cause());
    assertTrue(finding.message().contains("gone.b, gone.c and gone.d"));
    selectGone();
    assertEquals(1, accept(FileDurability.SYSTEM).accepted().accepted());
    assertEquals(Map.of(), read());
    var file = ownership.resolve(IndexAcceptance.path(1));
    var evidence = fields(Files.readAllBytes(file));
    var record =
        new TreeMap<>(
            ((JsonObject) ((JsonArray) evidence.get("records")).elements().getFirst()).members());
    var names = (JsonArray) record.get("co_owners");
    assertEquals(List.of(new JsonString("gone.d"), new JsonString("gone.c")), names.elements());
    record.put("co_owners", new JsonArray(names.elements().reversed()));
    evidence.put("records", new JsonArray(List.of(new JsonObject(record))));
    Files.write(file, CanonicalJson.write(new JsonObject(evidence)));
    assertThrows(ClaimDesign.Refusal.class, this::read);
  }

  @Test
  void refusesAHiddenClearWithoutChangingAnyFile() throws IOException {
    var manifest = Files.readAllBytes(ownership.resolve("manifest.json"));
    var decision = accept(FileDurability.SYSTEM);
    assertEquals(0, decision.accepted().accepted());
    assertEquals(Optional.empty(), decision.accepted().acceptance());
    var message = decision.findings().getFirst();
    for (var part :
        List.of(
            "AE4410",
            DIMENSION,
            P.toString(),
            "amber.a",
            "gone.b",
            "Put the block back",
            "change the designs and apply",
            "ae index accept-drift --assembly <assembly> --snapshot <hash>")) {
      assertTrue(message.contains(part), message);
    }
    SharedFindingExamples.check(
        "AE4410", "Accept drift at a cell set by amber.a and cleared by gone.b.");
    assertArrayEquals(manifest, Files.readAllBytes(ownership.resolve("manifest.json")));
    assertFalse(Files.exists(ownership.resolve("accepted")));
    assertFalse(Files.exists(ownership.resolve("pending.json")));
    assertEquals(Map.of(P, hidden), read());
  }

  /// The hidden clear at Q belongs to its visible owner. The clear at P belongs to a sibling.
  @Test
  void retiresOnlyOneAssemblyAndChecksTheCompleteAcceptedState() throws IOException {
    var q = new Position(2, 1, 1);
    var owner = visible.result().owner().orElseThrow();
    var body =
        new Contribution(
            new Setter(owner.element(), PlanData.STONE, Optional.of(owner), Standing.STRUCTURE),
            List.of(q),
            List.of(),
            Optional.of(THIRD),
            Optional.empty());
    var clear =
        new Contribution(
            new Setter("gone.a", PlanData.AIR, Optional.empty(), Standing.AIR),
            List.of(q),
            List.of(),
            Optional.of(THIRD),
            Optional.empty());
    var alone =
        new State(
            PlanData.STONE,
            List.of(clear, body),
            visible.result(),
            Optional.empty(),
            Optional.empty());
    receipt(THIRD, "gone", "done", new HistoryRow(q, Optional.empty(), Optional.of(alone)));
    install(
        THIRD,
        List.of(new ChunkRow(P, hidden), new ChunkRow(q, alone)),
        List.of(
            IndexRecord.live(Coordinates.toSync(P), 1, 1, 1),
            IndexRecord.live(Coordinates.toSync(q), 1, 1, 3)));
    var receipt = entries.resolve(THIRD).resolve("receipt.json");
    var bytes = Files.readAllBytes(receipt);
    var snapshot = airSnapshot(10);
    var manifest = Files.readAllBytes(ownership.resolve("manifest.json"));
    var diff = (DiffOutcome.Drifted) IndexDrift.diff(world, snapshot);
    assertEquals(
        List.of(
            new DiffOutcome.Cell(DIMENSION, 1, 1, 1, "gone", List.of("amber.a", "gone.b")),
            new DiffOutcome.Cell(DIMENSION, 2, 1, 1, "gone", List.of("gone.a", "gone.b"))),
        diff.records());
    assertArrayEquals(manifest, Files.readAllBytes(ownership.resolve("manifest.json")));
    var sibling = ((Outcome.Done<DriftAccepted>) IndexDrift.accept(world, snapshot)).value();
    assertEquals(0, sibling.accepted());
    assertEquals(1, sibling.blocked().size());
    assertTrue(sibling.blocked().getFirst().contains("amber.a"));
    assertArrayEquals(manifest, Files.readAllBytes(ownership.resolve("manifest.json")));
    assertFalse(Files.exists(ownership.resolve("accepted")));
    selectGone();
    var decision = ((Outcome.Done<DriftAccepted>) IndexDrift.accept(world, snapshot)).value();
    assertEquals(1, decision.accepted());
    assertEquals(Optional.of(IndexAcceptance.id(1)), decision.acceptance());
    assertEquals(sibling.blocked(), decision.blocked());
    assertArrayEquals(bytes, Files.readAllBytes(receipt));
    assertEquals(Map.of(P, hidden), read());
    var blocked = (SharedRollback.Blocked) rollback(THIRD);
    assertEquals(SharedRollback.Cause.ACCEPTANCE, blocked.blockers().getFirst().cause());
    assertEquals(Optional.empty(), blocked.firstToUndo());
    var file = ownership.resolve(IndexAcceptance.path(1));
    var fields = fields(Files.readAllBytes(file));
    assertEquals(FEATURES, fields.get("features"));
    assertEquals(new JsonString(THIRD), fields.get("receipt"));
    var expected = new HistoryRow(q, Optional.of(alone), Optional.empty());
    assertEquals(ClaimFiles.acceptance(ROLES, List.of(expected)), fields.get("claims"));
    fields.remove("claims");
    fields.remove("features");
    Files.write(file, CanonicalJson.write(new JsonObject(fields)));
    assertThrows(ClaimDesign.Refusal.class, this::read);
  }

  @Test
  void recoversAReceiptFreeDecisionAndRejectsChangedEvidence() throws IOException {
    receipt(
        SECOND, "amber", "failed", new HistoryRow(P, Optional.of(visible), Optional.of(hidden)));
    install(FIRST, visible, List.of(IndexRecord.live(Coordinates.toSync(P), 1, 1, 1)));
    var marker = ownership.resolve("pending.json");
    selectGone();
    FileDurability stop =
        (path, channel) -> {
          if (Files.exists(marker)) throw new IOException("Interrupted publication");
          FileDurability.SYSTEM.force(path, channel);
        };
    var interrupted = assertThrows(IOException.class, () -> accept(stop));
    assertTrue(Files.exists(marker), interrupted::getMessage);
    var decision = fields(Files.readAllBytes(marker));
    assertFalse(decision.containsKey("receipt"));
    assertFalse(decision.containsKey("prepared"));
    try (var lock = IndexFiles.sharedLock(world, FileDurability.SYSTEM)) {
      assertEquals(Optional.empty(), lock.recover(new SharedRefresh()));
    }
    assertFalse(Files.exists(marker));
    assertEquals(Map.of(), read());
    assertFalse(Files.exists(ownership.resolve(CHUNK.path())));
    assertFalse(Files.exists(ownership.resolve(CHUNK.claimsPath())));
    var file = ownership.resolve(IndexAcceptance.path(1));
    var evidence = fields(Files.readAllBytes(file));
    evidence.put(
        "claims",
        ClaimFiles.acceptance(
            ROLES, List.of(new HistoryRow(P, Optional.of(hidden), Optional.empty()))));
    Files.write(file, CanonicalJson.write(new JsonObject(evidence)));
    assertThrows(ClaimDesign.Refusal.class, this::read);
  }

  /// The visible content and the numerical owner agree even when the hidden clear has changed.
  @Test
  void preflightIncludesHiddenClaimsAndEmptyLookups() throws IOException {
    var current = read();
    var empty =
        new PlanRow(
            P, 0, List.of(), Optional.empty(), List.of(), Optional.empty(), Optional.empty());
    var stale =
        new PlanRow(
            P,
            0,
            List.of(),
            Optional.empty(),
            List.of(),
            Optional.of(visible),
            Optional.of(visible));
    var exact =
        new PlanRow(
            P, 0, List.of(), Optional.empty(), List.of(), Optional.of(hidden), Optional.of(hidden));
    ClaimPreflight.check(world, List.of(exact), List.of(), current, Map.of(P, hidden));
    for (var row : List.of(empty, stale)) {
      var changed =
          assertThrows(
              ClaimDesign.Refusal.class,
              () ->
                  ClaimPreflight.check(
                      world,
                      List.of(row),
                      List.of(),
                      current,
                      row.before().isPresent() ? Map.of(P, visible) : Map.of()));
      assertTrue(changed.getMessage().contains("AE4406"));
      assertTrue(changed.getMessage().contains(P.toString()));
    }
    assertThrows(
        ClaimDesign.Refusal.class,
        () -> ClaimPreflight.check(world, List.of(exact), List.of(), Map.of(), Map.of(P, hidden)));
  }

  /// A receipt can add a dependent beyond the plan's rows without changing the support itself.
  @Test
  void preflightChecksNewDependentsOutsideTheFootprint() throws IOException {
    var support = new Position(1, 0, 1);
    var row =
        new PlanRow(
            support, 0, List.of(), Optional.empty(), List.of(), Optional.empty(), Optional.empty());
    var old = visible.claims().getFirst();
    var dependent =
        new Contribution(old.setter(), old.unit(), List.of(support), old.source(), old.place());
    var state =
        new State(
            visible.original(),
            List.of(dependent),
            visible.result(),
            Optional.empty(),
            Optional.empty());
    var changed =
        assertThrows(
            ClaimDesign.Refusal.class,
            () -> ClaimPreflight.check(world, List.of(row), List.of(), Map.of(P, state), Map.of()));
    assertTrue(changed.getMessage().contains("AE4406"));
    assertTrue(changed.getMessage().contains(P.toString()));
    assertTrue(changed.getMessage().contains(support.toString()));
  }

  /// A release cannot silently include an extra position, even for an ownerless contribution.
  @Test
  void preflightChecksTheEntireReleaseByName() throws IOException {
    var current = read();
    var other = new Position(2, 1, 1);
    var claims =
        hidden.claims().stream()
            .map(claim ->
                new Contribution(
                    claim.setter(),
                    List.of(other),
                    claim.supports(),
                    claim.source(),
                    claim.place()))
            .toList();
    var added =
        new State(hidden.original(), claims, hidden.result(), Optional.empty(), Optional.empty());
    var row =
        new PlanRow(
            P, 0, List.of(), Optional.empty(), List.of(), Optional.of(hidden), Optional.empty());
    for (var name : List.of("amber.a", "gone.b")) {
      var changed =
          assertThrows(
              ClaimDesign.Refusal.class,
              () ->
                  ClaimPreflight.check(
                      world,
                      List.of(row),
                      List.of(name),
                      Map.of(P, hidden, other, added),
                      Map.of(P, hidden)));
      assertTrue(changed.getMessage().contains("AE4406"));
      assertTrue(changed.getMessage().contains(name));
      assertTrue(changed.getMessage().contains(other.toString()));
    }
    ClaimPreflight.check(world, List.of(), List.of("amber.c"), current, Map.of());
    assertThrows(
        ClaimDesign.Refusal.class,
        () ->
            ClaimPreflight.check(
                world, List.of(), List.of("amber.a"), Map.of(), Map.of(P, hidden)));
  }

  /// The numerical owner stays live even when only the condition's source changes.
  @Test
  void conditionOnlyChangeAndInversePreserveTheOwnerSpan() throws IOException {
    var prior = visible.claims().getFirst();
    var support = new Position(P.x(), P.y() - 1, P.z());
    var old =
        new Contribution(
            prior.setter(), prior.unit(), List.of(support), prior.source(), prior.place());
    visible =
        new State(
            visible.original(), List.of(old), visible.result(), Optional.empty(), Optional.empty());
    receipt(FIRST, "gone", "done", new HistoryRow(P, Optional.empty(), Optional.of(visible)));
    var condition =
        new ClaimEvidence.SupportCondition(
            org.assemblyengine.sync.protocol.Registry.Direction.DOWN,
            false,
            List.of("minecraft:stone"),
            false,
            true);
    var updated =
        new Contribution(
            old.setter(),
            old.unit(),
            old.supports(),
            Optional.of(SECOND),
            old.place(),
            List.of(condition));
    var refreshed =
        new State(
            visible.original(),
            List.of(updated),
            visible.result(),
            Optional.empty(),
            Optional.empty());
    receipt(
        SECOND, "gone", "done", new HistoryRow(P, Optional.of(visible), Optional.of(refreshed)));
    install(SECOND, refreshed, List.of(IndexRecord.live(Coordinates.toSync(P), 1, 1, 1)));
    assertEquals(Map.of(P, refreshed), read());
    install(SECOND, visible, List.of(IndexRecord.live(Coordinates.toSync(P), 1, 1, 1)));
    assertThrows(ClaimDesign.Refusal.class, this::read);
    install(SECOND, refreshed, List.of(IndexRecord.live(Coordinates.toSync(P), 1, 1, 1)));
    inverse(refreshed, "gone");
  }

  /// A rollback of an index-only change restores the exact earlier source without a request.
  @Test
  void checksTheInverseOfAHiddenChange() throws IOException {
    inverse(hidden);
  }

  /// An equal handover advances the span even though the block remains unchanged.
  @Test
  void handoverAndInverseRestoreTheCorrectSpan() throws IOException {
    var owner = new Owner("amber.a", BODY);
    var setter =
        new Setter(owner.element(), PlanData.STONE, Optional.of(owner), Standing.STRUCTURE);
    var claim =
        new Contribution(setter, List.of(P), List.of(), Optional.of(SECOND), Optional.empty());
    var result = new Result(PlanData.STONE, Optional.of(owner), List.of());
    var handover =
        new State(
            PlanData.STONE,
            List.of(claim, visible.claims().getFirst()),
            result,
            Optional.empty(),
            Optional.empty());
    receipt(
        SECOND, "amber", "done", new HistoryRow(P, Optional.of(visible), Optional.of(handover)));
    var prior = IndexRecord.live(Coordinates.toSync(P), 1, 1, 1);
    var current = IndexRecord.live(Coordinates.toSync(P), 1, 2, 2);
    install(SECOND, handover, List.of(prior.withUntil(2), current));
    assertEquals(Map.of(P, handover), read());
    // Rehash the chunk, manifest and latest receipt. Both owners exist, but only the first
    // owned this span. The current companion and all receipt transitions still agree.
    install(
        SECOND,
        handover,
        List.of(IndexRecord.live(Coordinates.toSync(P), 1, 2, 1).withUntil(2), current));
    var error = assertThrows(ClaimDesign.Refusal.class, this::read);
    assertTrue(error.getMessage().contains("retired ownership disagrees"));
    install(SECOND, handover, List.of(current));
    assertThrows(ClaimDesign.Refusal.class, this::read);
    install(SECOND, handover, List.of(prior.withUntil(2), current));
    inverse(handover);
    install(THIRD, visible, List.of(prior.withUntil(2), current));
    assertThrows(ClaimDesign.Refusal.class, this::read);
  }

  /// A long sequence of equal handovers needs one bit per numerical record, even though each
  /// receipt has its own contribution and predecessor. Check the allocation before the final scan.
  @Test
  void matchesRetirementsDuringReplayWithOneBitPerRecord() throws IOException {
    elements = Map.of("gone.b", 1, "gone.c", 2);
    var rows = new ArrayList<HistoryRow>();
    var records = new ArrayList<IndexRecord>();
    var before = Optional.<State>empty();
    for (int number = 1; number <= 128; number++) {
      var id = String.format(Locale.ROOT, "r-%012d", number);
      var owner = new Owner(number % 2 == 1 ? "gone.b" : "gone.c", BODY);
      var setter =
          new Setter(owner.element(), PlanData.STONE, Optional.of(owner), Standing.STRUCTURE);
      var claim =
          new Contribution(setter, List.of(P), List.of(), Optional.of(id), Optional.empty());
      var result = new Result(PlanData.STONE, Optional.of(owner), List.of());
      var state =
          new State(PlanData.STONE, List.of(claim), result, Optional.empty(), Optional.empty());
      var row = new HistoryRow(P, before, Optional.of(state));
      receipt(id, "gone", "done", row);
      rows.add(row);
      var span = IndexRecord.live(Coordinates.toSync(P), 1, elements.get(owner.element()), number);
      records.add(number == 128 ? span : span.withUntil(number + 1));
      before = row.after();
    }
    var last = before.orElseThrow();
    install(last.claims().getFirst().source().orElseThrow(), last, records);
    assertEquals(Map.of(P, last), read());
    try (var _ = IndexFiles.planningLock(world)) {
      var receipts =
          ((Reading.Accepted<List<StoredReceipt>>) new ReceiptStore(world).read()).value();
      var index = ((Reading.Accepted<IndexView>) IndexReader.shared(world, receipts)).value();
      var replay = new ClaimOwnership(index, ROLES, "ownership/", "gone");
      for (int i = 0; i < rows.size(); i++) replay.advance(DIMENSION, receipts.get(i), rows.get(i));
      assertEquals(records.size(), replay.retirementBits());
      replay.check(Map.of(DIMENSION, Map.of(P, last)));
    }
  }

  /// A successful inverse restores the earlier numerical record and the exact contribution set.
  private void inverse(State after) throws IOException {
    inverse(after, "amber");
  }

  /// The inverse belongs to the assembly that made the original change.
  private void inverse(State after, String assembly) throws IOException {
    var second = entries.resolve(SECOND).resolve("receipt.json");
    var target = fields(Files.readAllBytes(second));
    target.put("state", new JsonString("rolled_back"));
    Files.write(second, CanonicalJson.write(new JsonObject(target)));
    receipt(THIRD, assembly, "done", new HistoryRow(P, Optional.of(after), Optional.of(visible)));
    var third = entries.resolve(THIRD).resolve("receipt.json");
    var inverse = fields(Files.readAllBytes(third));
    inverse.remove("confirm_chunks");
    inverse.put("kind", new JsonString("rollback"));
    inverse.put("rolls_back", new JsonString(SECOND));
    Files.write(third, CanonicalJson.write(new JsonObject(inverse)));
    install(THIRD, visible, List.of(IndexRecord.live(Coordinates.toSync(P), 1, 1, 1)));
    assertEquals(Map.of(P, visible), read());
    install(THIRD, hidden, List.of(IndexRecord.live(Coordinates.toSync(P), 1, 1, 1)));
    assertThrows(ClaimDesign.Refusal.class, this::read);
  }

  /// An ownerless clear can be the only remaining state in a chunk with no numerical records.
  @Test
  void readsAnOwnerlessClaimWithoutANumericalChunk() throws IOException {
    var clear = new Setter("amber.a", PlanData.AIR, Optional.empty(), Standing.AIR);
    var air = new Contribution(clear, List.of(P), List.of(), Optional.of(FIRST), Optional.empty());
    var result = new Result(PlanData.AIR, Optional.empty(), List.of());
    var state = new State(PlanData.AIR, List.of(air), result, Optional.empty(), Optional.empty());
    receipt(FIRST, "amber", "done", new HistoryRow(P, Optional.empty(), Optional.of(state)));
    Files.delete(entries.resolve(SECOND).resolve("claims.json"));
    Files.delete(entries.resolve(SECOND).resolve("receipt.json"));
    Files.delete(entries.resolve(SECOND));
    install(FIRST, state, List.of());
    assertEquals(Map.of(P, state), read());
    // The clear has no role, even though the permanent role table still names test:body.
    lockComponent("fixture.test");
    assertTrue(
        new ComponentRemover(world).remove(List.of("fixture.test")) instanceof Outcome.Done<?>);
  }

  /// An earlier receipt records the visible owner without a complete contribution set.
  private State earlierOwner() throws IOException {
    return earlierOwner(FIRST);
  }

  /// Use the original receipt number in the incomplete state and in its numerical span.
  private State earlierOwner(String id) throws IOException {
    var old = entries.resolve(id).resolve("receipt.json");
    var fields = fields(Files.readAllBytes(old));
    fields.remove("features");
    fields.remove("claims");
    fields.put("assembly", new JsonString("gone"));
    Files.delete(entries.resolve(id).resolve("claims.json"));
    Files.write(old, CanonicalJson.write(new JsonObject(fields)));
    sent(id, PlanData.AIR, PlanData.STONE);
    return new State(PlanData.AIR, List.of(), visible.result(), Optional.of(id), Optional.empty());
  }

  /// The sole live owner is at P. The failed ordinary request touches a different chunk, so
  /// replaying its evidence alone leaves the activation boundary empty.
  private void earlierFailure(String dimension, long written, Position skipped) throws IOException {
    var earlier = earlierOwner();
    earlierOwner(SECOND);
    var directory = entries.resolve(SECOND);
    var file = directory.resolve("receipt.json");
    var metadata = fields(Files.readAllBytes(file));
    var key = ((JsonString) metadata.get("plan_id")).value() + ":" + SECOND;
    var at = Coordinates.toSync(new Position(256, 1, 1));
    var request =
        new TransactionRequest(
            key,
            dimension,
            10,
            Map.of(),
            List.of(List.of(new Cell(at, PlanData.STONE, PlanData.AIR))));
    var bytes = request.toBytes();
    Files.write(directory.resolve("request.json"), bytes);
    var print = Fingerprint.of(bytes).text();
    var failure = new Failure(FailureCode.STOPPED, "stopped", List.of(), 0);
    var progress = new Progress.Failed(failure, 3, List.of(Coordinates.toSync(skipped)));
    var answer =
        new TransactionState(
            key, new TransactionState.Request.Recorded(print), 1, written, progress);
    metadata.remove("index");
    metadata.put("state", new JsonString("failed"));
    metadata.put("request", new JsonString(print));
    metadata.put("result", ((ReadResult.Accepted) CanonicalJson.read(answer.toBytes())).value());
    Files.write(file, CanonicalJson.write(new JsonObject(metadata)));
    installEarlierOwner(earlier);
  }

  /// The failure remains mandatory even when its only surviving neighbor lies outside selection.
  private void rejectsEarlierFailure(long written, Position skipped, String reason)
      throws IOException {
    earlierFailure(DIMENSION, written, skipped);
    var full = assertThrows(ClaimDesign.Refusal.class, this::read);
    assertTrue(full.getMessage().contains(reason), full.getMessage());
    try (var _ = IndexFiles.planningLock(world)) {
      var inventory = inventory();
      var heads = HistoryInventory.project(world, inventory.index(), inventory.receipts()).heads();
      var seeds = ClaimHistory.failedChunks(world, inventory.index(), inventory.receipts());
      var failure =
          assertThrows(ClaimDesign.Refusal.class, () -> selected(inventory, heads, seeds));
      assertEquals(full.getMessage(), failure.getMessage());
    }
  }

  @Test
  void rejectsAnEarlierFailureWithMoreSkippedRestorationsThanWrites() throws IOException {
    rejectsEarlierFailure(0, new Position(256, 1, 1), "invalid skipped restoration count");
  }

  @Test
  void rejectsAnEarlierFailureWithASkippedCellOutsideItsRequest() throws IOException {
    rejectsEarlierFailure(1, new Position(257, 1, 1), "skipped restoration outside the request");
  }

  /// A valid protocol dimension with an empty segment cannot identify an ownership directory.
  @Test
  void namesTheFailedRequestWithAnUnrepresentableChunkPath() throws IOException {
    earlierFailure("test:a//b", 1, new Position(256, 1, 1));
    try (var _ = IndexFiles.planningLock(world)) {
      var inventory = inventory();
      var failure =
          assertThrows(
              ClaimDesign.Refusal.class,
              () -> ClaimHistory.failedChunks(world, inventory.index(), inventory.receipts()));
      assertTrue(failure.getMessage().contains("AE4407"));
      assertTrue(failure.getMessage().contains(SECOND + "/request.json"));
    }
  }

  /// The first ordinary request is disconnected. The second still establishes the original and the
  /// numerical span at activation, before the first shared refresh.
  @Test
  void preservesTheActivationBoundaryAcrossAnOmittedOrdinaryReceipt() throws IOException {
    earlierOwner();
    var far = new Position(256, 1, 1);
    sent(FIRST, List.of(List.of(new Cell(Coordinates.toSync(far), PlanData.STONE, PlanData.AIR))));
    var earlier = earlierOwner(SECOND);
    var old = visible.claims().getFirst();
    var updated =
        new Contribution(old.setter(), old.unit(), old.supports(), Optional.of(THIRD), old.place());
    var refreshed =
        new State(
            PlanData.AIR, List.of(updated), visible.result(), Optional.empty(), Optional.of(THIRD));
    receipt(THIRD, "gone", "done", new HistoryRow(P, Optional.of(earlier), Optional.of(refreshed)));
    install(THIRD, refreshed, List.of(IndexRecord.live(Coordinates.toSync(P), 1, 1, 2)));
    assertEquals(Map.of(P, refreshed), read());
    assertEquals(Map.of(P, refreshed), selected());
    try (var _ = IndexFiles.planningLock(world)) {
      var checked =
          HistoryReads.planning(world, () -> PlanningHistory.open(world).select(Set.of(P)));
      assertEquals(Map.of(P, refreshed), checked.states());
      assertEquals(
          List.of(SECOND, THIRD), checked.receipts().stream().map(StoredReceipt::id).toList());
    }
  }

  @Test
  void acceptsAnEarlierOwnerAtTheActivationBoundary() throws IOException {
    var earlier = earlierOwner();
    var second = entries.resolve(SECOND);
    Files.delete(second.resolve("claims.json"));
    Files.delete(second.resolve("receipt.json"));
    Files.delete(second);
    installEarlierOwner(earlier);
    assertEquals(Map.of(P, earlier), read());
    selectGone();
    assertEquals(1, accept(FileDurability.SYSTEM).accepted().accepted());
    assertEquals(Map.of(), read());
  }

  /// The last ordinary receipt binds the manifest before activation added companions and links.
  private void installEarlierOwner(State earlier) throws IOException {
    install(FIRST, earlier, List.of(IndexRecord.live(Coordinates.toSync(P), 1, 1, 1)));
    var manifest = fields(Files.readAllBytes(ownership.resolve("manifest.json")));
    manifest.remove("claims");
    manifest.remove("features");
    manifest.remove("heads");
    manifest.remove("last");
    var receipt = entries.resolve(FIRST).resolve("receipt.json");
    var fields = fields(Files.readAllBytes(receipt));
    var print = Fingerprint.of(CanonicalJson.write(new JsonObject(manifest))).text();
    fields.put("index", new JsonObject(Map.of("after", new JsonString(print))));
    Files.write(receipt, CanonicalJson.write(new JsonObject(fields)));
  }

  @Test
  void acceptanceKeepsARefreshMarkerAndUsesTheObservedOriginal() throws IOException {
    earlierOwner();
    sent(FIRST, PlanData.DIRT, PlanData.STONE);
    var earlier =
        new State(PlanData.DIRT, List.of(), visible.result(), Optional.of(FIRST), Optional.empty());
    var old = visible.claims().getFirst();
    var updated =
        new Contribution(
            old.setter(), old.unit(), old.supports(), Optional.of(SECOND), old.place());
    var refreshed =
        new State(
            PlanData.DIRT,
            List.of(updated),
            visible.result(),
            Optional.empty(),
            Optional.of(SECOND));
    receipt(
        SECOND, "gone", "done", new HistoryRow(P, Optional.of(earlier), Optional.of(refreshed)));
    install(SECOND, refreshed, List.of(IndexRecord.live(Coordinates.toSync(P), 1, 1, 1)));
    selectGone();
    assertEquals(1, accept(FileDurability.SYSTEM).accepted().accepted());
    var empty =
        new State(
            PlanData.AIR,
            List.of(),
            new Result(PlanData.AIR, Optional.empty(), List.of()),
            Optional.empty(),
            Optional.of(SECOND));
    assertEquals(Map.of(P, empty), read());
    assertEquals(Map.of(P, empty), selected());
    assertFalse(Files.exists(ownership.resolve(CHUNK.path())));
    assertTrue(Files.exists(ownership.resolve(CHUNK.claimsPath())));
  }

  /// A release during refresh restores the original but must retain the empty boundary marker.
  @Test
  void preservesTheEmptyRefreshBoundaryAfterReleasingTheEarlierOwner() throws IOException {
    String assembly = "gone";
    var earlier = earlierOwner();
    var empty =
        new State(
            PlanData.AIR,
            List.of(),
            new Result(PlanData.AIR, Optional.empty(), List.of()),
            Optional.empty(),
            Optional.of(SECOND));
    receipt(SECOND, assembly, "done", new HistoryRow(P, Optional.of(earlier), Optional.of(empty)));
    sent(SECOND, PlanData.STONE, PlanData.AIR);
    var retired = IndexRecord.live(Coordinates.toSync(P), 1, 1, 1).withUntil(2);
    install(SECOND, empty, List.of(retired));
    assertEquals(Map.of(P, empty), read());
    install(SECOND, empty, List.of(retired.withUntil(0)));
    assertThrows(ClaimDesign.Refusal.class, this::read);
    install(SECOND, empty, List.of(retired));
    var blocked = (SharedRollback.Blocked) rollback(FIRST);
    assertEquals(
        List.of(
            new SharedRollback.Blocker(
                SECOND, "gone", DIMENSION, P, SharedRollback.Cause.WRITE, false),
            new SharedRollback.Blocker(
                SECOND, "gone", DIMENSION, P, SharedRollback.Cause.REFRESH, false)),
        blocked.blockers());
    var ready = (SharedRollback.Ready) rollback(SECOND);
    assertEquals(
        List.of(new HistoryRow(P, Optional.of(empty), Optional.of(earlier))),
        ClaimFiles.readReceipt(IDENTITY, assembly, ROLES, ready.inverse(Set.of())));
    var refresh = entries.resolve(SECOND).resolve("receipt.json");
    var original = fields(Files.readAllBytes(refresh));
    original.put("state", new JsonString("rolled_back"));
    Files.write(refresh, CanonicalJson.write(new JsonObject(original)));
    receipt(THIRD, assembly, "done", new HistoryRow(P, Optional.of(empty), Optional.of(earlier)));
    var reverse = entries.resolve(THIRD).resolve("receipt.json");
    var inverse = fields(Files.readAllBytes(reverse));
    inverse.put("kind", new JsonString("rollback"));
    inverse.put("rolls_back", new JsonString(SECOND));
    Files.write(reverse, CanonicalJson.write(new JsonObject(inverse)));
    sent(THIRD, PlanData.AIR, PlanData.STONE);
    install(THIRD, earlier, List.of(IndexRecord.live(Coordinates.toSync(P), 1, 1, 1)));
    var boundary = (SharedRollback.Blocked) rollback(FIRST);
    assertEquals(
        List.of(
            new SharedRollback.Blocker(
                SECOND, "gone", DIMENSION, P, SharedRollback.Cause.REFRESH, true)),
        boundary.blockers());
    assertEquals(Optional.empty(), boundary.firstToUndo());
    Files.delete(ownership.resolve(CHUNK.claimsPath()));
    assertThrows(ClaimDesign.Refusal.class, this::read);
  }

  /// Supply a checked single-cell request and its matching recorded result.
  private void sent(String id, Content before, Content after) throws IOException {
    sent(id, List.of(List.of(new Cell(Coordinates.toSync(P), before, after))));
  }

  /// A higher stage matters even when its own writes are outside the target footprint.
  @Test
  void includesLaterStagesAndRecordedSupports() throws IOException {
    visible =
        new State(
            PlanData.AIR, visible.claims(), visible.result(), Optional.empty(), Optional.empty());
    hidden =
        new State(
            PlanData.AIR, hidden.claims(), hidden.result(), Optional.empty(), Optional.empty());
    receipt(FIRST, "gone", "done", new HistoryRow(P, Optional.empty(), Optional.of(visible)));
    sent(FIRST, PlanData.AIR, PlanData.STONE);
    receipt(SECOND, "amber", "done", new HistoryRow(P, Optional.of(visible), Optional.of(hidden)));
    var q = new Position(1, 2, 1);
    var clear = new Setter("gone.a", PlanData.AIR, Optional.empty(), Standing.AIR);
    var later =
        new State(
            PlanData.STONE,
            List.of(
                new Contribution(
                    clear, List.of(q), List.of(), Optional.of(THIRD), Optional.empty())),
            new Result(PlanData.AIR, Optional.empty(), List.of()),
            Optional.empty(),
            Optional.empty());
    receipt(THIRD, "gone", "done", new HistoryRow(q, Optional.empty(), Optional.of(later)));
    sent(THIRD, List.of(List.of(new Cell(Coordinates.toSync(q), PlanData.STONE, PlanData.AIR))));
    var file = entries.resolve(THIRD).resolve("receipt.json");
    var metadata = fields(Files.readAllBytes(file));
    metadata.put("stage", new JsonInteger(1));
    metadata.put(
        "supports",
        new JsonArray(
            List.of(
                new JsonArray(
                    List.of(new JsonInteger(1), new JsonInteger(1), new JsonInteger(1))))));
    Files.write(file, CanonicalJson.write(new JsonObject(metadata)));
    var first = entries.resolve(FIRST).resolve("receipt.json");
    var original = fields(Files.readAllBytes(first));
    original.put("stage", new JsonInteger(0));
    Files.write(first, CanonicalJson.write(new JsonObject(original)));
    install(
        THIRD,
        List.of(new ChunkRow(P, hidden), new ChunkRow(q, later)),
        List.of(IndexRecord.live(Coordinates.toSync(P), 1, 1, 1)));
    var blocked = (SharedRollback.Blocked) rollback(FIRST);
    assertEquals(
        List.of(
            new SharedRollback.Blocker(
                SECOND, "amber", DIMENSION, P, SharedRollback.Cause.CLAIM, false),
            new SharedRollback.Blocker(
                THIRD, "gone", DIMENSION, P, SharedRollback.Cause.SUPPORT, false),
            new SharedRollback.Blocker(
                THIRD, "gone", DIMENSION, q, SharedRollback.Cause.LATER_STAGE, false)),
        blocked.blockers());
  }

  /// Keep one unit per position for a partial reversal fixture.
  private void sent(String id, List<List<Cell>> units) throws IOException {
    var directory = entries.resolve(id);
    var file = directory.resolve("receipt.json");
    var fields = fields(Files.readAllBytes(file));
    var key = ((JsonString) fields.get("plan_id")).value() + ":" + id;
    var request = new TransactionRequest(key, DIMENSION, 10, Map.of(), units);
    var bytes = request.toBytes();
    Files.write(directory.resolve("request.json"), bytes);
    String print = Fingerprint.of(bytes).text();
    var answer =
        new TransactionState(
            key,
            new TransactionState.Request.Recorded(print),
            units.size(),
            units.size(),
            new Progress.Done(3));
    fields.remove("dimension");
    fields.remove("confirm_chunks");
    if (fields.get("kind").equals(new JsonString("apply"))) {
      var order = new ArrayList<JsonValue>();
      for (int i = units.size() - 1; i >= 0; i--) order.add(new JsonInteger(i));
      fields.put("rollback_order", new JsonArray(order));
    }
    fields.put("request", new JsonString(print));
    fields.put("result", ((ReadResult.Accepted) CanonicalJson.read(answer.toBytes())).value());
    Files.write(file, CanonicalJson.write(new JsonObject(fields)));
  }

  /// The support and dependent occupy independent request units.
  private SharedRollback.Ready twoUnits(Position q, State atQ) throws IOException {
    var atP =
        new State(
            PlanData.AIR, visible.claims(), visible.result(), Optional.empty(), Optional.empty());
    var first = entries.resolve(FIRST);
    var rows =
        List.of(
            new HistoryRow(P, Optional.empty(), Optional.of(atP)),
            new HistoryRow(q, Optional.empty(), Optional.of(atQ)));
    var claims = ClaimFiles.writeReceipt(IDENTITY, "gone", ROLES, rows);
    Files.write(first.resolve("claims.json"), claims);
    var target = fields(Files.readAllBytes(first.resolve("receipt.json")));
    target.put("claims", new JsonString(Fingerprint.of(claims).text()));
    Files.write(first.resolve("receipt.json"), CanonicalJson.write(new JsonObject(target)));
    sent(
        FIRST,
        List.of(
            List.of(new Cell(Coordinates.toSync(P), PlanData.AIR, PlanData.STONE)),
            List.of(new Cell(Coordinates.toSync(q), PlanData.AIR, PlanData.STONE))));
    Files.delete(entries.resolve(SECOND).resolve("claims.json"));
    Files.delete(entries.resolve(SECOND).resolve("receipt.json"));
    Files.delete(entries.resolve(SECOND));
    install(
        FIRST,
        List.of(new ChunkRow(P, atP), new ChunkRow(q, atQ)),
        List.of(
            IndexRecord.live(Coordinates.toSync(P), 1, 1, 1),
            IndexRecord.live(Coordinates.toSync(q), 1, 1, 1)));
    return (SharedRollback.Ready) rollback(FIRST);
  }

  /// A partial inverse leaves only the explicitly skipped unit in the surviving companion.
  @Test
  void retainsTheSkippedUnitOfAPartialInverse() throws IOException {
    var q = new Position(2, 1, 1);
    var setter = visible.claims().getFirst().setter();
    var atQ =
        new State(
            PlanData.AIR,
            List.of(
                new Contribution(
                    setter, List.of(q), List.of(), Optional.of(FIRST), Optional.empty())),
            visible.result(),
            Optional.empty(),
            Optional.empty());
    var ready = twoUnits(q, atQ);
    var refused =
        assertThrows(
            ClaimDesign.Refusal.class,
            () -> SharedRollback.offline(world, FIRST, FileDurability.SYSTEM));
    assertTrue(refused.getMessage().contains("index-only"));
    assertFalse(Files.exists(entries.resolve(SECOND)));
    var reversed = new HistoryRow(q, Optional.of(atQ), Optional.empty());
    assertEquals(
        List.of(reversed),
        ClaimFiles.readReceipt(IDENTITY, "gone", ROLES, ready.inverse(Set.of(P))));
    assertEquals(
        List.of(), ClaimFiles.readReceipt(IDENTITY, "gone", ROLES, ready.inverse(Set.of(P, q))));
    var atP = read().get(P);
    partialInverse(reversed, P, atP);
    assertEquals(Map.of(P, atP), read());
    assertEquals(Map.of(P, atP), selected());
  }

  /// A recorded rollback cannot strand a skipped dependent by restoring its support to air.
  @Test
  void rejectsAnUnsafePartialInverseDuringPreparationAndReplay() throws IOException {
    var q = new Position(1, 2, 1);
    var setter = visible.claims().getFirst().setter();
    var atQ =
        new State(
            PlanData.AIR,
            List.of(
                new Contribution(
                    setter, List.of(q), List.of(P), Optional.of(FIRST), Optional.empty())),
            visible.result(),
            Optional.empty(),
            Optional.empty());
    var ready = twoUnits(q, atQ);
    var error = assertThrows(ClaimDesign.Refusal.class, () -> ready.inverse(Set.of(q)));
    assertTrue(error.getMessage().contains("Unproved support"));
    var atP = read().get(P);
    partialInverse(new HistoryRow(P, Optional.of(atP), Optional.empty()), q, atQ);
    var refused = assertThrows(ClaimDesign.Refusal.class, this::read);
    assertTrue(refused.getMessage().contains("Unproved support"));
  }

  /// Supply a complete, fingerprinted inverse with one skipped position.
  private void partialInverse(HistoryRow reversed, Position left, State retained)
      throws IOException {
    var first = entries.resolve(FIRST);
    var metadata = fields(Files.readAllBytes(first.resolve("receipt.json")));
    metadata.put("state", new JsonString("rolled_back"));
    Files.write(first.resolve("receipt.json"), CanonicalJson.write(new JsonObject(metadata)));
    receipt(SECOND, "gone", "done", reversed);
    var second = entries.resolve(SECOND).resolve("receipt.json");
    var inverse = fields(Files.readAllBytes(second));
    inverse.remove("confirm_chunks");
    inverse.put("kind", new JsonString("rollback"));
    inverse.put("rolls_back", new JsonString(FIRST));
    inverse.put(
        "left",
        new JsonArray(
            List.of(
                new JsonObject(
                    Map.of(
                        "at",
                            new JsonArray(
                                List.of(
                                    new JsonInteger(left.x()),
                                    new JsonInteger(left.y()),
                                    new JsonInteger(left.z()))),
                        "cause", new JsonString("changed"))))));
    Files.write(second, CanonicalJson.write(new JsonObject(inverse)));
    sent(
        SECOND,
        List.of(
            List.of(new Cell(Coordinates.toSync(reversed.at()), PlanData.STONE, PlanData.AIR))));
    install(
        SECOND,
        List.of(new ChunkRow(left, retained)),
        List.of(IndexRecord.live(Coordinates.toSync(left), 1, 1, 1)));
  }

  /// Changing a claim file and updating its digest cannot change its enclosing identity or role.
  @Test
  void refusesRehashedReceiptWithAnotherAssemblyOrRole() throws IOException {
    var directory = entries.resolve(SECOND);
    var companion = directory.resolve("claims.json");
    var receipt = directory.resolve("receipt.json");
    var original = Files.readString(companion);
    for (var bad :
        List.of(
            original.replace("\"assembly\":\"amber\"", "\"assembly\":\"blue\""),
            original.replace("\"class\":\"body\"", "\"class\":\"earth\""),
            original.replace("\"unit\":null", "\"unit\":[[1,1,1]]"))) {
      Files.writeString(companion, bad);
      var metadata = fields(Files.readAllBytes(receipt));
      metadata.put("claims", new JsonString(Fingerprint.of(Files.readAllBytes(companion)).text()));
      Files.write(receipt, CanonicalJson.write(new JsonObject(metadata)));
      assertThrows(ClaimDesign.Refusal.class, this::read);
    }
  }

  @Test
  void refusesMissingOrDamagedCompanions() throws IOException {
    var file = ownership.resolve(CHUNK.claimsPath());
    Files.writeString(file, "{}");
    assertTrue(
        assertThrows(ClaimDesign.Refusal.class, this::read).getMessage().contains("fingerprint"));
    Files.delete(file);
    assertThrows(ClaimDesign.Refusal.class, this::read);
  }

  @Test
  void refusesRehashedLossOfHiddenClaimOrVisibleOwner() throws IOException {
    var live = IndexRecord.live(Coordinates.toSync(P), 1, 1, 1);
    install(SECOND, visible, List.of(live));
    assertThrows(ClaimDesign.Refusal.class, this::read);
    install(SECOND, hidden, List.of());
    assertThrows(ClaimDesign.Refusal.class, this::read);
    install(SECOND, hidden, List.of(IndexRecord.live(Coordinates.toSync(P), 1, 2, 1)));
    assertThrows(ClaimDesign.Refusal.class, this::read);
    install(SECOND, hidden, List.of(IndexRecord.live(Coordinates.toSync(P), 1, 1, 2)));
    assertThrows(ClaimDesign.Refusal.class, this::read);
  }

  /// Reapplying an identical setter cannot give it a new source.
  @Test
  void rejectsAnUnchangedClaimWithANewSource() throws IOException {
    var air = hidden.claims().getFirst();
    var renewed =
        new Contribution(air.setter(), air.unit(), air.supports(), Optional.of(THIRD), air.place());
    var changed =
        new State(
            hidden.original(),
            List.of(renewed, hidden.claims().getLast()),
            hidden.result(),
            Optional.empty(),
            Optional.empty());
    receipt(THIRD, "amber", "done", new HistoryRow(P, Optional.of(hidden), Optional.of(changed)));
    install(THIRD, changed, List.of(IndexRecord.live(Coordinates.toSync(P), 1, 1, 1)));
    assertTrue(
        assertThrows(ClaimDesign.Refusal.class, this::read)
            .getMessage()
            .contains("changed the source of an unchanged recorded element"));
  }

  /// A sole contribution must produce the content recorded by the index-only receipt.
  @Test
  void rejectsAFabricatedVisibleResult() throws IOException {
    var directory = entries.resolve(FIRST);
    var file = directory.resolve("claims.json");
    var changed = Files.readString(file).replaceFirst("minecraft:stone", "minecraft:dirt");
    Files.writeString(file, changed);
    var receipt = directory.resolve("receipt.json");
    var metadata = fields(Files.readAllBytes(receipt));
    metadata.put("claims", new JsonString(Fingerprint.of(Files.readAllBytes(file)).text()));
    Files.write(receipt, CanonicalJson.write(new JsonObject(metadata)));
    assertThrows(ClaimDesign.Refusal.class, this::read);
  }

  /// Consistent fingerprints, spans and contents cannot make a weaker setter the winner.
  @Test
  void rejectsARehashedLowerStandingWinner() throws IOException {
    var owner = new Owner("amber.a", BODY);
    var setter = new Setter(owner.element(), PlanData.STONE, Optional.of(owner), Standing.ENVELOPE);
    var claim =
        new Contribution(setter, List.of(P), List.of(), Optional.of(SECOND), Optional.empty());
    var result = new Result(PlanData.STONE, Optional.of(owner), List.of());
    var changed =
        new State(
            PlanData.STONE,
            List.of(claim, visible.claims().getFirst()),
            result,
            Optional.empty(),
            Optional.empty());
    var valid =
        new State(
            PlanData.STONE, changed.claims(), visible.result(), Optional.empty(), Optional.empty());
    receipt(SECOND, "amber", "done", new HistoryRow(P, Optional.of(visible), Optional.of(valid)));
    var prior = IndexRecord.live(Coordinates.toSync(P), 1, 1, 1);
    install(SECOND, valid, List.of(prior));
    assertEquals(Map.of(P, valid), read());
    var current = IndexRecord.live(Coordinates.toSync(P), 1, 2, 2);
    install(SECOND, valid, List.of(prior.withUntil(2), current));
    var file = entries.resolve(SECOND).resolve("claims.json");
    var bytes =
        Files.readString(file)
            .replaceFirst(
                "\"owner\":\\{\"element\":\"gone.b\"", "\"owner\":{\"element\":\"amber.a\"");
    Files.writeString(file, bytes);
    var receipt = entries.resolve(SECOND).resolve("receipt.json");
    var metadata = fields(Files.readAllBytes(receipt));
    metadata.put("claims", new JsonString(Fingerprint.of(Files.readAllBytes(file)).text()));
    Files.write(receipt, CanonicalJson.write(new JsonObject(metadata)));
    var companion = ownership.resolve(CHUNK.claimsPath());
    Files.writeString(
        companion,
        Files.readString(companion)
            .replace("\"owner\":{\"element\":\"gone.b\"", "\"owner\":{\"element\":\"amber.a\""));
    var manifest = ownership.resolve("manifest.json");
    var table = fields(Files.readAllBytes(manifest));
    table.put(
        "claims",
        new JsonObject(
            Map.of(
                CHUNK.claimsPath(),
                new JsonString(Fingerprint.of(Files.readAllBytes(companion)).text()))));
    Files.write(manifest, CanonicalJson.write(new JsonObject(table)));
    metadata.put(
        "index",
        new JsonObject(
            Map.of("after", new JsonString(Fingerprint.of(Files.readAllBytes(manifest)).text()))));
    Files.write(receipt, CanonicalJson.write(new JsonObject(metadata)));
    assertTrue(
        assertThrows(ClaimDesign.Refusal.class, this::read)
            .getMessage()
            .contains("lower standing"));
  }

  @Test
  void refusesARehashedBrokenChainAndAChangedOriginal() throws IOException {
    var changed =
        new State(
            PlanData.DIRT, visible.claims(), visible.result(), Optional.empty(), Optional.empty());
    receipt(SECOND, "amber", "done", new HistoryRow(P, Optional.of(changed), Optional.of(hidden)));
    install(SECOND, hidden, List.of(IndexRecord.live(Coordinates.toSync(P), 1, 1, 1)));
    assertTrue(
        assertThrows(ClaimDesign.Refusal.class, this::read)
            .getMessage()
            .contains("applied changes disagree"));
    receipt(SECOND, "amber", "done", new HistoryRow(P, Optional.of(visible), Optional.of(changed)));
    install(SECOND, changed, List.of(IndexRecord.live(Coordinates.toSync(P), 1, 1, 1)));
    assertTrue(
        assertThrows(ClaimDesign.Refusal.class, this::read)
            .getMessage()
            .contains("changed original"));
  }
}
