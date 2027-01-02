package org.assemblyengine.engine.conversion;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.WorldInspection;
import org.assemblyengine.engine.WorldLayout;
import org.assemblyengine.engine.conversion.evidence.ArchiveEntry;
import org.assemblyengine.engine.conversion.evidence.Baseline;
import org.assemblyengine.engine.conversion.evidence.ConversionInventory;
import org.assemblyengine.engine.conversion.evidence.SiteInventory;
import org.assemblyengine.engine.conversion.evidence.UndoArchive;
import org.assemblyengine.engine.index.IndexAcceptance;
import org.assemblyengine.engine.index.IndexChange;
import org.assemblyengine.engine.index.IndexFiles;
import org.assemblyengine.engine.index.IndexManifest;
import org.assemblyengine.engine.index.IndexReader;
import org.assemblyengine.engine.index.IndexView;
import org.assemblyengine.engine.language.OpenedWorld;
import org.assemblyengine.engine.language.SiteDirectory;
import org.assemblyengine.engine.layout.ElementScope;
import org.assemblyengine.engine.layout.WorldView;
import org.assemblyengine.engine.plan.PlanData;
import org.assemblyengine.engine.plan.cells.SharedRefresh;
import org.assemblyengine.engine.plan.directory.PlanReader;
import org.assemblyengine.engine.plan.directory.PlanReading;
import org.assemblyengine.engine.reader.Reading;
import org.assemblyengine.engine.receipt.ReceiptStore;
import org.assemblyengine.engine.receipt.StoredReceipt;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/// Exercise the public preview on original, unmodified fixture inputs.
class ConversionTest {
  /// Only the typed element changes. The same spelling in a reason stays intact.
  @Test
  void qualifiesDowngradesWithoutChangingReasonsOrOrder() {
    var scope = ElementScope.of("bay");
    var original = downgradeFile("floor");
    var order = Fingerprint.of(new JsonString("floor"));
    var files = Map.of("order.json", order, "downgrades.json", Fingerprint.of(original));
    assertEquals(
        Map.of("order.json", order, "downgrades.json", Fingerprint.of(downgradeFile("bay.floor"))),
        Comparisons.evidence(scope, files, original));
    var withoutDowngrades = Map.of("order.json", order);
    assertEquals(
        withoutDowngrades,
        Comparisons.evidence(scope, withoutDowngrades, new JsonObject(Map.of())));
    assertEquals(downgradeFile("floor"), original);
  }

  /// Two findings on one element retain their individual causes, codes and explanations.
  private static JsonObject downgradeFile(String element) {
    var entries =
        new JsonArray(
            List.of(
                new JsonObject(
                    Map.of(
                        "element", new JsonString(element),
                        "cause", new JsonString("open_seam"),
                        "code", new JsonString("AE4170"),
                        "reason", new JsonString("floor"))),
                new JsonObject(
                    Map.of(
                        "element", new JsonString(element),
                        "cause", new JsonString("unmet_support"),
                        "code", new JsonString("AE4171"),
                        "reason", new JsonString("floor needs support")))));
    return new JsonObject(Map.of("downgrades", entries));
  }

  @TempDir Path root;

  /// A stale confirmation cannot move a file. A successful undo restores every original byte.
  @Test
  void convertsAndRestoresTheCompleteDoorway() throws IOException {
    doorway();
    Files.createDirectories(root.resolve("data/empty"));
    Files.writeString(root.resolve("servers.json"), "private input");
    var first = Conversion.preview(root, "bay");
    Files.writeString(root.resolve("extra.ae"), "# additional design\n");
    assertEquals(
        new JsonString("refused"),
        Conversion.convert(root, "bay", fingerprint(first)).members().get("status"));
    var original = SiteInventory.original(root, "bay").entries();
    var preview = Conversion.preview(root, "bay");
    assertEquals(
        new JsonString("converted"),
        Conversion.convert(root, "bay", fingerprint(preview)).members().get("status"));
    assertEquals("hall", WorldLayout.open(root).world());
    assertFalse(Files.exists(root.resolve("site.ae")));
    var repeat = Conversion.review(root, "bay");
    var repeated = (JsonObject) repeat.result().members().get("preview");
    assertEquals(JsonNull.NULL, repeated.members().get("world"));
    assertEquals(JsonNull.NULL, repeated.members().get("dimension"));
    var refused = repeat.refusal().orElseThrow();
    assertEquals("world.ae", refused.path());
    assertEquals(
        "This folder is already a world. Run ae world inspect to see it.", refused.getMessage());
    var undo = Conversion.undoPreview(root);
    assertEquals(
        new JsonString("restored"),
        Conversion.undo(root, fingerprint(undo)).members().get("status"));
    assertRestored(original);
    assertEquals(
        "private input", Files.readString(root.resolve("servers.json"), StandardCharsets.UTF_8));
    assertFalse(Files.exists(root.resolve("world.ae")));
    assertFalse(Files.exists(root.resolve(".ae-world")));
  }

  private static String fingerprint(JsonObject result) {
    return ((JsonString) result.members().get("fingerprint")).value();
  }

  /// The only additional path is the shared lock created by the conversion itself.
  private void assertRestored(List<ArchiveEntry> original) throws IOException {
    var restored = SiteInventory.original(root, "bay");
    assertEquals(0, Files.size(root.resolve(AcceptLock.FILE)));
    restored.omitTemporary(List.of(AcceptLock.FILE));
    assertEquals(original, restored.entries());
  }

  /// Keep an unrelated file and its original directory across both operations.
  @Test
  void preservesMixedDirectoriesWithoutClaimingUnrelatedFiles() throws IOException {
    doorway();
    var directory = Files.createDirectories(root.resolve("nested/design"));
    Path note = Files.writeString(directory.resolve("notes.txt"), "personal notes");
    Files.writeString(directory.resolve("part.ae"), "cells part {}");
    var before = SiteInventory.original(root, "bay").entries();
    var preview = Conversion.preview(root, "bay");
    assertEquals(
        new JsonString("converted"),
        Conversion.convert(root, "bay", fingerprint(preview)).members().get("status"));
    assertTrue(Files.isRegularFile(root.resolve("bay/nested/design/part.ae")));
    assertFalse(Files.exists(root.resolve("bay/nested/design/notes.txt")));
    assertEquals("personal notes", Files.readString(note, StandardCharsets.UTF_8));
    var undo = Conversion.undoPreview(root);
    assertEquals(
        new JsonString("restored"),
        Conversion.undo(root, fingerprint(undo)).members().get("status"));
    assertRestored(before);
    assertEquals("personal notes", Files.readString(note, StandardCharsets.UTF_8));
  }

