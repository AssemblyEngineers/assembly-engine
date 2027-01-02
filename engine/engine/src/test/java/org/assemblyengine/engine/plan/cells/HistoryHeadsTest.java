package org.assemblyengine.engine.plan.cells;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.conversion.evidence.HistoryReads;
import org.assemblyengine.engine.conversion.evidence.PhysicalHistoryReads;
import org.assemblyengine.engine.index.Chunk;
import org.assemblyengine.engine.index.ChunkFile;
import org.assemblyengine.engine.index.IndexAcceptance;
import org.assemblyengine.engine.index.IndexFiles;
import org.assemblyengine.engine.index.IndexManifest;
import org.assemblyengine.engine.index.IndexReader;
import org.assemblyengine.engine.index.IndexRecord;
import org.assemblyengine.engine.index.IndexView;
import org.assemblyengine.engine.language.OpenedWorld;
import org.assemblyengine.engine.plan.PlanData;
import org.assemblyengine.engine.plan.compose.PlanCell.Role;
import org.assemblyengine.engine.reader.Abort;
import org.assemblyengine.engine.reader.Reading;
import org.assemblyengine.engine.receipt.ReceiptStore;
import org.assemblyengine.engine.receipt.RequestMasks;
import org.assemblyengine.engine.receipt.StoredReceipt;
import org.assemblyengine.engine.store.FileDurability;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Position;
import org.assemblyengine.sync.protocol.Progress;
import org.assemblyengine.sync.protocol.TransactionState;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Check the exact canonical records against the independent history fixtures.
class HistoryHeadsTest {
  private static final String FIRST = "r-000000000001";
  private static final String SECOND = "r-000000000002";
  private static final String DIMENSION = "minecraft:overworld";
  private static final String PRINT = "sha256:" + "0".repeat(64);
  private static final Map<String, Role> ROLES =
      Map.of("test:soil", new Role("test:soil", "earth", false));
  @TempDir Path root;
  private Path entries;
  private List<String> fixture;
  private ReceiptStore store;
  private HistoryHeads heads;
  private OpenedWorld world;

  @BeforeEach
  void setup() throws IOException {
    Files.writeString(root.resolve("world.ae"), "world hall { format = 2 language = 1 }");
    var assembly = Files.createDirectories(root.resolve("amber"));
    Files.writeString(
        assembly.resolve("assembly.ae"),
        "assembly amber { dimension = \"minecraft:overworld\" bounds = { min = [0,0,0] max = [15,15,15] } }");
    var directory = Files.createDirectories(root.resolve(".ae-world"));
    Files.writeString(
        directory.resolve("format.json"),
        "{\"features\":[\"shared_claims\"],\"format\":2,\"world\":\"hall\"}");
    world = OpenedWorld.readAssembly(root, "amber");
    store = new ReceiptStore(world);
    heads = new HistoryHeads(world, ROLES);
    entries = Files.createDirectories(directory.resolve("history/entries"));
    fixture = lines("heads");
  }

  private static List<String> lines(String name) throws IOException {
    return Files.readAllLines(
        Path.of(System.getProperty("assembly.fixtureRoot"), "shared-claims", name + ".jsonl"));
  }

  private List<StoredReceipt> checked() throws IOException {
    return switch (store.read()) {
      case Reading.Accepted<List<StoredReceipt>> accepted -> accepted.value();
      case Reading.Refused<List<StoredReceipt>> refused ->
          throw new AssertionError(refused.refusal());
    };
  }

  private HistoryHead apply() throws IOException {
    return heads.receipt(checked().getFirst(), HistoryHeads.Transition.APPLY).orElseThrow();
  }

  private void first() throws IOException {
    var directory = Files.createDirectories(entries.resolve(FIRST));
    Files.writeString(directory.resolve("request.json"), fixture.getFirst());
    Files.writeString(directory.resolve("receipt.json"), fixture.get(1));
    Files.writeString(directory.resolve("claims.json"), lines("first").get(1));
  }

  /// Use the final acceptance boundary. Its retired record has no remaining numerical or companion
  /// file, but both changes must still be read and checked.
  private Path accepted() throws IOException {
    first();
    var index = world.store().resolve("ownership");
    Files.createDirectories(index.resolve("accepted"));
    Files.createDirectories(index.resolve("heads"));
    Files.writeString(index.resolve(IndexAcceptance.path(1)), fixture.get(5));
    Files.writeString(index.resolve("heads/" + FIRST + ".json"), fixture.get(2));
    Files.writeString(index.resolve("heads/a-000000000001.json"), fixture.get(6));
    Files.writeString(index.resolve("manifest.json"), fixture.get(7));
    return index;
  }

  private List<HistoryHead> inventory() throws IOException {
    try (var _ = IndexFiles.planningLock(world)) {
      return HistoryInventory.read(world, Map.of());
    }
  }

  private HistoryInventory.Planning planning(List<Path> reads) throws IOException {
    try (var _ = IndexFiles.planningLock(world)) {
      return PhysicalHistoryReads.observe(
          reads, () -> HistoryReads.planning(world, () -> HistoryInventory.planning(world)));
    }
  }

  @Test
  void checksAnEmptyWorldAndAnAcceptanceWithoutTreatingItAsAReceipt() throws IOException {
    var at = new org.assemblyengine.extension.api.space.Position(1, 1, 1);
    try (var _ = IndexFiles.planningLock(world)) {
      var empty =
          HistoryReads.planning(world, () -> PlanningHistory.open(world).select(Set.of(at)));
      assertTrue(empty.receipts().isEmpty());
      assertTrue(empty.states().isEmpty());
    }
    accepted();
    try (var _ = IndexFiles.planningLock(world)) {
      var checked =
          HistoryReads.planning(world, () -> PlanningHistory.open(world).select(Set.of(at)));
      assertEquals(List.of(FIRST), checked.receipts().stream().map(StoredReceipt::id).toList());
      assertTrue(checked.states().isEmpty());
    }
  }

  @Test
  void keepsRetiredHistoryAfterFullReplayWhenReachingAnEmptyChunk() throws IOException {
    accepted();
    var at = new org.assemblyengine.extension.api.space.Position(256, 1, 1);
    try (var _ = IndexFiles.planningLock(world)) {
      HistoryReads.planning(
          world,
          () -> {
            var history = PlanningHistory.open(world);
            var full = history.full();
            var extended = history.select(Set.of(at));
            assertEquals(List.of(FIRST), full.receipts().stream().map(StoredReceipt::id).toList());
            assertEquals(full.receipts(), extended.receipts());
            assertEquals(
                Set.of(new Chunk(DIMENSION, 0, 0).path(), new Chunk(DIMENSION, 16, 0).path()),
                extended.paths());
            return extended;
          });
    }
  }

