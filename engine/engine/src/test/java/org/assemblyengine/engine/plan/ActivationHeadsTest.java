package org.assemblyengine.engine.plan;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonBoolean;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.index.IndexManifest;
import org.assemblyengine.engine.index.IndexReader;
import org.assemblyengine.engine.language.Headers;
import org.assemblyengine.engine.language.OpenedWorld;
import org.assemblyengine.engine.plan.cells.ClaimDesign.Refusal;
import org.assemblyengine.engine.reader.Reading;
import org.assemblyengine.engine.store.FileDurability;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/// Exercise earlier history through the actual activation decision and its recovery fence.
class ActivationHeadsTest {
  private static final String APPLY = "r-000000000001";
  private static final String INVERSE = "r-000000000002";
  private static final String FIRST = ActivationDecision.HEADS + APPLY + ".json";
  private static final String SECOND = ActivationDecision.HEADS + INVERSE + ".json";
  @TempDir Path root;
  private OpenedWorld world;
  private ActivationPublication publication;
  private Headers.Assembly addition;
  private Path entries;
  private Path marker;
  private Path stage;

  /// The skipped position covers the only chunk of the original request.
  @BeforeEach
  void setup() throws IOException {
    Files.writeString(root.resolve("world.ae"), "world hall { format = 2 language = 1 }");
    var assembly = Files.createDirectories(root.resolve("amber"));
    Files.writeString(
        assembly.resolve("assembly.ae"),
        "assembly amber { dimension = \"minecraft:overworld\" bounds = { min = [0,0,0] max = [15,15,15] } }");
    var store = Files.createDirectories(root.resolve(".ae-world"));
    Files.writeString(
        store.resolve("format.json"), "{\"features\":[],\"format\":2,\"world\":\"hall\"}");
    world = OpenedWorld.open(root);
    addition =
        new Headers.Assembly(
            "loft", world.dimension(), new Box(new Position(0, 16, 0), new Position(15, 31, 15)));
    publication = new ActivationPublication(root, FileDurability.SYSTEM);
    marker = root.resolve(OpenedWorld.ACTIVATION);
    stage = store.resolve(".activation-next");
    entries = Files.createDirectories(store.resolve("history/entries"));
    var fixture =
        Files.readAllLines(
            Path.of(System.getProperty("assembly.fixtureRoot"), "shared-claims", "heads.jsonl"));
    var first = Files.createDirectory(entries.resolve(APPLY));
    Files.writeString(first.resolve("request.json"), fixture.getFirst());
    Files.writeString(
        first.resolve("receipt.json"),
        fixture
            .get(1)
            .replaceFirst("\"claims\":\"[^\"]+\",\"features\":\\[\"shared_claims\"\\],", "")
            .replace("\"state\":\"done\",\"world\":", "\"state\":\"rolled_back\",\"world\":"));
    var manifest =
        new IndexManifest(new TreeMap<>(), new TreeMap<>(), 1, 1, new TreeMap<>(), INVERSE);
    var bytes = manifest.bytes(world);
    Files.createDirectory(store.resolve("ownership"));
    Files.write(root.resolve(ActivationDecision.MANIFEST), bytes);
    var inverse = Files.createDirectory(entries.resolve(INVERSE));
    Files.writeString(
        inverse.resolve("receipt.json"),
        "{\"assembly\":\"amber\",\"dimension\":\"minecraft:overworld\",\"format\":2,"
            + "\"index\":{\"after\":\""
            + Fingerprint.of(bytes).text()
            + "\"},\"kind\":\"rollback\","
            + "\"left\":[{\"at\":[1,1,1],\"cause\":\"changed\"}],\"plan_id\":\"p-0000000000000001\","
            + "\"receipt_id\":\""
            + INVERSE
            + "\",\"rolls_back\":\""
            + APPLY
            + "\","
            + "\"server\":\"test\",\"state\":\"done\",\"world\":\"hall\"}");
  }

  private static JsonObject object(Path path) throws IOException {
    return (JsonObject)
        ((ReadResult.Accepted) CanonicalJson.read(Files.readAllBytes(path))).value();
  }