  /// Ignore rules can hide a moved design or expose private artifacts without changing the rules.
  @Test
  void previewsIgnoreRulesWithoutRewritingThem() throws IOException {
    doorway();
    Path rules = root.resolve(".gitignore");
    String text = "bay/*.ae\n!bay/assembly.ae\nother/\n";
    Files.writeString(rules, text);
    var proposal = Conversion.prepare(root, "bay");
    String warnings = proposal.preview().members().get("warnings").toString();
    assertTrue(warnings.contains("bay/doorway.ae"));
    assertFalse(warnings.contains("bay/assembly.ae"));
    assertTrue(warnings.contains(".ae-world/undo.pack"));
    assertFalse(warnings.contains("other/"));
    assertEquals(
        new JsonString("converted"),
        Conversion.convert(root, "bay", Fingerprint.of(proposal.preview()).text())
            .members()
            .get("status"));
    assertEquals(text, Files.readString(rules, StandardCharsets.UTF_8));
    var undo = Conversion.undoPreview(root);
    assertEquals(
        new JsonString("restored"),
        Conversion.undo(root, fingerprint(undo)).members().get("status"));
    assertEquals(text, Files.readString(rules, StandardCharsets.UTF_8));
  }

  /// The fixture supplies each input tree and the exact expected generated evidence.
  private JsonObject doorway() throws IOException {
    Path fixtures = Path.of(System.getProperty("assembly.fixtureRoot"));
    var fixture =
        (JsonObject)
            ((ReadResult.Accepted)
                    CanonicalJson.readValue(
                        Files.readAllBytes(fixtures.resolve("worlds/doorway.json"))))
                .value();
    var inputs = (JsonObject) fixture.members().get("input");
    for (var input : inputs.members().entrySet()) {
      Path base = fixtures.resolve(input.getKey());
      Path target = root.resolve(((JsonString) input.getValue()).value());
      Files.createDirectories(target);
      try (var paths = Files.walk(base)) {
        for (Path path : paths.filter(p -> !p.equals(base)).toList()) {
          Files.copy(path, target.resolve(base.relativize(path)));
        }
      }
    }
    return (JsonObject) fixture.members().get("expected");
  }

  /// A modified inventory cannot hide a historical record that remains in the checked archive.
  @Test
  void checksTheOriginalInventoryIndependentlyOfCurrentDesigns(@TempDir Path world)
      throws IOException {
    var layout = convertedDoorway(world);
    var inventory = ConversionInventory.read(layout).orElseThrow();
    assertTrue(
        inventory.files().containsKey(".ae-world/history/entries/r-000000000001/receipt.json"));
    Files.writeString(world.resolve("bay/doorway.ae"), "cells changed {}");
    assertTrue(ConversionInventory.read(layout).isPresent());
    Path record = world.resolve(Baseline.PATH);
    var baseline = Files.readAllBytes(record);
    var entries =
        SiteInventory.converted(layout).entries().stream()
            .filter(e -> !e.path().endsWith("receipt.json"))
            .toList();
    Files.write(record, CanonicalJson.write(Baseline.json("hall", entries)));
    assertTrue(ConversionInventory.read(layout).isEmpty());
    Files.write(record, baseline);
    Files.delete(world.resolve(UndoArchive.ARCHIVE));
    assertTrue(ConversionInventory.read(layout).isPresent());
    Files.delete(record);
    assertTrue(ConversionInventory.read(layout).isEmpty());
  }

  private WorldLayout convertedDoorway(Path world) throws IOException {
    doorway();
    return projectDoorway(world);
  }

  /// Read the projected history independently of the ownership comparison at conversion.
  private WorldLayout projectDoorway(Path world) throws IOException {
    var proposal = Conversion.prepare(root, "bay");
    var target = proposal.target();
    for (String path : target.directories()) Files.createDirectories(world.resolve(path));
    for (var entry : proposal.inputs().entries()) {
      if (entry.fingerprint().isPresent() && target.moves().containsKey(entry.path())) {
        Files.copy(root.resolve(entry.path()), world.resolve(target.moves().get(entry.path())));
      }
    }
    for (var file : target.generated().entrySet())
      Files.write(world.resolve(file.getKey()), file.getValue());
    try (var out = Files.newOutputStream(world.resolve(UndoArchive.ARCHIVE))) {
      UndoArchive.write(root, proposal.inputs().entries(), out);
    }
    return WorldLayout.open(world);
  }

  @Test
  void checksTheSealedOriginAfterFeaturesAndRemovalOfTheConvertedAssembly(@TempDir Path parent)
      throws IOException {
    var world = Files.createDirectory(parent.resolve("world"));
    convertedDoorway(world);
    var format = world.resolve(".ae-world/format.json");
    String original = Files.readString(format);
    for (String feature : List.of("published_values", "shared_claims")) {
      Files.writeString(
          format, original.replace("\"features\":[]", "\"features\":[\"" + feature + "\"]"));
      var view = org.assemblyengine.engine.language.OpenedWorld.readAssembly(world, "bay");
      assertTrue(ConversionInventory.read(view).isPresent());
      assertEquals(new JsonString("world"), WorldInspection.inspect(world).members().get("kind"));
      String enabled = Files.readString(format);
      Files.writeString(format, enabled.replace("\"receipts\":1", "\"receipts\":0"));
      assertEquals(new JsonString("invalid"), WorldInspection.inspect(world).members().get("kind"));
      Files.writeString(format, enabled);
      var review = Conversion.undoReview(world);
      assertEquals(0, review.createdFiles());
      assertEquals(0, review.stagingBytes());
      var preview = (JsonObject) review.result().members().get("preview");
      var refusals = (JsonArray) preview.members().get("refusals");
      var issue = (JsonObject) refusals.elements().getFirst();
      assertEquals(new JsonString(".ae-world/format.json"), issue.members().get("path"));
      assertEquals(
          new JsonString(
              "Cannot undo conversion with "
                  + feature
                  + " enabled. Later work in this world depends on these features. "
                  + "Run ae world inspect to see the current world."),
          issue.members().get("reason"));
      var refusal = Conversion.undo(world, "stale").members();
      assertEquals(new JsonString("refused"), refusal.get("status"));
      assertTrue(refusal.toString().contains(feature));
    }
    var header = world.resolve("bay/assembly.ae");
    Files.createDirectory(world.resolve("amber"));
    Files.writeString(
        world.resolve("amber/assembly.ae"), Files.readString(header).replace("bay", "amber"));
    Files.delete(header);
    var sibling = org.assemblyengine.engine.language.OpenedWorld.readAssembly(world, "amber");
    assertEquals("bay", sibling.origin().orElseThrow().scope().assembly());
    var history = new ReceiptStore(sibling);
    var receipts = ((Reading.Accepted<List<StoredReceipt>>) history.read()).value();
    assertEquals("bay", receipts.getFirst().claimEntry().orElseThrow().assembly());
    var plan = PlanReader.read(sibling, receipts.getFirst().planId());
    var imported = ((Reading.Accepted<PlanReading.Accepted>) plan).value();
    assertTrue(imported.declared().elements().contains("bay.doorway"));
    assertTrue(IndexReader.whole(sibling, receipts) instanceof Reading.Accepted<?>);
    assertTrue(sibling.designPaths().isEmpty());
    assertEquals(new JsonString("world"), WorldInspection.inspect(world).members().get("kind"));
    var enabled = Files.readString(format);
    Files.writeString(format, enabled.replace("\"assembly\":\"bay\"", "\"assembly\":\"amber\""));
    assertEquals(new JsonString("invalid"), WorldInspection.inspect(world).members().get("kind"));
    Files.writeString(format, enabled);
    var entries = world.resolve(".ae-world/history/entries");
    var first = entries.resolve("r-000000000001");
    for (Path removed : List.of(first, entries)) {
      var saved = Files.move(removed, parent.resolve("saved"));
      assertTrue(history.read() instanceof Reading.Refused<?>);
      assertEquals(new JsonString("invalid"), WorldInspection.inspect(world).members().get("kind"));
      Files.move(saved, removed);
      assertEquals(new JsonString("world"), WorldInspection.inspect(world).members().get("kind"));
    }
    var receipt = world.resolve(".ae-world/history/entries/r-000000000001/receipt.json");
    Files.writeString(receipt, Files.readString(receipt).replace("done", "failed"));
    var invalid = WorldInspection.inspect(world).members();
    assertEquals(new JsonString("invalid"), invalid.get("kind"));
    assertEquals(new JsonString(SiteDirectory.relative(world, receipt)), invalid.get("path"));
  }