  @Test
  void namesTheDamagedRequestWhenSelectingARetiredChange() throws IOException {
    accepted();
    Files.writeString(entries.resolve(FIRST).resolve("request.json"), "{}");
    var at = new org.assemblyengine.extension.api.space.Position(1, 1, 1);
    try (var _ = IndexFiles.planningLock(world)) {
      var refused =
          assertThrows(
              ClaimDesign.Refusal.class,
              () ->
                  HistoryReads.planning(
                      world, () -> PlanningHistory.open(world).select(Set.of(at))));
      assertEquals(Optional.of(store.directory() + "/" + FIRST + "/request.json"), refused.path());
    }
  }

  @Test
  void checksAllMetadataOnceWithoutOpeningSeparateBodies() throws IOException {
    var index = accepted();
    var reads = new ArrayList<Path>();
    var checked = planning(reads);
    assertEquals(
        List.of(FIRST, IndexAcceptance.id(1)),
        checked.heads().stream().map(HistoryHead::id).toList());
    assertEquals(
        List.of(
            entries.resolve(FIRST).resolve("receipt.json"),
            index.resolve(IndexAcceptance.path(1)),
            index.resolve("manifest.json"),
            index.resolve("heads/" + FIRST + ".json"),
            index.resolve("heads/" + IndexAcceptance.id(1) + ".json")),
        reads);
    for (var name : List.of("request.json", "claims.json")) {
      var file = entries.resolve(FIRST).resolve(name);
      var original = Files.readString(file);
      Files.writeString(file, original.replace("minecraft:dirt", "minecraft:gold"));
      reads.clear();
      assertEquals(checked.heads(), planning(reads).heads());
      assertFalse(reads.contains(file));
      refused();
      Files.writeString(file, original);
    }
  }

  @Test
  void checksNumericalAndCompanionFilesEvenBeforeSelection() throws IOException {
    live();
    var index = world.store().resolve("ownership");
    var chunk = Chunk.of(DIMENSION, new Position(1, 1, 1));
    var reads = new ArrayList<Path>();
    var inventory = planning(reads);
    var states = inventory.states().get(DIMENSION);
    assertEquals(
        Set.of(new org.assemblyengine.extension.api.space.Position(1, 1, 1)), states.keySet());
    assertThrows(UnsupportedOperationException.class, states::clear);
    for (var path : List.of(chunk.path(), chunk.claimsPath())) {
      var file = index.resolve(path);
      assertEquals(1, reads.stream().filter(file::equals).count());
      var bytes = Files.readAllBytes(file);
      Files.writeString(file, "damaged");
      assertThrows(ClaimDesign.Refusal.class, () -> planning(new ArrayList<>()));
      Files.write(file, bytes);
    }
  }

  @Test
  void refusesMissingExtraAndLinkedEvidenceWithoutReadingBodies() throws IOException {
    var index = accepted();
    var directory = entries.resolve(FIRST);
    for (var file :
        List.of(
            directory.resolve("request.json"),
            directory.resolve("claims.json"),
            directory.resolve("receipt.json"),
            index.resolve("heads/" + FIRST + ".json"),
            index.resolve(IndexAcceptance.path(1)))) {
      var outside = Files.move(file, root.resolve("outside"));
      var reads = new ArrayList<Path>();
      assertThrows(ClaimDesign.Refusal.class, () -> planning(reads));
      Files.createSymbolicLink(file, outside);
      assertThrows(ClaimDesign.Refusal.class, () -> planning(reads));
      Files.delete(file);
      Files.move(outside, file);
      assertFalse(reads.contains(directory.resolve("request.json")));
      assertFalse(reads.contains(directory.resolve("claims.json")));
    }
    Files.writeString(directory.resolve("extra.json"), "{}");
    assertThrows(ClaimDesign.Refusal.class, () -> planning(new ArrayList<>()));
  }

  @Test
  void refusesDirectoriesInPlaceOfReceiptFilesBeforeReadingContents() throws IOException {
    accepted();
    var entry = entries.resolve(FIRST);
    for (var name : List.of("receipt.json", "request.json", "claims.json", "review.json")) {
      var file = entry.resolve(name);
      var outside = root.resolve("outside");
      if (Files.exists(file)) Files.move(file, outside);
      Files.createDirectory(file);
      var reads = new ArrayList<Path>();
      assertThrows(ClaimDesign.Refusal.class, () -> planning(reads));
      assertTrue(reads.isEmpty());
      Files.delete(file);
      if (Files.exists(outside)) Files.move(outside, file);
    }
  }

  @Test
  void reportsTheFirstIrregularReceiptFileInCodePointOrder() throws IOException {
    accepted();
    var entry = entries.resolve(FIRST);
    for (var name : List.of("request.json", "claims.json")) {
      var file = entry.resolve(name);
      Files.delete(file);
      Files.createDirectory(file);
    }
    var error = assertThrows(ClaimDesign.Refusal.class, () -> planning(new ArrayList<>()));
    assertTrue(error.getMessage().contains(FIRST + "/claims.json is not a regular file"));
  }

  @Test
  void requiresTheConversionInventoryEvenForAnEmptyImportedSequence() throws IOException {
    Files.writeString(
        root.resolve(".ae-world/format.json"),
        "{\"features\":[\"shared_claims\"],\"format\":2,\"legacy\":{\"acceptances\":0,"
            + "\"archive\":\""
            + PRINT
            + "\",\"assembly\":\"amber\",\"manifest\":null,"
            + "\"plans\":{},\"receipts\":0},\"world\":\"hall\"}");
    world = OpenedWorld.readAssembly(root, "amber");
    var error = assertThrows(ClaimDesign.Refusal.class, () -> planning(new ArrayList<>()));
    assertEquals(Optional.of(".ae-world/conversion.json"), error.path());
  }

  @Test
  void refusesReboundHeadsWithInvalidDeclarationsAndPaths() throws IOException {
    var index = accepted();
    var original = fixture.get(2);
    var fingerprint = Fingerprint.of(original.getBytes(UTF_8)).text();
    for (var changed :
        List.of(
            original + "\n",
            original.replace("hall", "other"),
            original.replace("apply", "rollback"),
            original.replace("minecraft:overworld", "minecraft:nether"),
            original.replace("r.0.0/c.0.0.own", "r.0.0/c.00.0.own"),
            original.replace(
                "r.0.0/c.0.0.own", "r.0.0/c.0.0.own\",\"minecraft/overworld/r.0.0/c.0.0.own"),
            original.replace("\"complete\":true", "\"complete\":false"),
            original.replaceFirst("sha256:[0-9a-f]{64}", PRINT),
            original.replaceFirst("\"request\":\"[^\"]+\"", "\"request\":null"),
            original.replaceFirst("\"claims\":\"[^\"]+\"", "\"claims\":null"))) {
      Files.writeString(index.resolve("heads/" + FIRST + ".json"), changed);
      replaceManifest(
          index,
          fixture.get(7).replace(fingerprint, Fingerprint.of(changed.getBytes(UTF_8)).text()));
      assertThrows(ClaimDesign.Refusal.class, () -> planning(new ArrayList<>()), changed);
    }
  }