  @Test
  void keepsBothBodiesAndRecognizesCompleteCoverageOfTheSkippedChunk() throws IOException {
    var apply = entries.resolve(APPLY).resolve("receipt.json");
    var inverse = entries.resolve(INVERSE).resolve("receipt.json");
    var before = Files.readAllBytes(apply);
    var rollback = Files.readAllBytes(inverse);
    var preview = publication.preview(world, addition);
    assertTrue(Files.notExists(root.resolve(ActivationDecision.HEADS)));
    assertTrue(preview.decision().change(FIRST).before().isEmpty());
    assertTrue(preview.decision().change(SECOND).before().isEmpty());
    publication.confirm(world, preview);
    assertArrayEquals(before, Files.readAllBytes(apply));
    assertArrayEquals(rollback, Files.readAllBytes(inverse));
    var sibling = OpenedWorld.readAssembly(root, "loft");
    var index =
        ((Reading.Accepted<IndexReader.Inventory>) IndexReader.inventory(sibling)).value().index();
    var heads = index.manifest().heads().orElseThrow();
    assertEquals(List.of(APPLY, INVERSE), heads.stream().map(IndexManifest.Head::id).toList());
    assertEquals(
        Fingerprint.of(Files.readAllBytes(root.resolve(FIRST))), heads.getFirst().fingerprint());
    assertEquals(
        Fingerprint.of(Files.readAllBytes(root.resolve(SECOND))), heads.getLast().fingerprint());
    assertEquals(JsonBoolean.TRUE, object(root.resolve(FIRST)).members().get("complete"));
    assertEquals(JsonBoolean.TRUE, object(root.resolve(SECOND)).members().get("complete"));
    var path = "minecraft/overworld/r.0.0/c.0.0.own";
    assertEquals(Map.of(path, heads.getLast()), index.manifest().last().orElseThrow());
    var previous = (JsonObject) object(root.resolve(SECOND)).members().get("previous");
    assertEquals(heads.getFirst().json(), previous.members().get(path));
    assertEquals(
        object(root.resolve(FIRST)).members().get("chunks"),
        object(root.resolve(SECOND)).members().get("chunks"));
  }

  private ActivationDecision interrupt() throws IOException {
    var preview = publication.preview(world, addition);
    var stopped =
        new ActivationPublication(
            root,
            (file, channel) -> {
              if (Files.exists(marker)) throw new IOException("Interrupted");
              FileDurability.SYSTEM.force(file, channel);
            });
    assertThrows(IOException.class, () -> stopped.confirm(world, preview));
    return preview.decision();
  }

  private Path source(String path) {
    return stage.resolve(Fingerprint.of(new JsonString(path)).digits());
  }

  @Test
  void reportsCompletionOnlyAfterTheMarkerRemovalIsDurable() throws IOException {
    var preview = publication.preview(world, addition);
    var stopped =
        new ActivationPublication(
            root,
            (path, channel) -> {
              if (path.equals(world.store()) && Files.exists(marker)) {
                throw new IOException("Interrupted");
              }
              FileDurability.SYSTEM.force(path, channel);
            });
    var events = new ArrayList<Integer>();
    assertThrows(
        IOException.class,
        () ->
            stopped.confirm(
                world,
                addition,
                preview::equals,
                (done, total) -> {
                  assertTrue(done < total);
                  events.add(done);
                }));
    assertEquals(9, events.size());
    assertTrue(Files.exists(marker));
    events.clear();
    assertTrue(
        publication.recover((done, total) -> {
          assertEquals(5, total);
          assertEquals(done < total, Files.exists(marker));
          events.add(done);
        }));
    assertEquals(List.of(1, 2, 3, 4, 5), events);
    assertFalse(publication.recover((done, _) -> events.add(done)));
    assertEquals(5, events.size());
  }

  @Test
  void refusesToReportCompletionWhenTheLastDirectoryForceFails() throws IOException {
    var preview = publication.preview(world, addition);
    var stopped =
        new ActivationPublication(
            root,
            (path, channel) -> {
              if (path.equals(world.store())
                  && Files.exists(root.resolve("loft/assembly.ae"))
                  && !Files.exists(marker)) {
                throw new IOException("Interrupted");
              }
              FileDurability.SYSTEM.force(path, channel);
            });
    var events = new ArrayList<Integer>();
    assertThrows(
        IOException.class,
        () ->
            stopped.confirm(
                world,
                addition,
                preview::equals,
                (done, total) -> {
                  assertTrue(done < total);
                  events.add(done);
                }));
    assertEquals(11, events.size());
  }

  @Test
  void refusesAnUnexpectedHeadAndAReboundProjectionBeforeMovingAnything() throws IOException {
    var decision = interrupt();
    var extra = root.resolve(ActivationDecision.HEADS + "a-000000000001.json");
    Files.createDirectory(extra.getParent());
    Files.writeString(extra, "{}");
    assertThrows(Refusal.class, publication::recover);
    Files.delete(extra);
    Files.delete(extra.getParent());
    var head = source(SECOND);
    var previous = Fingerprint.of(Files.readAllBytes(head));
    var changed = new TreeMap<>(object(head).members());
    changed.put("dimension", new JsonString("minecraft:the_nether"));
    var bytes = CanonicalJson.write(new JsonObject(changed));
    Files.write(head, bytes);
    var print = Fingerprint.of(bytes);
    var manifest = source(ActivationDecision.MANIFEST);
    Files.writeString(manifest, Files.readString(manifest).replace(previous.text(), print.text()));
    var changes = new TreeMap<>(decision.changes());
    changes.put(SECOND, new ActivationDecision.Change(Optional.empty(), Optional.of(print)));
    rebind(decision, changes, manifest);
    assertThrows(Refusal.class, publication::recover);
    assertTrue(Files.notExists(root.resolve(ActivationDecision.SHARES)));
    assertTrue(Files.exists(source(FIRST)));
  }