  /// A surviving second receipt must not be mistaken for a complete first entry.
  @Test
  void identifiesTheFirstMissingImportedReceipt(@TempDir Path world) throws IOException {
    doorway();
    String second = "receipts/r-000000000002";
    Path fixture = Path.of(System.getProperty("assembly.fixtureRoot"), "receipt/doorway-twice");
    Files.createDirectory(root.resolve(second));
    for (String file : List.of("receipt.json", "request.json")) {
      Files.copy(fixture.resolve(second).resolve(file), root.resolve(second).resolve(file));
    }
    projectDoorway(world);
    var format = world.resolve(".ae-world/format.json");
    Files.writeString(
        format,
        Files.readString(format).replace("\"features\":[]", "\"features\":[\"shared_claims\"]"));
    assertEquals(new JsonString("world"), WorldInspection.inspect(world).members().get("kind"));
    String first = ".ae-world/history/entries/r-000000000001";
    Files.move(world.resolve(first), world.resolve("saved"));
    var invalid = WorldInspection.inspect(world).members();
    assertEquals(new JsonString("invalid"), invalid.get("kind"));
    assertEquals(new JsonString(first), invalid.get("path"));
    assertEquals(new JsonString(first + " is missing"), invalid.get("reason"));
  }

  /// A still-imported manifest is checked against local names, even when opened from a sibling.
  @Test
  void preparesImportedOwnershipWithItsOriginalIdentity(@TempDir Path parent) throws IOException {
    var world = Files.createDirectory(parent.resolve("world"));
    convertedDoorway(world);
    var existing = OpenedWorld.open(world);
    var store = new ReceiptStore(existing);
    var receipts = ((Reading.Accepted<List<StoredReceipt>>) store.read()).value();
    var index = ((Reading.Accepted<IndexView>) IndexReader.whole(existing, receipts)).value();
    var directory = world.resolve(".ae-world/ownership");
    var before = Files.readAllBytes(directory.resolve("manifest.json"));
    var activation = SharedRefresh.prepareActivation(existing, index, receipts);
    assertEquals(Fingerprint.of(before), activation.previous().orElseThrow());
    assertTrue(activation.removeScope());
    assertArrayEquals(before, Files.readAllBytes(directory.resolve("manifest.json")));
    var scope = directory.resolve("scope.json");
    assertTrue(Files.exists(scope));
    Files.delete(scope);
    Files.createDirectory(directory.resolve("heads"));
    for (var file : activation.files().entrySet()) {
      Files.write(directory.resolve(file.getKey()), file.getValue());
    }
    var format = world.resolve(".ae-world/format.json");
    Files.writeString(
        format,
        Files.readString(format).replace("\"features\":[]", "\"features\":[\"shared_claims\"]"));
    var sibling = Files.createDirectory(world.resolve("blue"));
    Files.writeString(
        sibling.resolve("assembly.ae"),
        Files.readString(world.resolve("bay/assembly.ae"))
            .replace("assembly bay", "assembly blue"));
    Files.delete(world.resolve("bay/assembly.ae"));
    var view = OpenedWorld.readAssembly(world, "blue");
    var inventory = ((Reading.Accepted<IndexReader.Inventory>) IndexReader.inventory(view)).value();
    var checked = inventory.receipts();
    var after = inventory.index();
    assertEquals(Map.of("bay.doorway", 1), after.manifest().elements());
    new SharedRefresh().verifyHistory(view, after, checked);
  }

