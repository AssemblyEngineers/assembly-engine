package org.assemblyengine.engine.plan;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonBoolean;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.engine.index.IndexFiles;
import org.assemblyengine.engine.language.Headers;
import org.assemblyengine.engine.language.OpenedWorld;
import org.assemblyengine.engine.layout.WorldFormat;
import org.assemblyengine.engine.store.LockHolder;
import org.assemblyengine.engine.world.WorldCreation;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Exercise both additions through the same fingerprint a command presents to the reader.
class AddAssemblyTest {
  private static final String DIMENSION = "minecraft:overworld";
  private static final Box BOUNDS = new Box(new Position(0, 16, 0), new Position(15, 31, 15));
  private static final Headers.Assembly LOFT = new Headers.Assembly("loft", DIMENSION, BOUNDS);
  private static final Headers.Assembly ROOF = new Headers.Assembly("roof", DIMENSION, BOUNDS);
  @TempDir Path root;
  private OpenedWorld world;

  @BeforeEach
  void createWorld() throws IOException {
    new WorldCreation(
            "hall", "bay", DIMENSION, new Box(new Position(0, 0, 0), new Position(15, 15, 15)))
        .create(root);
    world = OpenedWorld.open(root);
  }

  /// Include empty directories so a preview cannot leave even an empty store behind.
  private Map<Path, String> inventory() throws IOException {
    var files = new TreeMap<Path, String>();
    try (var paths = Files.walk(root)) {
      for (var file : paths.toList()) {
        files.put(
            root.relativize(file),
            Files.isDirectory(file)
                ? "directory"
                : Fingerprint.of(Files.readAllBytes(file)).text());
      }
    }
    return files;
  }

  private static JsonObject preview(AddAssembly.Report report) {
    return (JsonObject) report.data().members().get("preview");
  }

  private static JsonObject changes(AddAssembly.Report report) {
    return (JsonObject) preview(report).members().get("changes");
  }

  /// Recompute the digest independently of the confirmation command.
  private static Fingerprint fingerprint(AddAssembly.Report report) {
    var print = Fingerprint.of(preview(report));
    assertEquals(
        new JsonString(print.text()), report.data().members().get("fingerprint"), report.text());
    return print;
  }

  private static void refused(AddAssembly.Report report) {
    assertFalse(report.data().members().containsKey("fingerprint"));
    assertFalse(report.data().members().containsKey("next"));
    assertFalse(((JsonArray) preview(report).members().get("refusals")).elements().isEmpty());
  }

  @Test
  void firstPreviewShowsExactHeaderAndBothProtectionListsWithoutWriting() throws IOException {
    Files.writeString(
        root.resolve(ActivationDecision.SERVER),
        "{\"protections\":[{\"dimension\":\"minecraft:overworld\",\"max\":[4,1,1],\"min\":[4,1,1]}],\"site\":\"hall\"}");
    Files.writeString(
        root.resolve("bay/cells.ae"),
        "cells bay.b { box = { min = [1,1,1] max = [1,1,1] } block = \"minecraft:stone\" }");
    Files.writeString(
        root.resolve("bay/guard.ae"), "protection guard { box = { min = [5,1,1] max = [5,1,1] } }");
    Files.writeString(
        root.resolve("bay/exception.ae"),
        "protection passage { box = { min = [1,1,1] max = [1,1,1] } allows = [bay.b] }");
    var before = inventory();
    var report = AddAssembly.preview(world, LOFT);
    var print = fingerprint(report);
    assertEquals(before, inventory());
    assertEquals(report, AddAssembly.preview(world, LOFT));
    var next =
        "ae world add-assembly --assembly loft --dimension minecraft:overworld"
            + " --min 0,16,0 --max 15,31,15 --confirm "
            + print.text();
    assertEquals(new JsonString(next), report.data().members().get("next"));
    assertTrue(report.text().endsWith(next));
    assertTrue(report.text().contains("Deleting an element used to leave its blocks standing"));
    assertTrue(report.text().contains("Apply bay again"));
    assertTrue(report.text().contains("Undoing a conversion will be refused"));
    assertTrue(report.text().contains("bay.b"));
    assertTrue(report.text().contains("Added unconditional boxes"));
    assertTrue(report.text().contains("Earlier boxes still protected"));
    var boxes = (JsonObject) changes(report).members().get("protections");
    assertEquals(ProtectionShareFile.boxes(List.of(box(5))), boxes.members().get("added"));
    assertEquals(ProtectionShareFile.boxes(List.of(box(4))), boxes.members().get("retained"));
    var confirmed = AddAssembly.confirm(world, LOFT, print);
    assertEquals(preview(report), preview(confirmed));
    assertEquals(JsonBoolean.TRUE, confirmed.data().members().get("confirmed"));
    assertFalse(confirmed.data().members().containsKey("next"));
    var header = (JsonString) changes(report).members().get("header");
    assertEquals(header.value(), Files.readString(root.resolve("loft/assembly.ae")));
    assertEquals(List.of("shared_claims"), OpenedWorld.readAssembly(root, "loft").features());
    assertFalse(Files.exists(root.resolve(OpenedWorld.ACTIVATION)));
  }