  @Test
  void refusesPendingDecisionsBeforeOpeningHistory() throws IOException {
    var index = accepted();
    for (var marker :
        List.of(
            index.resolve("pending.json"),
            world.store().resolve(".publish-pending"),
            world.store().resolve(".protection-shares-pending"))) {
      Files.writeString(marker, "{}");
      var reads = new ArrayList<Path>();
      assertThrows(ClaimDesign.Refusal.class, () -> planning(reads));
      assertTrue(reads.isEmpty());
      assertEquals("{}", Files.readString(marker));
      Files.delete(marker);
    }
  }

  @Test
  void checksEarlierInverseLinksAndNormalizesTheRolledBackBody() throws IOException {
    earlierReceipts("4,0");
    var reads = new ArrayList<Path>();
    var declarations = PhysicalHistoryReads.observe(reads, store::planningMetadata);
    assertEquals(
        List.of(
            entries.resolve(FIRST).resolve("receipt.json"),
            entries.resolve(SECOND).resolve("receipt.json")),
        reads);
    assertEquals(apply().body(), declarations.getFirst().body());
    assertEquals(Optional.of(DIMENSION), declarations.getLast().offlineDimension());
    var file = entries.resolve(SECOND).resolve("receipt.json");
    var original = Files.readString(file);
    for (var changed :
        List.of(
            original.replace(FIRST, SECOND),
            original.replace("amber", "blue"),
            original.replace("p-0000000000000001", "p-0000000000000002"))) {
      Files.writeString(file, changed);
      assertThrows(Abort.class, store::planningMetadata);
    }
  }

  @Test
  void checksOfflineInverseCountsAndStrictLeftOrderAgainstTheRecordedAnswer() throws IOException {
    earlierReceipts("0,0");
    var inverse = entries.resolve(SECOND).resolve("receipt.json");
    var original = Files.readString(inverse);
    var left = "\"left\":[{\"at\":[1,1,1],\"cause\":\"changed\"}],";
    Files.writeString(inverse, original.replace(left, ""));
    assertThrows(Abort.class, store::planningMetadata);
    var target = entries.resolve(FIRST).resolve("receipt.json");
    Files.writeString(target, Files.readString(target).replace("\"cells\":1", "\"cells\":2"));
    for (var position : List.of("[1,1,1]", "[0,1,1]")) {
      Files.writeString(
          inverse, original.replace("}],", "},{\"at\":" + position + ",\"cause\":\"unit\"}],"));
      assertThrows(Abort.class, store::planningMetadata);
    }
    Files.writeString(inverse, original.replace("}],", "},{\"at\":[2,1,1],\"cause\":\"unit\"}],"));
    assertEquals(2, store.planningMetadata().size());
  }

  @Test
  void checksSentInverseCountsBeforeReadingEitherRequest() throws IOException {
    earlierReceipts("0,0");
    var inverse = entries.resolve(SECOND);
    var file = inverse.resolve("receipt.json");
    var original =
        Files.readString(file)
            .replace("\"dimension\":\"minecraft:overworld\",", "")
            .replace("\"left\":[{\"at\":[1,1,1],\"cause\":\"changed\"}],", "");
    Files.writeString(inverse.resolve("request.json"), "unread");
    for (int count : List.of(1, 2)) {
      var answer =
          new TransactionState(
              "p-0000000000000001:" + SECOND,
              new TransactionState.Request.Recorded(PRINT),
              count,
              count,
              new Progress.Done(1));
      Files.writeString(
          file,
          original.replace(
              "\"rolls_back\":",
              "\"request\":\""
                  + PRINT
                  + "\",\"result\":"
                  + new String(answer.toBytes(), UTF_8)
                  + ",\"rolls_back\":"));
      if (count == 1) assertEquals(2, store.planningMetadata().size());
      else assertThrows(Abort.class, store::planningMetadata);
    }
  }

  @Test
  void checksFailedProposalsAndRefusesUnsettledReceipts() throws IOException {
    first();
    var directory = entries.resolve(FIRST);
    var file = directory.resolve("receipt.json");
    var failed =
        fixture
            .get(1)
            .replaceFirst("\"index\":\\{[^}]+\\},", "")
            .replaceFirst("\"result\":\\{[^}]+\\},", "")
            .replace("\"state\":\"done\"", "\"state\":\"failed\"");
    Files.writeString(file, failed);
    var reads = new ArrayList<Path>();
    assertTrue(planning(reads).heads().isEmpty());
    assertEquals(3, reads.size());
    for (var name : List.of("request.json", "claims.json")) {
      var path = directory.resolve(name);
      assertTrue(reads.contains(path));
      var original = Files.readString(path);
      Files.writeString(path, "{}");
      assertThrows(ClaimDesign.Refusal.class, () -> planning(new ArrayList<>()));
      Files.writeString(path, original);
    }
    Files.writeString(file, failed.replace("\"failed\"", "\"prepared\""));
    assertThrows(ClaimDesign.Refusal.class, () -> planning(new ArrayList<>()));
    Files.writeString(file, fixture.get(1).replaceFirst("\"index\":\\{[^}]+\\},", ""));
    assertThrows(ClaimDesign.Refusal.class, () -> planning(new ArrayList<>()));
  }

  /// Reuse the independently pinned final manifest and acceptance, then restore the live index.
  private IndexView live() throws IOException {
    var index = accepted();
    var result = ((Reading.Accepted<IndexReader.Inventory>) IndexReader.inventory(world)).value();
    Files.delete(index.resolve(IndexAcceptance.path(1)));
    Files.delete(index.resolve("heads/a-000000000001.json"));
    Files.writeString(index.resolve("manifest.json"), fixture.get(3));
    var chunk = Chunk.of(DIMENSION, new Position(1, 1, 1));
    Files.createDirectories(index.resolve(chunk.path()).getParent());
    Files.writeString(index.resolve(chunk.claimsPath()), lines("first").get(2));
    Files.write(
        index.resolve(chunk.path()),
        ChunkFile.write(List.of(IndexRecord.live(new Position(1, 1, 1), 1, 1, 1))));
    return result.index();
  }

  private void recover() throws IOException {
    try (var lock = IndexFiles.sharedLock(world, FileDurability.SYSTEM)) {
      assertEquals(Optional.empty(), lock.recover(new SharedRefresh()));
    }
  }