  /// An ordinary acceptance replaces the sealed manifest while keeping the imported pointer.
  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void activatesAfterAcceptingTheConvertedOwner(boolean all, @TempDir Path parent)
      throws IOException {
    var world = Files.createDirectory(parent.resolve("world"));
    var layout = convertedDoorway(world);
    var store = new ReceiptStore(layout);
    var receipts = ((Reading.Accepted<List<StoredReceipt>>) store.read()).value();
    var original = ((Reading.Accepted<IndexView>) IndexReader.whole(layout, receipts)).value();
    var chunk = original.chunks().firstEntry();
    var records = all ? chunk.getValue() : List.of(chunk.getValue().getFirst());
    var change = IndexChange.accept(original, new TreeMap<>(Map.of(chunk.getKey(), records)));
    var manifest = change.manifest();
    var retired =
        records.stream()
            .map(record ->
                new IndexAcceptance.Accepted(
                    record.position(),
                    List.of(),
                    "bay.doorway",
                    PlanData.AIR,
                    PlanData.STONE,
                    manifest.roles().firstKey(),
                    manifest.receipt()))
            .toList();
    var acceptance =
        new IndexAcceptance(
            Fingerprint.of(manifest.bytes(layout)).text(),
            layout.dimension(),
            manifest.receipt(),
            retired,
            Fingerprint.of(new byte[0]).text(),
            1);
    try (var lock = IndexFiles.lock(layout)) {
      IndexFiles.accept(lock, world, store, receipts, change, IndexAcceptance.path(1), acceptance);
    }
    var existing = OpenedWorld.open(world);
    var accepted = ((Reading.Accepted<IndexView>) IndexReader.whole(existing, receipts)).value();
    var directory = world.resolve(".ae-world/ownership");
    var file = directory.resolve("manifest.json");
    var acceptancePath = directory.resolve(IndexAcceptance.path(1));
    var before = Files.readAllBytes(acceptancePath);
    var activation = SharedRefresh.prepareActivation(existing, accepted, receipts);
    assertEquals(acceptance.after(), activation.previous().orElseThrow().text());
    assertFalse(activation.removeScope());
    assertEquals(all ? 3 : 4, activation.files().size());
    assertArrayEquals(before, Files.readAllBytes(acceptancePath));
    var format = world.resolve(".ae-world/format.json");
    Files.writeString(
        format,
        Files.readString(format).replace("\"features\":[]", "\"features\":[\"shared_claims\"]"));
    var view = OpenedWorld.readAssembly(world, "bay");
    Files.createDirectory(directory.resolve("heads"));
    for (var entry : activation.files().entrySet()) {
      Files.write(directory.resolve(entry.getKey()), entry.getValue());
    }
    var value = ((ReadResult.Accepted) CanonicalJson.read(Files.readAllBytes(file))).value();
    var fields = new TreeMap<>(((JsonObject) value).members());
    var inventory = ((Reading.Accepted<IndexReader.Inventory>) IndexReader.inventory(view)).value();
    var checked = inventory.receipts();
    var after = inventory.index();
    assertEquals(
        List.of(manifest.receipt(), IndexAcceptance.id(1)),
        after.manifest().heads().orElseThrow().stream().map(IndexManifest.Head::id).toList());
    new SharedRefresh().verifyHistory(view, after, checked);
    fields.put("next_role", new JsonInteger(99));
    Files.write(file, CanonicalJson.write(new JsonObject(fields)));
    assertTrue(IndexReader.inventory(view) instanceof Reading.Refused<?>);
  }

  @Test
  void refusesAnExtraOriginalHeader(@TempDir Path parent) throws IOException {
    Path world = Files.createDirectory(parent.resolve("world"));
    convertedDoorway(world);
    Files.copy(root.resolve("site.ae"), world.resolve("site.ae"));
    refusesConflict(
        world, "This world is already converted. Move site.ae out of the world folder.");
  }

  @Test
  void refusesAnOriginalCheckpointOverTheConvertedStore(@TempDir Path parent) throws IOException {
    Path world = Files.createDirectory(parent.resolve("world"));
    convertedDoorway(world);
    Files.delete(world.resolve("world.ae"));
    Files.delete(world.resolve("bay/assembly.ae"));
    Files.delete(world.resolve("bay/doorway.ae"));
    Files.copy(root.resolve("site.ae"), world.resolve("site.ae"));
    Files.copy(root.resolve("doorway.ae"), world.resolve("doorway.ae"));
    refusesConflict(
        world,
        "An old checkpoint has replaced the converted design. "
            + "Restore the complete converted world from backup.");
  }

  private static void refusesConflict(Path world, String reason) throws IOException {
    var before = inventory(world.getParent());
    var inspection = WorldInspection.inspect(world).members();
    assertEquals(new JsonString("invalid"), inspection.get("kind"));
    assertEquals(new JsonString("site.ae"), inspection.get("path"));
    assertEquals(new JsonString(reason), inspection.get("reason"));
    assertEquals(
        reason, assertThrows(WorldView.Invalid.class, () -> WorldLayout.open(world)).getMessage());
    var convert = Conversion.preview(world, "bay");
    var undo = Conversion.undoPreview(world);
    var finding =
        new JsonObject(Map.of("path", new JsonString("site.ae"), "reason", new JsonString(reason)));
    for (var envelope : List.of(convert, undo)) {
      var preview = (JsonObject) envelope.members().get("preview");
      assertEquals(new JsonArray(List.of(finding)), preview.members().get("refusals"));
      assertEquals(new JsonString("hall"), preview.members().get("world"));
      assertEquals(new JsonString("bay"), preview.members().get("assembly"));
      assertEquals(new JsonString("minecraft:overworld"), preview.members().get("dimension"));
      assertEquals(new JsonArray(List.of()), preview.members().get("moves"));
      assertEquals(new JsonArray(List.of()), preview.members().get("remove"));
      assertEquals(new JsonArray(List.of()), preview.members().get("create"));
      assertEquals(Fingerprint.of(preview).text(), fingerprint(envelope));
    }
    var refused =
        new JsonObject(
            Map.of("status", new JsonString("refused"), "reason", new JsonString(reason)));
    assertEquals(refused, Conversion.convert(world, "bay", fingerprint(convert)));
    assertEquals(refused, Conversion.undo(world, fingerprint(undo)));
    assertEquals(refused, Conversion.convert(world, "bay", "stale"));
    assertEquals(refused, Conversion.undo(world, "stale"));
    assertEquals(refused, Conversion.recover(world));
    assertEquals(before, inventory(world.getParent()));
  }

  /// Include empty directories, hidden files and any sibling staging created by a command.
  private static List<ArchiveEntry> inventory(Path parent) throws IOException {
    var entries = new ArrayList<ArchiveEntry>();
    try (var paths = Files.walk(parent)) {
      for (Path path : paths.filter(p -> !p.equals(parent)).sorted().toList()) {
        entries.add(ArchiveEntry.inspect(parent, parent.relativize(path).toString()));
      }
    }
    return entries;
  }

  @Test
  void distinguishesAnOriginalSiteAndAnInterruptedConversion(@TempDir Path world)
      throws IOException {
    convertedDoorway(world);
    assertEquals(
        new JsonString("convertible"), WorldInspection.inspect(root).members().get("kind"));
    Files.copy(root.resolve("site.ae"), world.resolve("site.ae"));
    Files.createFile(world.resolve(Journal.MARKER));
    assertEquals(
        new JsonString("interrupted"), WorldInspection.inspect(world).members().get("kind"));
    var interrupted = assertThrows(WorldView.Invalid.class, () -> WorldLayout.open(world));
    assertEquals(Journal.MARKER, interrupted.path());
  }

  /// A pre-formatting inventory seals the original multiline bounds, including whitespace.
  @Test
  void restoresAnEarlierProjectionWithMultilineBounds() throws IOException {
    doorway();
    Conversion.convert(root, "bay", fingerprint(Conversion.preview(root, "bay")));
    Path header = root.resolve("bay/assembly.ae");
    String canonical = Fingerprint.of(Files.readAllBytes(header)).text();
    Files.writeString(
        header,
        """
        assembly bay {
          dimension = "minecraft:overworld"
          bounds = {
            min = [0, -1, 0]
            max = [15, 15, 15]
          }
        }
        """);
    Path baseline = root.resolve(Baseline.PATH);
    Files.writeString(
        baseline,
        Files.readString(baseline)
            .replace(canonical, Fingerprint.of(Files.readAllBytes(header)).text()));
    var undo = Conversion.undoPreview(root);
    assertEquals(
        new JsonString("restored"),
        Conversion.undo(root, fingerprint(undo)).members().get("status"));
  }