  private static org.assemblyengine.sync.protocol.Box box(int x) {
    var at = new org.assemblyengine.sync.protocol.Position(x, 1, 1);
    return new org.assemblyengine.sync.protocol.Box(DIMENSION, at, at);
  }

  @Test
  void reportsCompletedChecksAndPublicationOnlyForTheFirstConfirmation() throws IOException {
    var print = fingerprint(AddAssembly.preview(world, LOFT));
    var stage = world.store().resolve(".activation-next");
    var marker = root.resolve(OpenedWorld.ACTIVATION);
    var events = new ArrayList<Integer>();
    var confirmed =
        AddAssembly.confirm(
            world,
            LOFT,
            print,
            (done, total) -> {
              assertEquals(12, total);
              assertEquals(events.size() + 1, done);
              events.add(done);
              assertEquals(done >= 5 && done < 11, Files.exists(stage));
              assertEquals(done >= 8 && done < 12, Files.exists(marker));
              assertEquals(done >= 11, Files.exists(root.resolve("loft/assembly.ae")));
            });
    assertEquals(print, fingerprint(confirmed));
    assertEquals(12, events.size());
    var shared = OpenedWorld.readAssembly(root, "loft");
    var further = fingerprint(AddAssembly.preview(shared, ROOF));
    fingerprint(AddAssembly.confirm(shared, ROOF, further, (done, _) -> events.add(done)));
    assertEquals(12, events.size());
  }

  @Test
  void reportsOnlyCompletedChecksWhenThePreviewChanges() throws IOException {
    var print = fingerprint(AddAssembly.preview(world, LOFT));
    var events = new ArrayList<Integer>();
    refused(AddAssembly.confirm(world, ROOF, print, (done, _) -> events.add(done)));
    assertEquals(List.of(1, 2, 3), events);
    assertFalse(Files.exists(world.store().resolve(".activation-next")));
    assertFalse(Files.exists(root.resolve(OpenedWorld.ACTIVATION)));
  }

