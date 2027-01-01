package org.assemblyengine.engine.distribution;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.engine.WorldLayout;
import org.assemblyengine.engine.command.ComponentsAdded;
import org.assemblyengine.engine.command.ComponentsRemoved;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.index.Chunk;
import org.assemblyengine.engine.index.IndexChange;
import org.assemblyengine.engine.index.IndexFiles;
import org.assemblyengine.engine.index.IndexManifest;
import org.assemblyengine.engine.index.IndexRecord;
import org.assemblyengine.engine.plan.element.SolvedData;
import org.assemblyengine.engine.receipt.ReceiptStore;
import org.assemblyengine.engine.receipt.StoredReceipt;
import org.assemblyengine.engine.registry.CarriedLibrary;
import org.assemblyengine.engine.registry.SiteLock;
import org.assemblyengine.sync.protocol.Cell;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Position;
import org.assemblyengine.sync.protocol.Progress;
import org.assemblyengine.sync.protocol.TransactionRequest;
import org.assemblyengine.sync.protocol.TransactionState;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Removes synthetic components from the lock of a world: what refuses a removal, in which words,
/// and what a removal leaves. `fixture.twin` requires `fixture.kit`, and each carries the library a
/// test gives it.
class ComponentRemoverTest {
  private static final Path JARS =
      Path.of(
          System.getProperty("assembly.fixtureRoot"),
          "distribution",
          "base",
          "served",
          "components");
  private static final String KIT_JAR =
      "587297e98a93cdec90a354a2b18dca722a414a8e5a93b86d0ccffd9e903e1fbc";
  private static final String TWIN_JAR =
      "b3170b525ccfacd7f98b4dee0bad95f5553dbc42cf2538177a29c6e45e16bf19";
  private static final String BASE_JAR =
      "7bd564657783feb5db3f555e92992df3910897b5e4c7f8c5313218f5a22da145";
  private static final String LEFT_JAR =
      "7d2d8994dafc80483d333127de5a7c33d43d0e130c27ef9b4443200e4de907e0";
  private static final String RIGHT_JAR =
      "ca767e5ed512fadbf0a6fb987932405b672c38233109be9cb79874c6f3a62796";
  private static final String KIT = "fixture.kit";
  private static final String TWIN = "fixture.twin";
  private static final String OVERWORLD = "minecraft:overworld";
  private static final String PLAN = "p-0123456789abcdef";
  private static final Map<String, String> ARCH_LIBRARY =
      Map.of(
          "library.json",
          "{\"uses\": [\"fixture.kit\"]}\n",
          "arch.ae",
          "post arch {}\npost pier {}\n");

  @TempDir Path root;

  private final TreeMap<String, Fingerprint> components = new TreeMap<>();
  private final TreeMap<String, Fingerprint> libraries = new TreeMap<>();

  @BeforeEach
  void create() throws IOException {
    Files.createDirectories(root.resolve("bay"));
    Files.createDirectories(root.resolve(".ae-world/components"));
    uses("");
    Files.writeString(
        root.resolve("bay/assembly.ae"),
        "assembly bay { dimension = \"minecraft:overworld\""
            + " bounds = { min = [0,0,0] max = [15,15,15] } }");
    Files.writeString(
        root.resolve(".ae-world/format.json"), "{\"features\":[],\"format\":2,\"world\":\"hall\"}");
  }

  private void uses(String ids) throws IOException {
    Files.writeString(
        root.resolve("world.ae"), "world hall { format = 2 language = 1 uses = [" + ids + "] }");
  }

  /// Locks and stores the fixture's jar with these files as its library, or with none.
  private Fingerprint lock(String id, String fixture, Map<String, String> library)
      throws IOException {
    byte[] jar = carrying(fixture, library);
    Fingerprint print = Fingerprint.of(jar);
    Files.write(jar(print), jar);
    components.put(id, print);
    var carried = CarriedLibrary.of(jar);
    if (carried.isPresent()) {
      libraries.put(id, carried.get().fingerprint());
      for (var file : carried.get().files().entrySet()) {
        Path target = library(id).resolve(file.getKey());
        Files.createDirectories(target.getParent());
        Files.write(target, file.getValue());
      }
    }
    writeLock();
    return print;
  }