  /// Pin the complete marker, including the explicit null predecessor and prepared fingerprint.
  @Test
  void publishesFirstHeadWithTheExactUnwrittenDecision() throws IOException {
    var finalIndex = live();
    var index = world.store().resolve("ownership");
    var chunk = Chunk.of(DIMENSION, new Position(1, 1, 1));
    var files =
        Map.of(
            chunk.path(),
            Files.readAllBytes(index.resolve(chunk.path())),
            chunk.claimsPath(),
            Files.readAllBytes(index.resolve(chunk.claimsPath())),
            "heads/" + FIRST + ".json",
            fixture.get(2).getBytes(UTF_8));
    for (var path : files.keySet()) Files.delete(index.resolve(path));
    Files.delete(index.resolve("manifest.json"));
    Files.writeString(
        entries.resolve(FIRST).resolve("receipt.json"),
        fixture.get(1).replaceFirst("\"index\":\\{[^}]+\\},", ""));
    var pair = finalIndex.manifest().heads().orElseThrow().getFirst();
    var previous = finalIndex.manifest().withHeads(List.of(pair), Map.of(chunk.path(), pair));
    var manifest =
        new IndexManifest(
            previous.elements(),
            previous.roles(),
            previous.nextElement(),
            previous.nextRole(),
            new TreeMap<>(Map.of(chunk.path(), Fingerprint.of(files.get(chunk.path())).text())),
            Optional.of(FIRST),
            Optional.of(
                new TreeMap<>(
                    Map.of(
                        chunk.claimsPath(), Fingerprint.of(files.get(chunk.claimsPath())).text()))),
            previous.heads(),
            previous.last());
    var change = new IndexFiles.SharedChange(checked().getFirst(), manifest, files, Set.of());
    var marker = index.resolve("pending.json");
    FileDurability stop =
        (path, channel) -> {
          if (Files.exists(marker)) throw new IOException("Interrupted publication");
          FileDurability.SYSTEM.force(path, channel);
        };
    try (var lock = IndexFiles.sharedLock(world, stop)) {
      assertThrows(IOException.class, () -> lock.commit(change, new SharedRefresh()));
    }
    assertEquals(fixture.get(4), Files.readString(marker));
    var head = "heads/" + FIRST + ".json";
    var altered = fixture.get(4).replace(head, "heads/" + SECOND + ".json");
    Files.writeString(marker, altered);
    assertThrows(IOException.class, this::recover);
    assertEquals(altered, Files.readString(marker));
    assertFalse(Files.exists(index.resolve("manifest.json")));
    assertFalse(Files.exists(index.resolve(head)));
    Files.writeString(marker, fixture.get(4));
    recover();
    recover();
    assertEquals(fixture.get(3), Files.readString(index.resolve("manifest.json")));
    assertEquals(List.of(FIRST), inventory().stream().map(HistoryHead::id).toList());
  }

  /// Interrupt after the manifest rename. The marker must survive any failed check on replay.
  @Test
  void retainsThePrecedingManifestAndChecksBothHeadsAfterInstallation() throws IOException {
    var finalIndex = live();
    var index = world.store().resolve("ownership");
    var marker = index.resolve("pending.json");
    var manifest = index.resolve("manifest.json");
    var prior = Files.readAllBytes(manifest);
    var retained = index.resolve("staged").resolve(Fingerprint.of(prior).text().substring(7));
    var head = index.resolve("heads/a-000000000001.json");
    var chunk = Chunk.of(DIMENSION, new Position(1, 1, 1));
    FileDurability stop =
        (path, channel) -> {
          if (Files.exists(marker) && Files.readString(manifest).equals(fixture.get(7)))
            throw new IOException("Interrupted publication");
          FileDurability.SYSTEM.force(path, channel);
        };
    try (var lock = IndexFiles.sharedLock(world, stop)) {
      assertThrows(
          IOException.class,
          () ->
              lock.accept(
                  finalIndex.manifest(),
                  Map.of("heads/a-000000000001.json", fixture.get(6).getBytes(UTF_8)),
                  Set.of(chunk.path(), chunk.claimsPath()),
                  1,
                  finalIndex.acceptances().getFirst(),
                  new SharedRefresh()));
    }
    assertEquals(fixture.get(7), Files.readString(manifest));
    assertEquals(fixture.get(6), Files.readString(head));
    assertArrayEquals(prior, Files.readAllBytes(retained));
    var decision = Files.readString(marker);
    assertTrue(decision.contains("\"before\":\"" + Fingerprint.of(prior).text() + "\""));
    Files.writeString(retained, "{}");
    assertThrows(IOException.class, this::recover);
    Files.delete(retained);
    assertThrows(IOException.class, this::recover);
    Files.write(retained, prior);
    refusesStaleRetainedLinks(marker, retained, prior);
    Files.writeString(head, "{}");
    assertThrows(IOException.class, this::recover);
    Files.writeString(head, fixture.get(6));
    var earlier = index.resolve("heads/" + FIRST + ".json");
    Files.writeString(earlier, "{}");
    assertThrows(IOException.class, this::recover);
    assertEquals(decision, Files.readString(marker));
    Files.writeString(earlier, fixture.get(2));
    recover();
    recover();
    assertFalse(Files.exists(marker));
    assertFalse(Files.exists(retained));
    assertEquals(2, inventory().size());
  }

  /// A retained manifest with the right prefix and a rebound receipt still needs its exact map.
  private void refusesStaleRetainedLinks(Path marker, Path retained, byte[] prior)
      throws IOException {
    var decision = Files.readString(marker);
    var stale = fixture.get(3).replaceFirst("\"last\":\\{[^}]+\\}", "\"last\":{}");
    var changed = Fingerprint.of(stale.getBytes(UTF_8)).text();
    var wrong = Files.writeString(retained.resolveSibling(changed.substring(7)), stale);
    var receipt = entries.resolve(FIRST).resolve("receipt.json");
    var original = Fingerprint.of(prior).text();
    Files.writeString(receipt, fixture.get(1).replace(original, changed));
    Files.writeString(marker, decision.replace(original, changed));
    assertThrows(IOException.class, this::recover);
    assertTrue(Files.exists(marker));
    assertEquals(fixture.get(7), Files.readString(marker.resolveSibling("manifest.json")));
    Files.delete(wrong);
    Files.writeString(receipt, fixture.get(1));
    Files.writeString(marker, decision);
  }

  /// Staging left before a decision is disposable only after checking the installed projections.
  @Test
  void checksInstalledHeadsBeforeDiscardingUncommittedStaging() throws IOException {
    var index = accepted();
    var staged = Files.createDirectories(index.resolve("staged")).resolve("0".repeat(64));
    Files.writeString(staged, "{}");
    var head = index.resolve("heads/" + FIRST + ".json");
    Files.writeString(head, "{}");
    assertThrows(IOException.class, this::recover);
    assertTrue(Files.exists(staged));
    Files.writeString(head, fixture.get(2));
    recover();
    assertFalse(Files.exists(staged));
    recover();
  }