  @Test
  void refusesChangedArgumentsAndDesignEvenWithIdenticalProtections() throws IOException {
    var print = fingerprint(AddAssembly.preview(world, LOFT));
    refused(AddAssembly.confirm(world, ROOF, print));
    refused(
        AddAssembly.confirm(
            world, new Headers.Assembly("loft", "minecraft:the_end", BOUNDS), print));
    Files.writeString(root.resolve("bay/guard.ae"), "protection boundary { box = snapshot }");
    var failed = AddAssembly.confirm(world, LOFT, print);
    refused(failed);
    assertTrue(failed.text().contains("Protection boundary"));
    assertTrue(
        failed.text().contains("ae plan --assembly bay --snapshot <hash> --registry <hash>"));
    Files.writeString(
        root.resolve("bay/guard.ae"), "protection guard { box = { min = [5,1,1] max = [5,1,1] } }");
    var guarded = fingerprint(AddAssembly.preview(world, LOFT));
    Files.writeString(root.resolve("bay/guard.ae"), "\n", StandardOpenOption.APPEND);
    refused(AddAssembly.confirm(world, LOFT, guarded));
    assertFalse(Files.exists(root.resolve("loft")));
    assertFalse(Files.exists(root.resolve(ActivationDecision.SHARES)));
  }

  @Test
  void refusesADeclarationChangedWhileConfirmationWaitsForTheWorldLock() throws Exception {
    var print = fingerprint(AddAssembly.preview(world, LOFT));
    var lock = root.resolve(ActivationDecision.INDEX + "lock");
    Files.createDirectories(lock.getParent());
    Files.createFile(lock);
    var waiting = new FutureTask<>(() -> AddAssembly.confirm(world, LOFT, print));
    try (var holder = LockHolder.exclusive(lock)) {
      var worker = Thread.ofPlatform().start(waiting);
      for (int attempts = 0; attempts < 500 && !acquiringLock(worker); attempts++) {
        Thread.sleep(10);
      }
      assertTrue(acquiringLock(worker), "Confirmation did not reach the index lock.");
      var format = root.resolve(ActivationDecision.FORMAT);
      Files.write(
          format, WorldFormat.withFeatures(Files.readAllBytes(format), List.of("shared_claims")));
      holder.release();
    }
    var report = waiting.get(10, TimeUnit.SECONDS);
    refused(report);
    assertTrue(report.text().contains("The world declaration changed"));
    assertFalse(Files.exists(root.resolve("loft")));
    assertFalse(Files.exists(root.resolve(OpenedWorld.ACTIVATION)));
  }

  /// The first declaration check precedes acquisition. The second runs after the lock is granted.
  private static boolean acquiringLock(Thread worker) {
    return Stream.of(worker.getStackTrace())
        .anyMatch(frame ->
            frame.getClassName().equals(IndexFiles.class.getName())
                && frame.getMethodName().equals("acquire"));
  }

  @Test
  void refusesRetainedViewAfterWorldRename() throws IOException {
    var print = fingerprint(AddAssembly.preview(world, LOFT));
    for (var path : List.of(OpenedWorld.WORLD, ActivationDecision.FORMAT)) {
      var file = root.resolve(path);
      Files.writeString(file, Files.readString(file).replace("hall", "shed"));
    }
    assertEquals("shed", OpenedWorld.open(root).world());
    refusesStaleView(print);
  }

  @Test
  void refusesRetainedViewAfterFeatureChange() throws IOException {
    var print = fingerprint(AddAssembly.preview(world, LOFT));
    Files.writeString(
        root.resolve(ActivationDecision.FORMAT),
        "{\"features\":[\"published_values\"],\"format\":2,\"world\":\"hall\"}");
    assertEquals(List.of("published_values"), OpenedWorld.open(root).features());
    refusesStaleView(print);
  }

  /// A stale view must not offer a command or create a writer lock.
  private void refusesStaleView(Fingerprint print) throws IOException {
    var before = inventory();
    refused(AddAssembly.preview(world, LOFT));
    refused(AddAssembly.confirm(world, LOFT, print));
    assertEquals(before, inventory());
  }