  /// The original receipt, owner table and plan must survive, including their existing digests.
  @Test
  void projectsTheDoorwayFixtureWithoutWriting() throws IOException {
    var expected = doorway();
    var inputs = SiteInventory.original(root, "bay").entries();
    var proposal = Conversion.prepare(root, "bay");
    var generated = proposal.target().generated();
    for (String path :
        java.util.List.of(
            "world.ae",
            "bay/assembly.ae",
            ".ae-world/format.json",
            ".ae-world/ownership/scope.json")) {
      var value = expected.members().get(path);
      byte[] bytes =
          value instanceof JsonString header
              ? header.value().getBytes(StandardCharsets.UTF_8)
              : CanonicalJson.write(value);
      assertArrayEquals(bytes, generated.get(path), path);
    }
    var preview = proposal.preview().members();
    assertEquals(new JsonInteger(0), preview.get("block_writes"));
    assertEquals(new JsonArray(java.util.List.of()), preview.get("refusals"));
    assertEquals(
        new JsonObject(Map.of("doorway", new JsonString("bay.doorway"))), preview.get("names"));
    assertEquals(inputs, SiteInventory.original(root, "bay").entries());
    assertFalse(Files.exists(root.resolve(".ae-world")));
    assertFalse(Files.exists(root.resolve(".ae/index")));
  }

  /// Only managed bytes affect the confirmation, including empty paths and the first free spelling.
  @Test
  void bindsTheFingerprintToManagedInputsAndTheChosenDesignPath() throws IOException {
    doorway();
    Files.writeString(root.resolve("assembly.ae"), "cells example {}");
    Files.createDirectories(root.resolve("assembly_design.ae"));
    Files.writeString(root.resolve("assembly_design.ae/part.ae"), "cells extra {}");
    var result = Conversion.preview(root, "bay").members();
    var preview = (JsonObject) result.get("preview");
    assertEquals(new JsonString(Fingerprint.of(preview).text()), result.get("fingerprint"));
    var target = Conversion.prepare(root, "bay").target();
    assertEquals("bay/assembly_design_2.ae", target.moves().get("assembly.ae"));
    Files.writeString(root.resolve("servers.json"), "sample_secret_value");
    assertEquals(
        result.get("fingerprint"), Conversion.preview(root, "bay").members().get("fingerprint"));
    Files.createDirectories(root.resolve("data/empty"));
    assertNotEquals(
        result.get("fingerprint"), Conversion.preview(root, "bay").members().get("fingerprint"));
    assertFalse(
        new String(CanonicalJson.write(preview), StandardCharsets.UTF_8)
            .contains("sample_secret_value"));
  }

  /// Derive the existing fixture's binding through the same reader used for freshness.
  @Test
  void bindsTheOriginalSolvedBytesToTheDeclaredConsumer() throws IOException {
    solved();
    var proposal = Conversion.prepare(root, "bay");
    var binding = proposal.target().generated().get(".ae-world/bindings/bay.json");
    assertEquals(
        "{\"data/solved/front.solved\":{\"bindings\":[[\"bay.front\",\"solved\"]],"
            + "\"file\":\"sha256:0440c672e5b1d1217316fac236017ed273c96e000124f31cf411d98f319e2d25\"}}",
        new String(binding, StandardCharsets.UTF_8));
    assertEquals(new JsonArray(java.util.List.of()), proposal.preview().members().get("refusals"));
    assertEquals(
        "bay/data/solved/front.solved", proposal.target().moves().get("data/solved/front.solved"));
  }

  /// Use the existing synthetic component and its unmodified declared solve.
  private void solved() throws IOException {
    Path base =
        Path.of(System.getProperty("assembly.fixtureRoot"), "plan/planned-solved-over-file/site");
    try (var paths = Files.walk(base)) {
      for (Path path : paths.filter(p -> !p.equals(base)).toList()) {
        Files.copy(path, root.resolve(base.relativize(path)));
      }
    }
  }

  /// Missing component evidence does not prove a solved file is orphaned.
  @Test
  void preservesUnavailableSolvedEvidence() throws IOException {
    solved();
    try (var jars = Files.list(root.resolve(".ae/components"))) {
      Files.delete(jars.findFirst().orElseThrow());
    }
    var proposal = Conversion.prepare(root, "bay");
    assertEquals(new JsonArray(java.util.List.of()), proposal.preview().members().get("refusals"));
    assertTrue(proposal.preview().members().get("warnings").toString().contains("front.solved"));
  }

  /// Updating a table and its inventory digest together cannot authorize undo.
  @Test
  void refusesSelfCertifiedBindingChanges() throws IOException {
    solved();
    var preview = Conversion.preview(root, "bay");
    assertEquals(
        new JsonString("converted"),
        Conversion.convert(root, "bay", fingerprint(preview)).members().get("status"));
    Path table = root.resolve(".ae-world/bindings/bay.json");
    String original = Files.readString(table, StandardCharsets.UTF_8);
    Files.writeString(table, original.replace("bay.front", "bay.other"));
    Path baseline = root.resolve(Baseline.PATH);
    Files.writeString(
        baseline,
        Files.readString(baseline, StandardCharsets.UTF_8)
            .replace(
                Fingerprint.of(original.getBytes(StandardCharsets.UTF_8)).text(),
                Fingerprint.of(Files.readAllBytes(table)).text()));
    assertTrue(
        Undo.prepare(root).preview().members().get("refusals").toString().contains("bindings"));
  }

  /// A 0.5.1 index check creates empty locks in both working directories.
  @Test
  void restoresWithLegacyLocksInTheWorldAndAssembly() throws IOException {
    doorway();
    var original = SiteInventory.original(root, "bay").entries();
    Conversion.convert(root, "bay", fingerprint(Conversion.preview(root, "bay")));
    var locks = List.of(root.resolve(".ae/index/lock"), root.resolve("bay/.ae/index/lock"));
    for (Path lock : locks)
      Files.createFile(Files.createDirectories(lock.getParent()).resolve("lock"));
    Files.createFile(root.resolve(".ae-world/.publish.lock"));
    Files.createFile(root.resolve(".ae-world/snapshots/.plan.lock"));
    Files.createFile(root.resolve(".ae-world/ownership/lock"));
    assertEquals("hall", WorldLayout.open(root).world());
    var undo = Conversion.undoPreview(root);
    assertEquals(
        new JsonString("restored"),
        Conversion.undo(root, fingerprint(undo)).members().get("status"));
    for (Path lock : locks) assertEquals(0, Files.size(lock));
    for (var entry : original) assertEquals(entry, ArchiveEntry.inspect(root, entry.path()));
    assertFalse(Files.exists(root.resolve(".ae-world")));
  }