  private static byte[] carrying(String fixture, Map<String, String> library) throws IOException {
    var bytes = new ByteArrayOutputStream();
    try (var in = new ZipInputStream(Files.newInputStream(JARS.resolve(fixture + ".jar")));
        var out = new ZipOutputStream(bytes)) {
      for (ZipEntry entry = in.getNextEntry(); entry != null; entry = in.getNextEntry()) {
        if (entry.getName().startsWith("META-INF/assembly/library")) continue;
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
    return bytes.toByteArray();
  }

  /// Locks and stores a fixture's jar as release 1.0.0 of the id, with these members added to its
  /// descriptor.
  private Fingerprint release(String id, String fixture, String members) throws IOException {
    var bytes = new ByteArrayOutputStream();
    try (var in = new ZipInputStream(Files.newInputStream(JARS.resolve(fixture + ".jar")));
        var out = new ZipOutputStream(bytes)) {
      out.putNextEntry(new ZipEntry("META-INF/MANIFEST.MF"));
      out.write(
          "Manifest-Version: 1.0\r\nImplementation-Version: 1.0.0\r\n\r\n"
              .getBytes(StandardCharsets.UTF_8));
      out.closeEntry();
      for (ZipEntry entry = in.getNextEntry(); entry != null; entry = in.getNextEntry()) {
        if (entry.getName().startsWith("META-INF/assembly/library")) continue;
        out.putNextEntry(new ZipEntry(entry.getName()));
        String text = new String(in.readAllBytes(), StandardCharsets.ISO_8859_1);
        if (entry.getName().equals("component.json")) {
          text =
              text.replaceFirst("\"id\": \"[^\"]+\"", "\"id\": \"" + id + "\"")
                  .replaceFirst("\\{", "{" + members);
        }
        out.write(text.getBytes(StandardCharsets.ISO_8859_1));
        out.closeEntry();
      }
    }
    Fingerprint print = Fingerprint.of(bytes.toByteArray());
    Files.write(jar(print), bytes.toByteArray());
    components.put(id, print);
    writeLock();
    return print;
  }

  private void writeLock() throws IOException {
    Files.write(root.resolve("world.lock"), SiteLock.text(components, libraries));
  }

  private Path jar(Fingerprint print) {
    return root.resolve(".ae-world/components/" + print.digits() + ".jar");
  }

  private Path library(String id) {
    return root.resolve(".ae-world/libraries/" + libraries.get(id).digits());
  }

  /// A block of an element under a role, in a cell of its own.
  private record Block(String element, String role) {}

  /// Records blocks in the index of the world, as an apply in the dimension does.
  private void built(String dimension, Block... blocks) throws IOException {
    var layout = WorldLayout.open(root);
    var store = new ReceiptStore(layout);
    var elements = new TreeMap<String, Integer>();
    var roles = new TreeMap<String, IndexManifest.Role>();
    var cells = new ArrayList<Cell>();
    var records = new ArrayList<IndexRecord>();
    for (Block block : blocks) {
      int element = elements.computeIfAbsent(block.element(), _ -> elements.size() + 1);
      int role =
          roles
              .computeIfAbsent(
                  block.role(), _ -> new IndexManifest.Role("surface", roles.size() + 1, true))
              .id();
      var at = new Position(cells.size(), 0, 0);
      cells.add(
          new Cell(
              at,
              new Content.Plain("minecraft:air", Map.of()),
              new Content.Plain("minecraft:stone", Map.of())));
      records.add(IndexRecord.live(at, role, element, 1));
    }

    var inputs =
        new ReceiptStore.ApplyInputs(
            PLAN, "sandbox", List.of(), List.of(), List.of(), Optional.empty());
    try (var lock = IndexFiles.lock(layout)) {
      var prepared =
          store.prepare(
              inputs,
              id ->
                  new TransactionRequest(
                      PLAN + ":" + id, dimension, 100, Map.of(), List.of(List.copyOf(cells))));
      var result =
          new TransactionState(
              prepared.sentRequest().key(),
              new TransactionState.Request.Recorded(prepared.requestFingerprint()),
              cells.size(),
              cells.size(),
              new Progress.Done(prepared.number()));
      var done = store.complete(prepared, new StoredReceipt.Status.Done(result));
      var manifest =
          new IndexManifest(
              elements, roles, elements.size() + 1, roles.size() + 1, new TreeMap<>(), done.id());
      var chunks = new TreeMap<String, List<IndexRecord>>();
      chunks.put(new Chunk(dimension, 0, 0).path(), records);
      IndexFiles.commit(lock, root, store, List.of(done), IndexChange.of(manifest, chunks));
    }
  }

  private Outcome<ComponentsRemoved> remove(String... ids) throws IOException {
    return new ComponentRemover(WorldLayout.open(root)).remove(List.of(ids));
  }

  private ComponentsRemoved removed(String... ids) throws IOException {
    var outcome = remove(ids);
    assertInstanceOf(Outcome.Done.class, outcome, outcome.toString());
    return ((Outcome.Done<ComponentsRemoved>) outcome).value();
  }

  /// The findings of a refused run, which must leave the bytes of the lock alone.
  private List<Finding> refused(String... ids) throws IOException {
    byte[] before = Files.readAllBytes(root.resolve("world.lock"));
    var outcome = remove(ids);
    assertInstanceOf(Outcome.Refused.class, outcome, outcome.toString());
    assertArrayEquals(before, Files.readAllBytes(root.resolve("world.lock")));
    return ((Outcome.Refused<?>) outcome).findings();
  }

  private static void assertRefusal(Cause cause, String reason, Finding finding) {
    assertEquals(Code.COMPONENT_REMOVAL, finding.code(), finding.message());
    assertEquals(cause, finding.cause(), finding.message());
    assertTrue(finding.message().contains(reason), finding.message());
  }

  private void assertLocked(List<String> ids, List<String> held) throws IOException {
    var lock = ((Outcome.Done<SiteLock.Present>) SiteLock.read(WorldLayout.open(root))).value();
    assertEquals(ids, List.copyOf(lock.components().keySet()));
    assertEquals(held, List.copyOf(lock.libraries().keySet()));
  }

  @Test
  void aComponentLeavesTheLockAloneAndItsJarStays() throws IOException {
    Fingerprint kit = lock(KIT, KIT_JAR, Map.of());
    Fingerprint twin = lock(TWIN, TWIN_JAR, Map.of());

    var done = removed(TWIN);

    assertEquals(TWIN, done.removed().getFirst().id());
    assertEquals(twin.text(), done.removed().getFirst().jar().fingerprint());
    assertTrue(done.libraries().isEmpty() && done.withdrawn().isEmpty() && done.left().isEmpty());
    assertLocked(List.of(KIT), List.of());
    assertTrue(Files.exists(jar(twin)) && Files.exists(jar(kit)));
  }

  @Test
  void itsLibraryLeavesWithItAndTheBuiltElementsOfTheLibraryAreNamed() throws IOException {
    lock(KIT, KIT_JAR, ARCH_LIBRARY);
    built(
        OVERWORLD,
        new Block("bay.pier", "core:base"),
        new Block("bay.arch", "core:base"),
        new Block("bay.wall", "core:base"));

    var done = removed(KIT);

    assertEquals(
        List.of(
            new ComponentsAdded.LibraryChange(KIT, libraries.get(KIT).text(), Optional.empty())),
        done.libraries());
    assertEquals(List.of("arch", "pier"), done.withdrawn());
    assertTrue(Files.exists(library(KIT).resolve("arch.ae")));
    assertLocked(List.of(), List.of());
  }

  @Test
  void aLibraryWithNothingBuiltOrThatCannotBeReadNamesNoElements() throws IOException {
    lock(KIT, KIT_JAR, ARCH_LIBRARY);
    built(OVERWORLD, new Block("bay.wall", "core:base"));
    assertTrue(removed(KIT).withdrawn().isEmpty());

    lock(
        KIT,
        KIT_JAR,
        Map.of("library.json", "{\"uses\": [\"fixture.kit\"]}\n", "wall.ae", "post wall {\n"));
    var done = removed(KIT);
    assertEquals(1, done.libraries().size());
    assertTrue(done.withdrawn().isEmpty());
  }

  @Test
  void aComponentAnotherOneRequiresGoesOnlyTogetherWithIt() throws IOException {
    lock(KIT, KIT_JAR, Map.of());
    lock(TWIN, TWIN_JAR, Map.of());

    var findings = refused(KIT);
    assertEquals(1, findings.size());
    assertRefusal(
        Cause.REQUIRED,
        "The locked component fixture.twin requires fixture.kit. Remove both in one command, or"
            + " keep fixture.kit.",
        findings.getFirst());

    var done = removed(TWIN, KIT);
    assertEquals(
        List.of(KIT, TWIN), done.removed().stream().map(ComponentsRemoved.Removed::id).toList());
    assertLocked(List.of(), List.of());
  }

  @Test
  void everyIdIsJudgedInOneRun() throws IOException {
    lock(KIT, KIT_JAR, Map.of());
    uses("\"fixture.kit\"");

    var findings = refused("sample.other", KIT);

    assertEquals(2, findings.size());
    assertRefusal(
        Cause.USED,
        "The world uses fixture.kit. Take its elements out of the designs, plan and apply that"
            + " change, then remove fixture.kit from uses in world.ae and repeat this command.",
        findings.getFirst());
    assertEquals(new Place.WholeFile("world.ae"), findings.getFirst().place());
    assertRefusal(Cause.UNKNOWN_COMPONENT, "sample.other", findings.getLast());
  }

  @Test
  void aLibraryThatStaysAndUsesTheComponentKeepsIt() throws IOException {
    lock(KIT, KIT_JAR, Map.of());
    lock(TWIN, KIT_JAR, ARCH_LIBRARY);
    // The library stands under an ID of its own, as a person locks one by hand.
    components.remove(TWIN);
    writeLock();

    var finding = refused(KIT).getFirst();

    assertRefusal(
        Cause.USED,
        "The locked library fixture.twin uses fixture.kit. Remove fixture.twin under libraries in"
            + " world.lock first, or keep fixture.kit.",
        finding);
    assertEquals(
        new Place.WholeFile(root.relativize(library(TWIN)) + "/library.json"), finding.place());
  }

  @Test
  void aLibraryThatAlsoUsesAnUnlockedIdKeepsTheComponent() throws IOException {
    lock(KIT, KIT_JAR, Map.of());
    lock(
        TWIN,
        TWIN_JAR,
        Map.of("library.json", "{\"uses\": [\"fixture.kit\", \"sample.other\"]}\n"));

    assertTrue(
        refused(KIT).stream()
            .anyMatch(finding ->
                finding.cause() == Cause.USED
                    && finding.message().contains("The locked library fixture.twin uses")));
  }

  @Test
  void aReleaseThatStaysTooOldDoesNotKeepAnotherComponent() throws IOException {
    String minimum = "\"minimumVersions\": {\"fixture.base\": \"2.0.0\"},";
    release("fixture.base", BASE_JAR, "");
    release("fixture.left", LEFT_JAR, minimum);
    release("fixture.right", RIGHT_JAR, minimum);

    assertEquals("fixture.left", removed("fixture.left").removed().getFirst().id());
    assertLocked(List.of("fixture.base", "fixture.right"), List.of());
  }

  @Test
  void aFindingThatOnlyTheNewLockGivesRefuses() throws IOException {
    // Two IDs with one last segment stop a load before it looks for the missing jar.
    Files.delete(jar(release(KIT, KIT_JAR, "")));
    release("sample.kit", KIT_JAR, "");

    var finding = refused("sample.kit").getFirst();

    assertEquals(Code.LOCK_COMPONENT, finding.code(), finding.message());
    assertTrue(finding.message().contains(KIT), finding.message());
  }

  @Test
  void aLibraryOfAComponentCanGoInTheSameCommand() throws IOException {
    lock(KIT, KIT_JAR, Map.of());
    lock(TWIN, TWIN_JAR, ARCH_LIBRARY);

    assertRefusal(
        Cause.USED,
        "Remove fixture.twin in the same command, or keep fixture.kit.",
        refused(KIT).getFirst());
    assertEquals(2, removed(KIT, TWIN).removed().size());
  }

  @Test
  void blocksInAnyDimensionKeepTheComponent() throws IOException {
    lock(KIT, KIT_JAR, Map.of());
    built(
        "minecraft:the_nether",
        new Block("bay.tower", "kit:post"),
        new Block("bay.bell", "kit:rail"));

    assertRefusal(
        Cause.BUILT,
        "The world still has blocks of fixture.kit, built by the elements bell and tower. Add"
            + " fixture.kit to uses in world.ae again. If these elements are still in a design,"
            + " take them out. Plan and apply, then remove fixture.kit from uses and repeat this"
            + " command. These steps leave the blocks in the world. To take them out too, first"
            + " roll back the apply that built them.",
        refused(KIT).getFirst());
  }

  @Test
  void theStepsNameTheLibraryThatDeclaresABuiltElement() throws IOException {
    lock(KIT, KIT_JAR, ARCH_LIBRARY);
    uses("\"fixture.kit\"");
    built(OVERWORLD, new Block("bay.arch", "kit:post"), new Block("bay.bell", "kit:post"));

    var both = refused(KIT);

    assertEquals(List.of(Cause.USED, Cause.BUILT), both.stream().map(Finding::cause).toList());
    assertRefusal(
        Cause.BUILT,
        "built by the elements arch and bell. Remove fixture.kit under libraries in world.lock,"
            + " because that library declares the element arch. If the element bell is still in a"
            + " design, take it out. Plan and apply, then",
        both.getLast());
  }

  @Test
  void theStepsLeaveTheDesignsOutWhenTheLibraryDeclaresEveryElement() throws IOException {
    lock(KIT, KIT_JAR, ARCH_LIBRARY);
    built(OVERWORLD, new Block("bay.arch", "kit:post"));

    assertRefusal(
        Cause.BUILT,
        "because that library declares the element arch. Plan and apply, then",
        refused(KIT).getFirst());
  }

  @Test
  void blocksOfOthersDoNotKeepTheComponent() throws IOException {
    lock(KIT, KIT_JAR, Map.of());
    lock(TWIN, TWIN_JAR, Map.of());
    built(
        OVERWORLD,
        new Block("bay.bell", "twin:post"),
        new Block("bay.long", "kits:post"),
        new Block("bay.wall", "core:base"));
    components.remove(TWIN);
    writeLock();

    removed(KIT);

    assertLocked(List.of(), List.of());
  }

  @Test
  void aPendingChangeRefusesWithItsOwnFinding() throws IOException {
    lock(KIT, KIT_JAR, Map.of());
    Files.createFile(
        Files.createDirectories(root.resolve(".ae-world/ownership")).resolve("pending.json"));

    assertFalse(refused(KIT).getFirst().code() == Code.COMPONENT_REMOVAL);
  }

  @Test
  void anIndexThatCannotBeReadRefusesBesideTheOtherReasons() throws IOException {
    lock(KIT, KIT_JAR, Map.of());
    built(OVERWORLD, new Block("bay.bell", "kit:post"));
    Files.writeString(root.resolve(".ae-world/ownership/manifest.json"), "{}");
    uses("\"fixture.kit\"");

    var findings = refused(KIT);

    assertEquals(2, findings.size());
    assertRefusal(Cause.USED, "The world uses", findings.getFirst());
    assertEquals(Code.INDEX, findings.getLast().code());
  }

  @Test
  void aLibraryLockedByHandUnderTheIdIsNotTakenAway() throws IOException {
    lock(KIT, KIT_JAR, ARCH_LIBRARY);
    Fingerprint bare = lock("fixture.other", KIT_JAR, Map.of());
    components.remove("fixture.other");
    components.put(KIT, bare);
    writeLock();

    assertRefusal(
        Cause.LIBRARY_LOCKED,
        "The world locks a library under fixture.kit that did not come with the locked"
            + " fixture.kit. To keep that library, lock it under another ID.",
        refused(KIT).getFirst());
  }

  @Test
  void anEditedLibraryStaysLocked() throws IOException {
    lock(KIT, KIT_JAR, ARCH_LIBRARY);
    Path edited = Files.writeString(library(KIT).resolve("arch.ae"), "post mine {}\n");

    var finding = refused(KIT).getFirst();

    assertEquals(Code.LOCK_LIBRARY, finding.code());
    assertTrue(finding.message().contains("this removal would stop"), finding.message());
    assertEquals("post mine {}\n", Files.readString(edited));
  }

  @Test
  void aMissingJarHindersOnlyTheRemovalOfItsLibrary() throws IOException {
    Files.delete(jar(lock(KIT, KIT_JAR, Map.of())));
    assertEquals(Optional.empty(), removed(KIT).removed().getFirst().jar().release());

    Files.delete(jar(lock(KIT, KIT_JAR, ARCH_LIBRARY)));
    assertRefusal(
        Cause.LIBRARY_LOCKED,
        "The world does not hold the locked jar of fixture.kit, so its library cannot be checked.",
        refused(KIT).getFirst());
  }

  @Test
  void aLockThatChangedDuringTheRunStays() throws IOException {
    lock(KIT, KIT_JAR, Map.of());
    var layout = WorldLayout.open(root);
    var read = ((Outcome.Done<SiteLock.Present>) SiteLock.read(layout)).value();
    lock(TWIN, TWIN_JAR, Map.of());
    byte[] changed = Files.readAllBytes(root.resolve("world.lock"));

    var outcome = new ComponentRemover(layout).remove(List.of(KIT), read);

    var refused = assertInstanceOf(Outcome.Refused.class, outcome);
    assertRefusal(Cause.LOCK_CHANGED, "", (Finding) refused.findings().getFirst());
    assertArrayEquals(changed, Files.readAllBytes(root.resolve("world.lock")));
  }

  @Test
  void onlyUnusedSolvedDataAndStoresOfTheComponentAreNamed() throws IOException {
    lock(KIT, KIT_JAR, Map.of());
    Files.writeString(root.resolve("bay/tower.ae"), "post tower {}\n");
    Files.createDirectories(root.resolve("bay/data/stores/fixture.kit"));
    Files.createDirectories(root.resolve("bay/data/stores/fixture.twin"));
    solved("bell.dat", KIT);
    solved("tower.dat", KIT);
    solved("other.dat", TWIN);
    solved("unbound.dat", KIT);
    bindings(Map.of("bell.dat", "bay.bell", "tower.dat", "bay.tower", "other.dat", "bay.other"));

    assertEquals(
        List.of("bay/data/solved/bell.dat", "bay/data/stores/fixture.kit/"), removed(KIT).left());
    assertTrue(Files.exists(root.resolve("bay/data/solved/bell.dat")));
  }

  @Test
  void aSolvedFileWhosePathADesignStillContainsIsNotNamed() throws IOException {
    lock(KIT, KIT_JAR, Map.of());
    Files.writeString(root.resolve("bay/tower.ae"), "post tower { shape = \"solved/bell.dat\" }\n");
    solved("bell.dat", KIT);
    solved("gong.dat", KIT);
    bindings(Map.of("bell.dat", "bay.bell", "gong.dat", "bay.gong"));

    assertEquals(List.of("bay/data/solved/gong.dat"), removed(KIT).left());
  }

  @Test
  void noSolvedFileIsNamedWhileADesignCannotBeRead() throws IOException {
    lock(KIT, KIT_JAR, Map.of());
    Files.writeString(root.resolve("bay/tower.ae"), "post tower {\n");
    solved("bell.dat", KIT);
    bindings(Map.of("bell.dat", "bay.bell"));

    assertTrue(removed(KIT).left().isEmpty());
  }

  /// A solved file whose header has one group of the component, without any member.
  private void solved(String name, String component) throws IOException {
    String context =
        "{\"bounds\":[[0,0,0],[1,1,1]],\"groups\":[[\""
            + component
            + "\",\"routes\",true,[]]],\"member\":\"solved\",\"protections\":[]}";
    Path file = root.resolve("bay/data/solved").resolve(name);
    Files.createDirectories(file.getParent());
    Files.write(file, SolvedData.write(context.getBytes(StandardCharsets.UTF_8), new byte[] {1}));
  }

  /// The table that ties each solved file to one element, as accepting a solve writes it.
  private void bindings(Map<String, String> elements) throws IOException {
    var rows = new ArrayList<String>();
    for (var row : new TreeMap<>(elements).entrySet()) {
      String path = "data/solved/" + row.getKey();
      rows.add(
          "\""
              + path
              + "\":{\"bindings\":[[\""
              + row.getValue()
              + "\",\"shape\"]],\"file\":\""
              + Fingerprint.of(Files.readAllBytes(root.resolve("bay").resolve(path))).text()
              + "\"}");
    }
    Path table = root.resolve(".ae-world/bindings/bay.json");
    Files.createDirectories(table.getParent());
    Files.writeString(table, "{" + String.join(",", rows) + "}");
  }
}