  @Test
  void furtherAdditionPreservesEveryExistingFileAndRejectsChangedEvidence() throws IOException {
    activate();
    var before = inventory();
    var report = AddAssembly.preview(world, ROOF);
    var print = fingerprint(report);
    assertEquals(before, inventory());
    var changes = (JsonObject) changes(report).members().get("files");
    assertEquals(List.of("roof/assembly.ae"), List.copyOf(changes.members().keySet()));
    var header = root.resolve("loft/assembly.ae");
    Files.writeString(header, Files.readString(header) + "\n");
    refused(AddAssembly.confirm(world, ROOF, print));
    Files.createDirectory(root.resolve("roof"));
    refused(AddAssembly.preview(world, ROOF));
    Files.delete(root.resolve("roof"));
    var updated = AddAssembly.preview(world, ROOF);
    var existing = inventory();
    var confirmed = AddAssembly.confirm(world, ROOF, fingerprint(updated));
    assertEquals(preview(updated), preview(confirmed));
    var after = inventory();
    after.remove(Path.of("roof"));
    after.remove(Path.of("roof/assembly.ae"));
    assertEquals(existing, after);
    refused(AddAssembly.confirm(world, ROOF, fingerprint(updated)));
  }

  @Test
  void refusesAnUnverifiedManifestEvenWithoutAnyCurrentOwners() throws IOException {
    var first = fingerprint(AddAssembly.preview(world, LOFT));
    var manifest = root.resolve(ActivationDecision.MANIFEST);
    Files.createDirectories(manifest.getParent());
    Files.writeString(manifest, "{}");
    refused(AddAssembly.confirm(world, LOFT, first));
    Files.delete(manifest);
    activate();
    var next = fingerprint(AddAssembly.preview(world, ROOF));
    Files.writeString(manifest, "{}");
    refused(AddAssembly.confirm(world, ROOF, next));
    assertEquals("{}", Files.readString(manifest));
    assertFalse(Files.exists(root.resolve("roof")));
  }

  @Test
  void refusesPendingWorkAndDamagedSharesBeforePublication() throws IOException {
    activate();
    var print = fingerprint(AddAssembly.preview(world, ROOF));
    var pending = root.resolve(SharedPublication.PENDING);
    Files.createFile(pending);
    refused(AddAssembly.preview(world, ROOF));
    refused(AddAssembly.confirm(world, ROOF, print));
    Files.delete(pending);
    var activation = root.resolve(OpenedWorld.ACTIVATION);
    Files.createFile(activation);
    refused(AddAssembly.preview(world, ROOF));
    refused(AddAssembly.confirm(world, ROOF, print));
    Files.delete(activation);
    var server = root.resolve(ActivationDecision.SERVER);
    var saved = Files.readAllBytes(server);
    Files.writeString(server, "{}");
    refused(AddAssembly.confirm(world, ROOF, print));
    Files.write(server, saved);
    Files.delete(root.resolve("bay/assembly.ae"));
    Files.delete(root.resolve("bay"));
    refused(AddAssembly.preview(world, new Headers.Assembly("bay", DIMENSION, BOUNDS)));
    assertFalse(Files.exists(root.resolve("roof")));
    assertArrayEquals(saved, Files.readAllBytes(server));
  }

  @Test
  void rejectsInvalidCreationArgumentsAndOccupiedPaths() throws IOException {
    for (var name : List.of("index", "receipts", "shared", "../outside")) {
      var addition = new Headers.Assembly(name, DIMENSION, BOUNDS);
      assertThrows(IllegalArgumentException.class, () -> AddAssembly.preview(world, addition));
    }
    var invalid = new Headers.Assembly("loft", "bad dimension", BOUNDS);
    assertThrows(IllegalArgumentException.class, () -> AddAssembly.preview(world, invalid));
    var print = fingerprint(AddAssembly.preview(world, LOFT));
    Files.writeString(root.resolve("loft"), "existing");
    refused(AddAssembly.confirm(world, LOFT, print));
    assertEquals("existing", Files.readString(root.resolve("loft")));
  }

  private void activate() throws IOException {
    var print = fingerprint(AddAssembly.preview(world, LOFT));
    fingerprint(AddAssembly.confirm(world, LOFT, print));
    world = OpenedWorld.readAssembly(root, "loft");
  }
}