  /// Prepare a checked inverse of the fixture's single request and append its projected head.
  private IndexFiles.SharedChange inverse() throws IOException {
    live();
    var inventory =
        ((Reading.Accepted<IndexReader.Inventory>) IndexReader.inventory(world)).value();
    var target = inventory.receipts().getFirst();
    var identity = new ClaimFiles.Identity(world.world(), DIMENSION, world.features());
    var claims =
        ClaimFiles.readForRecovery(
            identity,
            "amber",
            ROLES,
            Files.readAllBytes(entries.resolve(FIRST).resolve("claims.json")));
    var inverse = claims.inverse(Set.of());
    var bytes = ClaimFiles.writeReceipt(identity, "amber", inverse.roles(), inverse.rows());
    var prepared =
        store
            .rollbackWithin(
                target,
                target.server(),
                10,
                Map.of(),
                Map.of(),
                RequestMasks.Form.WITHOUT_PREDICTED,
                new ReceiptStore.RollbackExtras(
                    List.of(), new ReceiptStore.Review(Optional.empty())),
                Integer.MAX_VALUE,
                bytes)
            .orElseThrow()
            .publish();
    var result =
        new TransactionState(
            prepared.sentRequest().key(),
            new TransactionState.Request.Recorded(prepared.requestFingerprint()),
            1,
            1,
            new Progress.Done(1));
    var done = store.complete(prepared, new StoredReceipt.Status.Done(result));
    var change = SharedRollback.write(world, inventory.index(), checked(), done);
    var transition = new HistoryHeads.Transition(Optional.of(target), Optional.empty());
    var head =
        heads
            .receipt(done.withIndexAfter(PRINT), transition)
            .orElseThrow()
            .linked(inventory.index().manifest().last().orElseThrow());
    var files = new TreeMap<>(change.chunks());
    files.put(head.path(), head.bytes());
    var manifest =
        change
            .manifest()
            .withHeads(
                List.of(apply().pair(), head.pair()), change.manifest().last().orElseThrow());
    return new IndexFiles.SharedChange(done, manifest, files, change.removed());
  }

  /// The target's status can already be durable while the inverse still lacks its index.
  @Test
  void recoversTheHeadedInverseAfterMarkingItsTarget() throws IOException {
    var change = inverse();
    var marker = world.store().resolve("ownership/pending.json");
    var target = entries.resolve(FIRST).resolve("receipt.json");
    FileDurability stop =
        (path, channel) -> {
          if (Files.exists(marker) && Files.readString(target).contains("\"rolled_back\""))
            throw new IOException("Interrupted publication");
          FileDurability.SYSTEM.force(path, channel);
        };
    try (var lock = IndexFiles.sharedLock(world, stop)) {
      assertThrows(IOException.class, () -> lock.commit(change, new SharedRefresh()));
    }
    assertTrue(Files.exists(marker));
    assertInstanceOf(StoredReceipt.Status.RolledBack.class, checked().getFirst().status());
    assertTrue(checked().getLast().indexAfter().isEmpty());
    recover();
    recover();
    assertFalse(Files.exists(marker));
    assertTrue(checked().getLast().indexAfter().isPresent());
    assertEquals(List.of(FIRST, SECOND), inventory().stream().map(HistoryHead::id).toList());
    var history = inventory();
    var path = history.getFirst().chunks().getFirst();
    assertEquals(
        Optional.of(history.getFirst().pair()), history.getLast().previous().get(path).head());
    assertEquals(
        Map.of(path, history.getLast().pair()),
        planning(new ArrayList<>()).index().manifest().last().orElseThrow());
  }

  private void refused() {
    var error = assertThrows(ClaimDesign.Refusal.class, this::inventory);
    assertTrue(error.getMessage().startsWith("AE4407"));
  }

  @Test
  void readsTheEntireInventoryAndPreservesTheManifestOrder() throws IOException {
    accepted();
    var history = inventory();
    assertEquals(
        List.of(FIRST, IndexAcceptance.id(1)), history.stream().map(HistoryHead::id).toList());
    var checked = assertInstanceOf(Reading.Accepted.class, IndexReader.inventory(world));
    var manifest =
        assertInstanceOf(IndexReader.Inventory.class, checked.value()).index().manifest();
    assertEquals(history.stream().map(HistoryHead::pair).toList(), manifest.heads().orElseThrow());
    assertArrayEquals(fixture.get(7).getBytes(UTF_8), manifest.bytes(world));
    assertInstanceOf(Reading.Refused.class, IndexReader.whole(world, checked()));
  }

  @Test
  void refusesLinkedEvidenceBeforeReadingEvenIdenticalBytes() throws IOException {
    var index = accepted();
    var outside = root.resolve("outside");
    try (var _ = IndexFiles.planningLock(world)) {
      for (var path :
          List.of(
              index.resolve("manifest.json"),
              index.resolve(IndexAcceptance.path(1)),
              index.resolve("accepted"),
              entries.resolve(FIRST).resolve("receipt.json"),
              entries.resolve(FIRST).resolve("request.json"),
              entries.resolve(FIRST).resolve("claims.json"),
              entries.getParent(),
              world.store())) {
        Files.move(path, outside);
        Files.createSymbolicLink(path, outside);
        var reads = new ArrayList<Path>();
        var error =
            assertThrows(
                ClaimDesign.Refusal.class,
                () ->
                    PhysicalHistoryReads.observe(
                        reads, () -> HistoryInventory.read(world, Map.of())));
        assertEquals(Optional.of(root.relativize(path).toString()), error.path());
        assertTrue(reads.isEmpty());
        Files.delete(path);
        Files.move(outside, path);
      }
    }
    assertEquals(2, inventory().size());
  }

  @Test
  void refusesMissingExtraLinkedAndNoncanonicalHeadFiles() throws IOException {
    var index = accepted();
    var file = index.resolve("heads/" + FIRST + ".json");
    Files.delete(file);
    refused();
    var extra = index.resolve("heads/" + SECOND + ".json");
    Files.writeString(extra, fixture.get(2));
    Files.writeString(file, fixture.get(2));
    refused();
    Files.delete(extra);
    Files.writeString(file, fixture.get(2) + "\n");
    refused();
    Files.delete(file);
    var outside = Files.writeString(root.resolve("outside"), fixture.get(2));
    Files.createSymbolicLink(file, outside);
    refused();
    Files.delete(file);
    Files.createLink(file, outside);
    refused();
  }

  /// Rebind the last acceptance as well, so a refusal must survive a matching manifest digest.
  private void replaceManifest(Path index, String manifest) throws IOException {
    var file = Files.writeString(index.resolve("manifest.json"), manifest);
    var after = Fingerprint.of(Files.readAllBytes(file)).text();
    Files.writeString(
        index.resolve(IndexAcceptance.path(1)),
        fixture.get(5).replaceFirst("sha256:[0-9a-f]{64}", after));
  }

  @Test
  void refusesReorderedDuplicateAndMissingPairsWithAReboundAcceptance() throws IOException {
    var index = accepted();
    var manifest = fixture.get(7);
    var first =
        "[\"" + FIRST + "\",\"" + Fingerprint.of(fixture.get(2).getBytes(UTF_8)).text() + "\"]";
    var second =
        "[\""
            + IndexAcceptance.id(1)
            + "\",\""
            + Fingerprint.of(fixture.get(6).getBytes(UTF_8)).text()
            + "\"]";
    for (var changed :
        List.of(
            manifest.replace(first + "," + second, second + "," + first),
            manifest.replace(IndexAcceptance.id(1), FIRST),
            manifest.replace("," + second, ""),
            manifest.replace(first, "[" + first.substring(1, first.length() - 1) + ",null]"),
            manifest.replace("\"heads\":[" + first + "," + second + "],", ""))) {
      replaceManifest(index, changed);
      refused();
      assertThrows(ClaimDesign.Refusal.class, () -> planning(new ArrayList<>()));
    }
  }