  /// An occupied legacy store must never pass as an incidental lock.
  @Test
  void refusesOtherLegacyInputsInsideTheAssembly() throws IOException {
    doorway();
    Conversion.convert(root, "bay", fingerprint(Conversion.preview(root, "bay")));
    Path lock = Files.createDirectories(root.resolve("bay/.ae/index")).resolve("lock");
    Files.writeString(lock, "occupied");
    assertTrue(
        Undo.prepare(root)
            .preview()
            .members()
            .get("refusals")
            .toString()
            .contains("bay/.ae/index/lock"));
    Files.writeString(lock, "");
    Files.writeString(lock.resolveSibling("pending.json"), "{}");
    assertTrue(
        Undo.prepare(root).preview().members().get("refusals").toString().contains("pending.json"));
    assertTrue(Files.exists(root.resolve("world.ae")));
  }

  /// Undo must inspect a large incidental file before it can refuse the occupied lock.
  @Test
  void refusesALargeSparseAssemblyLockDuringPreview() throws IOException {
    doorway();
    Conversion.convert(root, "bay", fingerprint(Conversion.preview(root, "bay")));
    Path lock = Files.createDirectories(root.resolve("bay/.ae/index")).resolve("lock");
    long size = 128L * 1024 * 1024;
    try (var file = new RandomAccessFile(lock.toFile(), "rw")) {
      file.setLength(size);
    }
    var preview = (JsonObject) Conversion.undoPreview(root).members().get("preview");
    assertTrue(preview.members().get("refusals").toString().contains("bay/.ae/index/lock"));
    assertEquals(size, Files.size(lock));
  }

  /// Original lock bytes must still match before the first undo mutation.
  @Test
  void refusesAnEditedOriginalLock() throws IOException {
    doorway();
    Path lock = Files.createDirectories(root.resolve(".ae/index")).resolve("lock");
    Files.writeString(lock, "original");
    var preview = Conversion.preview(root, "bay");
    Conversion.convert(root, "bay", fingerprint(preview));
    Files.writeString(lock, "changed");
    var undo = Conversion.undoPreview(root);
    assertEquals(
        new JsonString("refused"),
        Conversion.undo(root, fingerprint(undo)).members().get("status"));
    assertTrue(Files.exists(root.resolve("world.ae")));
    assertFalse(Files.exists(root.resolve(Journal.MARKER)));
  }

  /// A second original root and a retained link must each prevent publication.
  @Test
  void refusesNestedSitesAndRetainedLinks() throws IOException {
    doorway();
    Path nested = Files.createDirectories(root.resolve("data/copy")).resolve("site.ae");
    Files.copy(root.resolve("site.ae"), nested);
    assertTrue(Conversion.prepare(root, "bay").inputs().refusals().contains("data/copy/site.ae"));
    Files.delete(nested);
    Files.createSymbolicLink(root.resolve("visible"), root.resolve("site.ae"));
    assertTrue(Conversion.prepare(root, "bay").inputs().refusals().contains("visible"));
  }

  /// A legal assembly name can also be a former top-level directory name.
  @Test
  void restoresAHeaderOnlySiteWithAnAssemblyNamedData() throws IOException {
    convertHeaderOnlyDataAssembly();
    var undo = Conversion.undoPreview(root);
    assertEquals(
        new JsonString("restored"),
        Conversion.undo(root, fingerprint(undo)).members().get("status"));
    assertFalse(Files.exists(root.resolve("data")));
  }

  /// A partial lock chain cannot survive undo as an unlisted legacy data directory.
  @Test
  void refusesIncompleteAssemblyLockChainsBeforeUndo() throws IOException {
    convertHeaderOnlyDataAssembly();
    for (String path : List.of("data/.ae", "data/.ae/index")) {
      Files.createDirectory(root.resolve(path));
      var undo = Conversion.undoPreview(root);
      assertEquals(
          new JsonString("refused"),
          Conversion.undo(root, fingerprint(undo)).members().get("status"));
      assertTrue(Files.exists(root.resolve("world.ae")));
      assertFalse(Files.exists(root.resolve(Journal.MARKER)));
      assertFalse(Files.exists(root.resolveSibling("." + root.getFileName() + Journal.MARKER)));
    }
  }

  /// Start from a site with no managed data directory or lock.
  private void convertHeaderOnlyDataAssembly() throws IOException {
    Files.writeString(
        root.resolve("site.ae"),
        "site hall { language = 1 dimension = \"minecraft:overworld\" bounds = { min = [0,0,0] max = [1,1,1] } }");
    var preview = Conversion.preview(root, "data");
    Conversion.convert(root, "data", fingerprint(preview));
  }

  /// The complete lock chain stays in place when the assembly name is also a managed root.
  @Test
  void retainsTheCompleteAssemblyLockChain() throws IOException {
    convertHeaderOnlyDataAssembly();
    Path lock =
        Files.createFile(Files.createDirectories(root.resolve("data/.ae/index")).resolve("lock"));
    var undo = Conversion.undoPreview(root);
    var fields = ((JsonObject) undo.members().get("preview")).members();
    for (String path : List.of("data", "data/.ae", "data/.ae/index", "data/.ae/index/lock")) {
      var entry = new JsonString(path);
      assertTrue(((JsonArray) fields.get("unchanged")).elements().contains(entry));
      assertFalse(((JsonArray) fields.get("remove")).elements().contains(entry));
      assertFalse(((JsonArray) fields.get("create")).elements().contains(entry));
    }
    assertEquals(
        new JsonString("restored"),
        Conversion.undo(root, fingerprint(undo)).members().get("status"));
    assertEquals(0, Files.size(lock));
    assertTrue(Files.isRegularFile(root.resolve("site.ae")));
    assertFalse(Files.exists(root.resolve("data/assembly.ae")));
  }