  /// An omitted index can look like retained evidence if the marker also binds its old bytes.
  @Test
  void refusesAReboundDecisionOmittingTheWrittenIndex() throws IOException {
    var decision = interrupt();
    var changes = new TreeMap<>(decision.changes());
    for (var path : List.of(FIRST, SECOND, ActivationDecision.MANIFEST)) {
      changes.remove(path);
      Files.delete(source(path));
    }
    var retained = new TreeMap<String, JsonValue>();
    for (var name :
        List.of(
            OpenedWorld.WORLD,
            "amber/assembly.ae",
            ActivationDecision.MANIFEST,
            ".ae-world/history",
            ".ae-world/history/entries",
            ".ae-world/history/entries/" + APPLY,
            ".ae-world/history/entries/" + INVERSE,
            ".ae-world/history/entries/" + APPLY + "/receipt.json",
            ".ae-world/history/entries/" + APPLY + "/request.json",
            ".ae-world/history/entries/" + INVERSE + "/receipt.json")) {
      var path = root.resolve(name);
      retained.put(
          name,
          new JsonString(
              Files.isDirectory(path)
                  ? "directory"
                  : Fingerprint.of(Files.readAllBytes(path)).text()));
    }
    var rebound =
        new ActivationDecision(
            decision.world(),
            decision.existing(),
            decision.added(),
            decision.inputs(),
            Fingerprint.of(new JsonObject(retained)),
            changes);
    Files.write(marker, rebound.bytes());
    var failure = assertThrows(Refusal.class, publication::recover);
    assertTrue(failure.getMessage().startsWith("AE4407 "));
    assertTrue(Files.exists(marker));
    assertTrue(Files.exists(source(ActivationDecision.SHARES)));
    assertTrue(Files.notExists(root.resolve(ActivationDecision.SHARES)));
  }

  /// Even a canonical decision that correctly fingerprints the new files needs independent replay.
  private void rebind(
      ActivationDecision decision, Map<String, ActivationDecision.Change> changes, Path manifest)
      throws IOException {
    changes.put(
        ActivationDecision.MANIFEST,
        new ActivationDecision.Change(
            decision.change(ActivationDecision.MANIFEST).before(),
            Optional.of(Fingerprint.of(Files.readAllBytes(manifest)))));
    Files.write(
        marker,
        new ActivationDecision(
                decision.world(),
                decision.existing(),
                decision.added(),
                decision.inputs(),
                decision.retained(),
                changes)
            .bytes());
  }

  /// The manifest is already installed. Its full ordered inventory still has to match the bodies.
  @ParameterizedTest
  @ValueSource(strings = {"reordered", "missing", "duplicate", "earlier", "last"})
  void refusesAChangedManifestAfterInstallation(String change) throws IOException {
    var decision = interrupt();
    var manifest = root.resolve(ActivationDecision.MANIFEST);
    Files.createDirectory(root.resolve(ActivationDecision.HEADS));
    for (var path : decision.order()) {
      Files.move(source(path), root.resolve(path), StandardCopyOption.REPLACE_EXISTING);
      if (path.equals(ActivationDecision.MANIFEST)) break;
    }
    var members = new TreeMap<>(object(manifest).members());
    var pairs = ((JsonArray) members.get("heads")).elements();
    switch (change) {
      case "reordered" -> members.put("heads", new JsonArray(pairs.reversed()));
      case "missing" -> members.put("heads", new JsonArray(List.of(pairs.getFirst())));
      case "duplicate" ->
          members.put("heads", new JsonArray(List.of(pairs.getFirst(), pairs.getFirst())));
      case "earlier" -> members.put("next_role", new JsonInteger(2));
      case "last" -> members.put("last", new JsonObject(Map.of()));
      default -> throw new IllegalArgumentException(change);
    }
    Files.write(manifest, CanonicalJson.write(new JsonObject(members)));
    rebind(decision, new TreeMap<>(decision.changes()), manifest);
    assertThrows(Refusal.class, publication::recover);
    assertTrue(Files.exists(marker));
    assertTrue(Files.notExists(root.resolve("loft")));
  }

  @Test
  void refusesAFileWhereTheHeadRequiresAbsence() throws IOException {
    interrupt();
    var absent = entries.resolve(INVERSE).resolve("request.json");
    Files.writeString(absent, "{}");
    assertThrows(Refusal.class, publication::recover);
    assertTrue(Files.exists(source(FIRST)));
    Files.delete(absent);
    assertTrue(publication.recover());
  }

  @Test
  void refusesAHeadInstalledOutOfOrderOrLinkedToAnotherFile() throws IOException {
    interrupt();
    var target = root.resolve(SECOND);
    Files.createDirectory(target.getParent());
    Files.move(source(SECOND), target);
    assertThrows(Refusal.class, publication::recover);
    Files.move(target, source(SECOND));
    Files.createLink(root.resolve("copy"), source(SECOND));
    assertThrows(Refusal.class, publication::recover);
    Files.delete(root.resolve("copy"));
    assertTrue(publication.recover());
    assertFalse(publication.recover());
  }

  @Test
  void refusesLinkedRetainedEvidenceBeforePreview() throws IOException {
    var request = entries.resolve(APPLY).resolve("request.json");
    Files.createLink(root.resolve("copy"), request);
    assertThrows(Refusal.class, () -> publication.preview(world, addition));
  }
}