  @Test
  void refusesReboundLinksEvenWhenTheChunkHasNoRemainingFiles() throws IOException {
    var index = accepted();
    var path = new Chunk(DIMENSION, 0, 0).path();
    var other = new Chunk("minecraft:the_nether", 0, 0).path();
    var head = fixture.get(6);
    var manifest = fixture.get(7);
    var first =
        "[\"" + FIRST + "\",\"" + Fingerprint.of(fixture.get(2).getBytes(UTF_8)).text() + "\"]";
    var digest = Fingerprint.of(head.getBytes(UTF_8)).text();
    var second = "[\"" + IndexAcceptance.id(1) + "\",\"" + digest + "\"]";
    var previous = "\"previous\":{\"" + path + "\":" + first + "}";
    for (var changed :
        List.of(
            head.replace(previous + ",", ""),
            head.replace(previous, "\"previous\":{}"),
            head.replace(previous, previous.replace(first, "null")),
            head.replace(previous, previous.replace(first, second)),
            head.replace(
                previous,
                previous.replace(first, first.replaceFirst("sha256:[0-9a-f]{64}", PRINT))),
            head.replace(previous, previous.replace(path, other)))) {
      Files.writeString(index.resolve("heads/a-000000000001.json"), changed);
      replaceManifest(
          index, manifest.replace(digest, Fingerprint.of(changed.getBytes(UTF_8)).text()));
      refused();
      assertThrows(ClaimDesign.Refusal.class, () -> planning(new ArrayList<>()));
    }
    Files.writeString(index.resolve("heads/a-000000000001.json"), head);
    var last = "\"last\":{\"" + path + "\":" + second + "}";
    for (var changed :
        List.of(
            manifest.replace(last + ",", ""),
            manifest.replace(last, "\"last\":{}"),
            manifest.replace(last, last.replace(second, first)),
            manifest.replace(last, last.replace(path, other)),
            manifest.replace(last, last.replace("}", ",\"" + other + "\":" + first + "}")))) {
      replaceManifest(index, changed);
      refused();
      assertThrows(ClaimDesign.Refusal.class, () -> planning(new ArrayList<>()));
    }
  }

  @Test
  void checksEarlierBodiesEvenWhenTheLastAcceptanceAndHeadDigestsMatch() throws IOException {
    var index = accepted();
    var receipt = entries.resolve(FIRST).resolve("receipt.json");
    Files.writeString(
        receipt, fixture.get(1).replace("\"server\":\"test\"", "\"server\":\"other\""));
    refused();
    Files.writeString(receipt, fixture.get(1));
    var changed = fixture.get(2).replace("\"complete\":true", "\"complete\":false");
    Files.writeString(index.resolve("heads/" + FIRST + ".json"), changed);
    var original = Fingerprint.of(fixture.get(2).getBytes(UTF_8)).text();
    replaceManifest(
        index, fixture.get(7).replace(original, Fingerprint.of(changed.getBytes(UTF_8)).text()));
    refused();
  }

  @Test
  void derivesBothCanonicalHeadsAndChecksTheManifestFingerprints() throws IOException {
    first();
    var receipt = apply();
    assertEquals("heads/r-000000000001.json", receipt.path());
    assertArrayEquals(fixture.get(2).getBytes(UTF_8), receipt.bytes());
    var digest =
        new Fingerprint("sha256:b90e37c1d78ebc9d52979ac0d3b8ec2e72308990644aceddac9a793449feb222");
    assertEquals(digest, receipt.fingerprint());
    receipt.verify(fixture.get(2).getBytes(UTF_8), digest);
    var acceptance =
        heads
            .acceptance(1, acceptance())
            .linked(Map.of(receipt.chunks().getFirst(), receipt.pair()));
    assertEquals("heads/a-000000000001.json", acceptance.path());
    assertArrayEquals(fixture.get(6).getBytes(UTF_8), acceptance.bytes());
    assertEquals(
        "sha256:a6a9bc5844e2e243f254512d167a270858f06d66547a1e19ffb977aa8eb53c53",
        acceptance.fingerprint().text());
  }

  /// Build the checked acceptance model with a different manifest digest to test its exclusion.
  private IndexAcceptance acceptance() {
    var value =
        assertInstanceOf(
            ReadResult.Accepted.class, CanonicalJson.read(fixture.get(5).getBytes(UTF_8)));
    var object = assertInstanceOf(JsonObject.class, value.value());
    var claims = assertInstanceOf(JsonArray.class, object.members().get("claims"));
    var retired =
        new IndexAcceptance.Accepted(
            new Position(1, 1, 1),
            List.of(),
            "amber.a",
            PlanData.DIRT,
            new Content.Plain("minecraft:granite", Map.of()),
            "test:soil",
            FIRST);
    return new IndexAcceptance(
        PRINT,
        DIMENSION,
        FIRST,
        List.of(retired),
        Fingerprint.of("snapshot".getBytes(UTF_8)).text(),
        3,
        Optional.of(claims));
  }

  @Test
  void rejectsChangedFieldsEvenWithARecomputedDigest() throws IOException {
    first();
    var expected = apply();
    var head = fixture.get(2);
    for (var changed :
        List.of(
            head + "\n",
            head.replace("hall", "room"),
            head.replace("overworld", "nether"),
            head.replace("\"dependencies\":[", "\"dependencies\":[],\"extra\":["),
            head.replace("true", "false"),
            head.replace("apply", "rollback"))) {
      var bytes = changed.getBytes(UTF_8);
      assertThrows(ClaimDesign.Refusal.class, () -> expected.verify(bytes, Fingerprint.of(bytes)));
    }
    assertThrows(
        ClaimDesign.Refusal.class, () -> expected.verify(expected.bytes(), new Fingerprint(PRINT)));
    Files.writeString(entries.resolve(FIRST).resolve("claims.json"), lines("first").get(1) + "\n");
    assertThrows(ClaimDesign.Refusal.class, this::apply);
  }