  /// Each unexpected input must prevent undo even alongside disposable files.
  @Test
  void onlyOpeningAndDrawingMayAddEntriesToTheConvertedTree() throws IOException {
    doorway();
    Files.createDirectories(root.resolve(".ae/components"));
    Files.createDirectories(root.resolve(".ae/settings"));
    Files.createDirectories(root.resolve("data/solved"));
    Conversion.convert(root, "bay", fingerprint(Conversion.preview(root, "bay")));
    Path store = root.resolve(".ae-world");
    Files.createDirectory(store.resolve("jobs"));
    Files.createDirectories(store.resolve("scene/tiles"));
    Files.createDirectory(store.resolve("scene/cells"));
    var preview = Conversion.undoPreview(root);
    assertEquals(new JsonArray(List.of()), Undo.prepare(root).preview().members().get("refusals"));
    for (String path :
        List.of(
            "bay/doorway.ae",
            ".ae-world/snapshots/7bdb73a4d4731ae73fdd025c938f2224f870a0823f3b7478e9482dad787a9d99.json",
            ".ae-world/history/legacy/plans/p-992437b4bcb6525f/order.json",
            ".ae-world/history/entries/r-000000000001/receipt.json")) {
      Path file = root.resolve(path);
      byte[] original = Files.readAllBytes(file);
      Files.writeString(file, "{}");
      assertRefused(preview, path);
      Files.write(file, original);
    }
    String digest = "a".repeat(64);
    for (String path :
        List.of(
            "jobs/last-stale.json",
            "jobs/serve-1",
            "bindings",
            "studio/bay/settings/options.json",
            "studio/bay/settings/notes.txt",
            "components/kit.jar",
            "history/entries/new.json",
            "snapshots/new.json",
            "plans",
            "scene/scratch.tmp",
            "scene/tiles/" + digest.toUpperCase(java.util.Locale.ROOT) + ".json",
            "scene/tiles/" + digest + ".json",
            "scene/cells/" + digest + ".json",
            "scene/cells/" + digest + ".json.extra")) {
      Path file = store.resolve(path);
      Files.writeString(file, "{}");
      assertRefused(preview, path);
      Files.delete(file);
    }
    Path solve = Files.writeString(root.resolve("bay/data/solved/new.solved"), "{}");
    assertRefused(preview, "bay/data/solved/new.solved");
    Files.delete(solve);
    Path link =
        Files.createSymbolicLink(
            store.resolve("scene/tiles/" + digest + ".json"), root.resolve("world.ae"));
    assertThrows(IOException.class, () -> Undo.prepare(root));
    Files.delete(link);
    Files.createLink(link, root.resolve("world.ae"));
    assertThrows(IOException.class, () -> Undo.prepare(root));
  }

  /// Both preview and confirmation must reject the new path.
  private void assertRefused(JsonObject preview, String path) throws IOException {
    var refusal = Undo.prepare(root).preview().members().get("refusals");
    assertTrue(refusal.toString().contains(path), refusal.toString());
    assertEquals(
        new JsonString("refused"),
        Conversion.undo(root, fingerprint(preview)).members().get("status"));
    assertTrue(Files.exists(root.resolve("world.ae")));
  }

  @Test
  void verifiesSceneContentAndIncludesItInConfirmation() throws IOException {
    doorway();
    Conversion.convert(root, "bay", fingerprint(Conversion.preview(root, "bay")));
    var preview = Conversion.undoPreview(root);
    Path cells = Files.createDirectories(root.resolve(".ae-world/scene/cells"));
    String content = "{\"region\":{\"max\":[0,0,0],\"min\":[0,0,0]},\"runs\":[]}";
    Path file =
        cells.resolve(Fingerprint.of(content.getBytes(StandardCharsets.UTF_8)).digits() + ".json");
    Files.writeString(file, content);
    assertEquals(
        new JsonString("refused"),
        Conversion.undo(root, fingerprint(preview)).members().get("status"));
    var current = Conversion.undoPreview(root);
    Files.writeString(file, content.replace("[]", "[{}]"));
    assertRefused(current, file.getFileName().toString());
    Files.delete(file);
    String invalid = content.replace("[]", "[{}]");
    file =
        cells.resolve(Fingerprint.of(invalid.getBytes(StandardCharsets.UTF_8)).digits() + ".json");
    Files.writeString(file, invalid);
    assertRefused(current, file.getFileName().toString());
    Files.delete(file);
    Path tile =
        Files.createDirectories(root.resolve(".ae-world/scene/tiles"))
            .resolve("a".repeat(64) + ".json");
    String valid =
        Files.readString(
            Path.of(
                System.getProperty("assembly.fixtureRoot"),
                "scene-tiles/no-archive/expected/.ae/scene/tiles",
                "14fa5f88b585880fc3f6c32b74ce8a69d8b9dcb06e1673b5765089fdea07317d.json"));
    Files.writeString(tile, valid);
    assertEquals(new JsonArray(List.of()), Undo.prepare(root).preview().members().get("refusals"));
    var withTile = Conversion.undoPreview(root);
    String textured =
        valid
            .replace("\"textures\":[]", "\"textures\":[\"test:a\",\"test:b\"]")
            .replace("\"textures\":[-1,-1,-1,-1,-1,-1]", "\"textures\":[0,1,1,1,1,1]");
    Files.writeString(tile, textured);
    assertEquals(new JsonArray(List.of()), Undo.prepare(root).preview().members().get("refusals"));
    for (String changed :
        List.of(
            textured.replace("\"textures\":[0,1,1,1,1,1]", "\"textures\":[1,1,1,1,1,1]"),
            valid.replace("\"count\":6", "\"count\":7"),
            valid + " ",
            valid.substring(0, valid.length() - 1),
            content)) {
      Files.writeString(tile, changed);
      assertRefused(withTile, tile.getFileName().toString());
    }
  }

  /// Empty read locks may create their own parents, but no additional inputs are incidental.
  @Test
  void acceptsOnlyKnownEmptyLocksAndTheirParents() throws IOException {
    Files.writeString(
        root.resolve("site.ae"),
        "site hall { language = 1 dimension = \"minecraft:overworld\" bounds = { min = [0,0,0] max = [1,1,1] } }");
    Conversion.convert(root, "bay", fingerprint(Conversion.preview(root, "bay")));
    var store = root.resolve(".ae-world");
    for (String path : List.of("ownership/lock", "snapshots/.plan.lock")) {
      Path lock = store.resolve(path);
      Files.createDirectories(lock.getParent());
      Files.createFile(lock);
      assertFalse(Undo.prepare(root).preview().members().get("refusals").toString().contains(path));
      Path extra = Files.writeString(lock.resolveSibling("other"), "changed");
      assertTrue(
          Undo.prepare(root).preview().members().get("refusals").toString().contains("other"));
      Files.delete(extra);
    }
    var undo = Conversion.undoPreview(root);
    assertEquals(
        new JsonString("restored"),
        Conversion.undo(root, fingerprint(undo)).members().get("status"));
  }

  /// A newly created root lock must be one empty regular file before confirmation.
  @Test
  void refusesAnOccupiedOrAliasedNewRootLock() throws IOException {
    doorway();
    Conversion.convert(root, "bay", fingerprint(Conversion.preview(root, "bay")));
    Path lock = Files.createDirectories(root.resolve(".ae/index")).resolve("lock");
    Files.writeString(lock, "occupied");
    var preview = Conversion.undoPreview(root);
    assertEquals(
        new JsonString("refused"),
        Conversion.undo(root, fingerprint(preview)).members().get("status"));
    Files.delete(lock);
    Files.createLink(lock, Files.createFile(root.resolve("other")));
    assertTrue(
        Undo.prepare(root).preview().members().get("refusals").toString().contains(Journal.LOCK));
    Files.delete(lock);
    Files.createDirectory(lock);
    assertTrue(
        Undo.prepare(root).preview().members().get("refusals").toString().contains(Journal.LOCK));
    assertTrue(Files.exists(root.resolve("world.ae")));
    assertFalse(Files.exists(root.resolve(Journal.MARKER)));
  }

  /// A different filesystem at the site root prevents restoring a linked ledger from staging.
  @Test
  void refusesDifferentFilesystemsBeforeProbingForLinks() throws IOException {
    Path zip = root.resolve("staging.zip");
    try (var staging = java.nio.file.FileSystems.newFileSystem(zip, Map.of("create", "true"))) {
      var refusal =
          assertThrows(
              WorldView.Invalid.class,
              () -> LedgerRestore.checkSupport(root, staging.getPath("/")));
      assertTrue(refusal.getMessage().contains("same filesystem"));
      assertFalse(Files.exists(root.resolve(Journal.LOCK)));
      try (var files = Files.list(staging.getPath("/"))) {
        assertTrue(files.findAny().isEmpty());
      }
    }
  }

  /// Empty files left by stopped sessions belong to the archive, including their exact numbers.
  @Test
  void restoresAbandonedLedgersWithoutCreatingAnythingDuringPreview() throws IOException {
    doorway();
    Path jobs = Files.createDirectories(root.resolve(".ae/jobs"));
    Files.createFile(jobs.resolve("serve-1"));
    Files.createFile(jobs.resolve("serve-3"));
    var original = SiteInventory.original(root, "bay").entries();
    var preview = Conversion.preview(root, "bay");
    assertEquals(original, SiteInventory.original(root, "bay").entries());
    assertFalse(Files.exists(root.resolve(Journal.LOCK)));
    assertEquals(
        new JsonString("converted"),
        Conversion.convert(root, "bay", fingerprint(preview)).members().get("status"));
    assertFalse(Files.exists(jobs));
    assertEquals(
        new JsonString("restored"),
        Conversion.undo(root, fingerprint(Conversion.undoPreview(root))).members().get("status"));
    assertRestored(original);
  }

  /// An abandoned empty file cannot excuse a missing registration or a partial write.
  @Test
  void refusesUnregisteredAndPartialJobsBesideAnAbandonedLedger() throws IOException {
    doorway();
    Path jobs = Files.createDirectories(root.resolve(".ae/jobs"));
    Files.createFile(jobs.resolve("serve-1"));
    Path job = Files.createDirectory(jobs.resolve("a".repeat(64)));
    assertEquals(List.of(".ae/jobs"), Conversion.prepare(root, "bay").inputs().refusals());
    Files.delete(job);
    Files.writeString(jobs.resolve("serve-2"), "a".repeat(64));
    assertEquals(List.of(".ae/jobs"), Conversion.prepare(root, "bay").inputs().refusals());
  }

  /// A refused multi-solve drops finished predecessors but retains the terminal result.
  @Test
  void distinguishesRetainedRefusalsFromUnsettledJobs() throws IOException {
    doorway();
    String first = "1".repeat(64);
    String last = "2".repeat(64);
    Path jobs = Files.createDirectories(root.resolve(".ae/jobs"));
    Files.writeString(jobs.resolve("serve-1"), first + "\n" + last + "\n");
    Path result = Files.createDirectory(jobs.resolve(last)).resolve("result.json");
    String terminal =
        "{\"edit\":null,\"files\":[],\"job\":\""
            + last
            + "\",\"outcome\":\"stopped\",\"refused\":null,\"report\":{\"stops\":[],\"summary\":\"Stopped\"}}\n";
    Files.writeString(result, terminal);
    var proposal = Conversion.prepare(root, "bay");
    assertEquals(java.util.List.of(".ae/jobs/" + first), proposal.inputs().gaps());
    assertTrue(proposal.inputs().refusals().isEmpty());
    assertTrue(proposal.target().remove().contains(".ae/jobs/" + last + "/result.json"));
    Files.writeString(result, terminal.replace("stopped", "done"));
    assertEquals(
        java.util.List.of(".ae/jobs"), Conversion.prepare(root, "bay").inputs().refusals());
    Files.delete(result);
    assertEquals(
        java.util.List.of(".ae/jobs"), Conversion.prepare(root, "bay").inputs().refusals());
  }

  /// The prepared request identifies the exact receipt to settle before conversion.
  @Test
  void identifiesTheUnsettledReceiptInThePreview() throws IOException {
    Files.writeString(
        root.resolve("site.ae"),
        "site hall { language = 1 dimension = \"minecraft:overworld\" bounds = { min = [0,0,0] max = [1,1,1] } }");
    String path = "receipts/r-000000000001";
    Path base = Path.of(System.getProperty("assembly.fixtureRoot"), "receipt/prepared", path);
    Path target = Files.createDirectories(root.resolve(path));
    for (String file : List.of("receipt.json", "request.json")) {
      Files.copy(base.resolve(file), target.resolve(file));
    }
    var preview = (JsonObject) Conversion.preview(root, "bay").members().get("preview");
    var finding =
        new JsonObject(
            Map.of(
                "path", new JsonString(path),
                "reason", new JsonString("Finish the unsettled receipt with ae 0.5.2 first.")));
    assertEquals(new JsonArray(List.of(finding)), preview.members().get("refusals"));
  }

  /// A reserved file without a declaration cannot become a valid solve through conversion.
  @Test
  void refusesUnclaimedSolvesAndPendingChanges() throws IOException {
    doorway();
    Files.createDirectories(root.resolve("data/solved"));
    Files.writeString(root.resolve("data/solved/extra.solved"), "orphan");
    var preview = Conversion.prepare(root, "bay").preview();
    assertTrue(preview.members().get("refusals").toString().contains("AE2342"));
    Files.createDirectories(root.resolve(".ae/index"));
    Files.writeString(root.resolve(".ae/index/pending.json"), "{}");
    var pending = Conversion.prepare(root, "bay").preview().members().get("refusals").toString();
    assertTrue(pending.contains(".ae/index/pending.json"));
    assertTrue(pending.contains("Finish the pending index update with ae 0.5.2 first."));
  }
}