  @Test
  void ordinaryRequestAndRecordedSupportsEstablishCompletePathsWithoutClaims() throws IOException {
    first();
    var directory = entries.resolve(FIRST);
    Files.delete(directory.resolve("claims.json"));
    var receipt =
        fixture
            .get(1)
            .replaceFirst("\"claims\":\"[^\"]+\",\"features\":\\[\"shared_claims\"\\],", "")
            .replace("\"world\":", "\"supports\":[[-1,0,-513]],\"world\":")
            .replace("\"format\":", "\"confirm_chunks\":[[2,0],[10,0]],\"format\":")
            .replaceFirst("\"request\":", "\"release_chunks\":[[-1,0]],\"request\":");
    Files.writeString(directory.resolve("receipt.json"), receipt);
    var head = apply();
    assertTrue(head.complete());
    assertTrue(head.claims().isEmpty());
    assertEquals(
        List.of(
            "minecraft/overworld/r.-1.0/c.-1.0.own",
            "minecraft/overworld/r.0.0/c.0.0.own",
            "minecraft/overworld/r.0.0/c.10.0.own",
            "minecraft/overworld/r.0.0/c.2.0.own"),
        head.chunks());
    assertEquals(
        List.of("minecraft/overworld/r.-1.-2/c.-1.-33.own", "minecraft/overworld/r.0.0/c.0.0.own"),
        head.dependencies());
    var paths = new LinkedHashSet<>(head.chunks());
    paths.addAll(head.dependencies());
    assertEquals(paths, head.previous().keySet());
    assertTrue(head.previous().values().stream().allMatch(link -> link.head().isEmpty()));
    var other = new Chunk("minecraft:the_nether", 0, 0).path();
    var earlier = new IndexManifest.Head(IndexAcceptance.id(1), new Fingerprint(PRINT));
    var next = head.linked(Map.of(other, earlier, head.dependencies().getFirst(), earlier));
    assertEquals(Optional.of(earlier), next.previous().get(head.dependencies().getFirst()).head());
    assertEquals(Optional.empty(), next.previous().get(head.dependencies().getLast()).head());
    var ordinary = acceptance();
    var retired =
        heads.acceptance(
            1,
            new IndexAcceptance(
                PRINT, DIMENSION, FIRST, ordinary.records(), ordinary.snapshot(), ordinary.tick()));
    assertTrue(retired.complete());
    assertEquals(List.of("minecraft/overworld/r.0.0/c.0.0.own"), retired.chunks());
    assertTrue(retired.dependencies().isEmpty());
  }

  @Test
  void requiresExactOrdinaryOfflinePathsWhenTheReceiptEstablishesBothLists() throws IOException {
    first();
    var directory = entries.resolve(FIRST);
    Files.delete(directory.resolve("claims.json"));
    Files.delete(directory.resolve("request.json"));
    var record =
        fixture
            .get(1)
            .replaceFirst("\"claims\":\"[^\"]+\",\"features\":\\[\"shared_claims\"\\],", "")
            .replace(
                "\"format\":",
                "\"confirm_chunks\":[[0,0]],\"dimension\":\"minecraft:overworld\",\"format\":")
            .replaceFirst("\"request\":.*\"rollback_order\":\\[0\\],", "")
            .replace("\"stage\":0,", "");
    Files.writeString(directory.resolve("receipt.json"), record);
    var metadata = store.planningMetadata().getFirst();
    var head = apply();
    heads.check(head, metadata, Map.of());
    var extra = new Chunk(DIMENSION, 1, 0).path();
    for (var changed :
        List.of(
            new HistoryHead(
                "hall",
                FIRST,
                head.kind(),
                DIMENSION,
                true,
                List.of(head.chunks().getFirst(), extra),
                List.of(),
                head.previous(),
                head.body(),
                head.claims(),
                head.request()),
            new HistoryHead(
                "hall",
                FIRST,
                head.kind(),
                DIMENSION,
                true,
                head.chunks(),
                List.of(extra),
                head.previous(),
                head.body(),
                head.claims(),
                head.request()))) {
      assertThrows(ClaimDesign.Refusal.class, () -> heads.check(changed, metadata, Map.of()));
    }
  }

  @Test
  void offlineDecisionHasTheSameHeadBeforeAndAfterReceiptPublication() throws IOException {
    first();
    var directory = entries.resolve(FIRST);
    Files.delete(directory.resolve("request.json"));
    var file = directory.resolve("receipt.json");
    var prepared =
        fixture
            .get(1)
            .replace("\"features\":", "\"dimension\":\"minecraft:overworld\",\"features\":")
            .replaceFirst("\"index\":\\{[^}]+\\},", "")
            .replaceFirst("\"request\":.*\"rollback_order\":\\[0\\],", "")
            .replace("\"stage\":0,", "")
            .replace("\"state\":\"done\"", "\"state\":\"prepared\"");
    Files.writeString(file, prepared);
    var receipt = checked().getFirst();
    assertTrue(heads.receipt(receipt, HistoryHeads.Transition.APPLY).isEmpty());
    var decided =
        receipt.withStatus(new StoredReceipt.Status.Done(Optional.empty())).withIndexAfter(PRINT);
    var projected = heads.receipt(decided, HistoryHeads.Transition.APPLY).orElseThrow();
    assertTrue(projected.request().isEmpty());
    Files.writeString(
        file,
        prepared
            .replace("\"kind\":", "\"index\":{\"after\":\"" + PRINT + "\"},\"kind\":")
            .replace("\"state\":\"prepared\"", "\"state\":\"done\""));
    assertArrayEquals(projected.bytes(), apply().bytes());
  }

  @Test
  void importedAcceptanceHashesOriginalLocalNamesInTheCheckedWorld() throws IOException {
    Files.writeString(
        root.resolve(".ae-world/format.json"),
        "{\"features\":[\"shared_claims\"],\"format\":2,\"legacy\":{\"acceptances\":1,"
            + "\"archive\":\""
            + PRINT
            + "\",\"assembly\":\"amber\",\"manifest\":\""
            + PRINT
            + "\",\"plans\":{},\"receipts\":1},\"world\":\"hall\"}");
    var imported = new HistoryHeads(OpenedWorld.readAssembly(root, "amber"), ROLES);
    var shared = acceptance();
    var ordinary =
        new IndexAcceptance(
            PRINT, DIMENSION, FIRST, shared.records(), shared.snapshot(), shared.tick());
    var head = imported.acceptance(1, ordinary);
    assertEquals("hall", head.world());
    assertTrue(head.complete());
    var original =
        new String(ordinary.bytes(), UTF_8)
            .replace("\"after\":\"" + PRINT + "\",", "")
            .replace("\"amber.a\"", "\"a\"");
    assertEquals(Fingerprint.of(original.getBytes(UTF_8)), head.body());
  }

  /// An earlier inverse skipped its entire request. The target's release can visit a second chunk.
  private List<StoredReceipt> earlierReceipts(String release) throws IOException {
    first();
    var first = entries.resolve(FIRST);
    Files.delete(first.resolve("claims.json"));
    var body =
        fixture
            .get(1)
            .replaceFirst("\"claims\":\"[^\"]+\",\"features\":\\[\"shared_claims\"\\],", "")
            .replaceFirst("\"request\":", "\"release_chunks\":[[" + release + "]],\"request\":");
    var file = first.resolve("receipt.json");
    Files.writeString(file, body);
    var before = apply();
    Files.writeString(
        file,
        body.replace("\"state\":\"done\",\"world\":", "\"state\":\"rolled_back\",\"world\":")
            .replace("\"assembly\":", "\"ae_version\":\"1\",\"assembly\":"));
    var inverse = Files.createDirectories(entries.resolve(SECOND));
    Files.writeString(
        inverse.resolve("receipt.json"),
        "{\"assembly\":\"amber\",\"dimension\":\"minecraft:overworld\",\"format\":2,"
            + "\"index\":{\"after\":\""
            + PRINT
            + "\"},\"kind\":\"rollback\","
            + "\"left\":[{\"at\":[1,1,1],\"cause\":\"changed\"}],\"plan_id\":\"p-0000000000000001\","
            + "\"receipt_id\":\""
            + SECOND
            + "\",\"rolls_back\":\""
            + FIRST
            + "\","
            + "\"server\":\"test\",\"state\":\"done\",\"world\":\"hall\"}");
    var receipts = checked();
    assertEquals(before, apply());
    return receipts;
  }

  @Test
  void allPossibleOrdinaryInverseChunksAreAlreadyNamedByTheSkippedUnit() throws IOException {
    var receipts = earlierReceipts("0,0");
    var transition =
        new HistoryHeads.Transition(Optional.of(receipts.getFirst()), Optional.empty());
    var head = heads.receipt(receipts.getLast(), transition).orElseThrow();
    assertTrue(head.complete());
    assertEquals(List.of("minecraft/overworld/r.0.0/c.0.0.own"), head.chunks());
  }

  @Test
  void earlierInverseUsesItsCheckedSelectionAndLeavesTheApplyStable() throws IOException {
    var receipts = earlierReceipts("4,0");
    var target = Optional.of(receipts.getFirst());
    var rollback = receipts.getLast();
    var unresolved = new HistoryHeads.Transition(target, Optional.empty());
    var unknown = heads.receipt(rollback, unresolved).orElseThrow();
    assertFalse(unknown.complete());
    assertEquals(List.of("minecraft/overworld/r.0.0/c.0.0.own"), unknown.dependencies());
    assertEquals(unknown.dependencies(), unknown.chunks());
    var empty =
        heads
            .receipt(rollback, new HistoryHeads.Transition(target, Optional.of(Set.of())))
            .orElseThrow();
    assertTrue(empty.complete());
    assertEquals(unknown.chunks(), empty.chunks());
    var selected =
        heads
            .receipt(
                rollback,
                new HistoryHeads.Transition(
                    target, Optional.of(Set.of(new Chunk(DIMENSION, 4, 0)))))
            .orElseThrow();
    assertTrue(selected.complete());
    assertEquals(
        List.of("minecraft/overworld/r.0.0/c.0.0.own", "minecraft/overworld/r.0.0/c.4.0.own"),
        selected.chunks());
    assertTrue(selected.request().isEmpty());
    assertThrows(
        ClaimDesign.Refusal.class, () -> heads.receipt(rollback, HistoryHeads.Transition.APPLY));
    assertTrue(
        heads
            .receipt(rollback.withStatus(new StoredReceipt.Status.Prepared()), unresolved)
            .isEmpty());
    assertTrue(
        heads
            .receipt(rollback.withStatus(new StoredReceipt.Status.FailedUnanswered()), unresolved)
            .isEmpty());
    earlierInventory(receipts, unknown, selected);
  }

  /// Two acceptances at one pointer precede a later inverse, even after the target has been marked
  /// rolled back. The missing selection cannot be guessed from the release chunks.
  private void earlierInventory(
      List<StoredReceipt> receipts, HistoryHead unknown, HistoryHead selected) throws IOException {
    var original = acceptance();
    var first =
        new IndexAcceptance(
            PRINT, DIMENSION, FIRST, original.records(), original.snapshot(), original.tick());
    var retired = original.records().getFirst();
    var other =
        new IndexAcceptance.Accepted(
            new Position(17, 1, 1),
            List.of(),
            retired.element(),
            retired.expected(),
            retired.found(),
            retired.role(),
            FIRST);
    var second =
        new IndexAcceptance(
            PRINT, DIMENSION, FIRST, List.of(other), original.snapshot(), original.tick() + 1);
    var ordinary = IndexManifest.empty().with(new TreeMap<>(), SECOND);
    var manifest = SharedOwnership.withCompanions(ordinary, ordinary, Map.of(), Set.of());
    var index = new IndexView(true, manifest, new TreeMap<>(), List.of(first, second));
    var history = HistoryInventory.derive(world, index, receipts, Map.of());
    assertEquals(
        List.of(FIRST, IndexAcceptance.id(1), IndexAcceptance.id(2), SECOND),
        history.heads().stream().map(HistoryHead::id).toList());
    var inverse = history.heads().getLast();
    assertTrue(inverse.matchesProjection(unknown));
    var possible = new Chunk(DIMENSION, 4, 0).path();
    assertEquals(Optional.of(history.pairs().getFirst()), inverse.previous().get(possible).head());
    assertEquals(
        Optional.of(history.pairs().get(1)),
        inverse.previous().get(inverse.chunks().getFirst()).head());
    assertEquals(inverse.pair(), history.last().get(possible));
    checkUnresolvedPrefix(index, receipts, history, selected);
    var selection = Map.of(SECOND, Set.of(new Chunk(DIMENSION, 4, 0)));
    assertTrue(
        HistoryInventory.derive(world, index, receipts, selection)
            .heads()
            .getLast()
            .matchesProjection(selected));
    var reversed =
        new IndexView(
            true,
            manifest,
            new TreeMap<>(),
            List.of(
                new IndexAcceptance(
                    PRINT,
                    DIMENSION,
                    SECOND,
                    original.records(),
                    original.snapshot(),
                    original.tick()),
                second));
    assertThrows(
        ClaimDesign.Refusal.class,
        () -> HistoryInventory.derive(world, reversed, receipts, selection));
  }

  /// The ordinary inverse's erased spans cannot be recovered from the surviving index. Even a
  /// self-consistent forged projection cannot replace the unknown selection.
  private void checkUnresolvedPrefix(
      IndexView index,
      List<StoredReceipt> receipts,
      HistoryInventory.Projection history,
      HistoryHead selected)
      throws IOException {
    var directory = world.store().resolve("ownership");
    Files.createDirectories(directory.resolve("heads"));
    for (var head : history.heads()) Files.write(directory.resolve(head.path()), head.bytes());
    var pairs = new ArrayList<>(history.pairs());
    var checked =
        new IndexView(
            true,
            index.manifest().withHeads(pairs, history.last()),
            index.chunks(),
            index.acceptances());
    HistoryInventory.verifyChecked(world, checked, receipts, null);
    var before = new TreeMap<>(history.last());
    history
        .heads()
        .getLast()
        .previous()
        .forEach((path, pair) -> before.put(path, pair.head().orElseThrow()));
    selected = selected.linked(before);
    pairs.set(pairs.size() - 1, selected.pair());
    selected.advance(before, selected.pair());
    Files.write(directory.resolve(selected.path()), selected.bytes());
    var forged =
        new IndexView(
            true, index.manifest().withHeads(pairs, before), index.chunks(), index.acceptances());
    assertThrows(
        ClaimDesign.Refusal.class,
        () -> HistoryInventory.verifyChecked(world, forged, receipts, null));
  }
}
