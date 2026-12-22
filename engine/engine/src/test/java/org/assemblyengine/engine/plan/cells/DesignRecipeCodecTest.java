package org.assemblyengine.engine.plan.cells;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.management.ThreadMXBean;
import java.lang.management.ManagementFactory;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.SortedMap;
import java.util.TreeMap;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.core.EngineFault;
import org.assemblyengine.engine.editor.DesignCells;
import org.assemblyengine.engine.language.Site;
import org.assemblyengine.engine.plan.PlanData;
import org.assemblyengine.engine.plan.compose.Composition;
import org.assemblyengine.engine.plan.compose.Lowered;
import org.assemblyengine.engine.plan.compose.PlanCell;
import org.assemblyengine.engine.plan.core.Connection;
import org.assemblyengine.engine.plan.core.Corner;
import org.assemblyengine.engine.plan.core.FamilyDeclarations;
import org.assemblyengine.engine.plan.core.Post;
import org.assemblyengine.engine.reader.Reading;
import org.assemblyengine.engine.registry.Family;
import org.assemblyengine.engine.store.SnapshotLoad;
import org.assemblyengine.engine.store.StoreReader;
import org.assemblyengine.engine.store.StoredKind;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.sync.protocol.Biomes;
import org.assemblyengine.sync.protocol.ChunkPos;
import org.assemblyengine.sync.protocol.ChunkStatus;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Mask;
import org.assemblyengine.sync.protocol.Registry;
import org.assemblyengine.sync.protocol.RegistryFixtures;
import org.assemblyengine.sync.protocol.Snapshot;
import org.assemblyengine.sync.protocol.SnapshotChunk;
import org.assemblyengine.sync.protocol.SnapshotRuns;
import org.assemblyengine.world.physics.Physics;
import org.assemblyengine.world.snapshot.SnapshotTiles;
import org.assemblyengine.world.snapshot.StoredSnapshot;
import org.assemblyengine.world.snapshot.TiledSnapshot;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Checks durable recipe checkpoints without demanding design cells during encoding.
class DesignRecipeCodecTest {
  private static final int CHUNKS = 32;
  private static final int CELLS = 16 * 16 * 16;
  private static final long NUMBERS = 2L * CHUNKS * CELLS;
  // Decoding reads each tile's run numbers from the recipe bytes into primitive arrays and copies
  // the tile's bytes once to fingerprint them, about 26 bytes for each run number of this recipe.
  // Reading the recipe as a tree costs about 94 for each before any tile is decoded, and a
  // JsonInteger alone is 16, so an object for each number goes past 40.
  private static final int MAX_BYTES_PER_NUMBER = 40;

  @Test
  void decodesALargeSnapshotWithoutAnObjectForEachRunNumber() {
    var chunks = new ArrayList<SnapshotChunk>();
    for (int x = 0; x < CHUNKS; x++) {
      chunks.add(singleRuns(new ChunkPos(x, 0)));
    }
    var snapshot =
        new StoredSnapshot(
            "minecraft:overworld", 7, 0, 16, new Snapshot.Area(0, 0, CHUNKS, 1), chunks);
    byte[] encoded =
        Engine.encodeDesignRecipe(
            recipe(List.of(), new TreeMap<>(), List.of(), Set.of(), snapshot));
    var memory = (ThreadMXBean) ManagementFactory.getThreadMXBean();
    assertTrue(memory.isThreadAllocatedMemoryEnabled());
    Engine.decodeDesignRecipe(
        Engine.encodeDesignRecipe(
            recipe(List.of(), new TreeMap<>(), List.of(), Set.of(), PlanData.airChunk())));

    // Counts bytes allocated by this thread, not elapsed time, heap occupancy or GC behavior.
    long before = memory.getCurrentThreadAllocatedBytes();
    var decoded = (RecipeData) Engine.decodeDesignRecipe(encoded);
    long allocated = memory.getCurrentThreadAllocatedBytes() - before;

    assertEquals(snapshot, decoded.snapshot());
    assertTrue(
        allocated < NUMBERS * MAX_BYTES_PER_NUMBER,
        () -> allocated + " allocated bytes for " + NUMBERS + " run numbers");
  }

  @Test
  void sharesTheDecodeOfATileWithTheStoredFileOfTheSameBytes() {
    StoredSnapshot source = PlanData.airChunk();
    byte[] file =
        new Snapshot(
                source.dimension(),
                source.tick(),
                source.minY(),
                source.height(),
                source.box(),
                source.chunks())
            .toBytes();
    String name = StoredKind.SNAPSHOT.fileName(StoreReader.digest(file));
    byte[] encoded =
        Engine.encodeDesignRecipe(recipe(List.of(), new TreeMap<>(), List.of(), Set.of(), source));

    List<SnapshotTiles> shared =
        Engine.sharingDecodedSnapshots(() ->
            List.of(
                ((RecipeData) Engine.decodeDesignRecipe(encoded)).snapshot(),
                stored(StoreReader.readSnapshot(name, file))));
    List<SnapshotTiles> apart =
        List.of(
            ((RecipeData) Engine.decodeDesignRecipe(encoded)).snapshot(),
            stored(StoreReader.readSnapshot(name, file)));

    assertSame(shared.get(0), shared.get(1));
    assertNotSame(apart.get(0), apart.get(1));
    assertEquals(source, shared.get(0));
  }

  @Test
  void sharesEachTileOfARecipeUnderItsOwnBytes() {
    var tiled =
        new TiledSnapshot(
            "minecraft:overworld", 9, 0, 16, List.of(missingTile(0, 9), missingTile(1, 12)));
    byte[] encoded =
        Engine.encodeDesignRecipe(recipe(List.of(), new TreeMap<>(), List.of(), Set.of(), tiled));

    var shared =
        Engine.sharingDecodedSnapshots(
            () -> ((RecipeData) Engine.decodeDesignRecipe(encoded)).snapshot());

    assertEquals(tiled, shared);
    assertEquals(((RecipeData) Engine.decodeDesignRecipe(encoded)).snapshot(), shared);
  }

  @Test
  void refusesARecipeWithAByteAfterItsValueAsTheTreeReaderDoes() {
    byte[] valid =
        Engine.encodeDesignRecipe(
            recipe(List.of(), new TreeMap<>(), List.of(), Set.of(), PlanData.airChunk()));
    byte[] trailing = Arrays.copyOf(valid, valid.length + 1);
    trailing[valid.length] = '0';
    String reason = ((ReadResult.Refused) CanonicalJson.read(trailing)).reason();

    EngineFault fault = assertThrows(EngineFault.class, () -> Engine.decodeDesignRecipe(trailing));

    assertEquals(new EngineFault("recipe-codec", reason).getMessage(), fault.getMessage());
  }

  private static SnapshotTiles stored(Reading<SnapshotLoad> read) {
    return ((Reading.Accepted<SnapshotLoad>) read).value().snapshot();
  }

  /// An `ok` chunk of 16 layers whose every cell is a run of its own, alternating two blocks.
  private static SnapshotChunk singleRuns(ChunkPos pos) {
    List<Content> palette =
        List.of(
            new Content.Plain("minecraft:air", Map.of()),
            new Content.Plain("minecraft:stone", Map.of()));
    return new SnapshotChunk.Ok(
        pos, palette, SnapshotRuns.of(CELLS, cell -> cell % 2, _ -> 1), Optional.empty());
  }

  @Test
  void roundTripComposedAndPredictionCases() {
    var at = new Position(0, 0, 0);
    var states =
        new Registry.States(
            Map.of("east", List.of("true", "false"), "north", List.of("true", "false")),
            Map.of("east", "false", "north", "false"));
    var blocks = new LinkedHashMap<>(PlanData.supported().blocks());
    blocks.put("test:lamp", new Registry.Family("test", states, RegistryFixtures.plain()));
    var registry = new Registry("1.20.1", Map.of("minecraft", "1.20.1", "test", "1"), blocks);
    var alpha =
        CellPlannerFixtures.composed(
            "alpha", Map.of(at, overlay("alpha", Map.of("north", "true"))));
    var beta =
        CellPlannerFixtures.composed("beta", Map.of(at, overlay("beta", Map.of("east", "true"))));
    var lowered = List.<Lowered>of(alpha, beta);
    var site =
        new Site(
            "minecraft:overworld",
            PlanData.BOUNDS,
            List.of(),
            List.of(alpha.element(), beta.element()),
            List.of(),
            List.of());
    Family plain = CellPlannerFixtures.family("test:lamp", Map.of());
    var writes =
        new Family.Writes(
            plain.defaultPayload(), plain.mask(), List.of("north", "east"), List.of());
    var family =
        new Family("test:lamp", plain.origin(), plain.declared(), writes, plain.behavior());
    var planned =
        CellPlannerFixtures.designed(
            site, PlanData.airChunk(), registry, Map.of("test:lamp", family), lowered);
    var captured = (RecipeData) planned.design();
    var restored = roundTrip(captured);
    var won = new Content.Plain("test:lamp", Map.of("east", "true", "north", "true"));
    Content sourceDefault = captured.sparse().getFirst().cells().get(at);
    assertNotEquals(sourceDefault, won);
    assertEquals(new RecipeData.Shared.Won("alpha", won), restored.shared().get(at));
    JsonObject root =
        (JsonObject)
            ((ReadResult.Accepted) CanonicalJson.read(Engine.encodeDesignRecipe(captured))).value();
    JsonObject entry =
        (JsonObject) ((JsonArray) root.members().get("shared")).elements().getFirst();
    assertRefused(root, "shared", new JsonArray(List.of(entry, entry)));
    assertRefused(
        root, "shared", new JsonArray(List.of(replace(entry, "kind", new JsonString("future")))));
    assertEquals(
        List.of(
            new DesignCells.Owned(
                0,
                0,
                0,
                1,
                DesignCells.Role.WRITE,
                "test:lamp",
                Map.of("east", "true", "north", "true"),
                "alpha",
                false,
                false)),
        restored.design().get().runs());
  }

  @Test
  void payloadControlsInPlaceAfterRoundTrip() {
    var at = new Position(0, 0, 0);
    var payload = "CgAACQAFSXRlbXMAAAAAAAA=";
    var block =
        new Composition.Block(
            "minecraft:stone", Optional.of(payload), Map.of(), Optional.empty(), Optional.empty());
    var box = new RecipeData.BoxElement("wall", new Box(at, at), block);
    var snapshot =
        CellPlannerFixtures.holding(
            Map.of(at, new Content.WithPayload("minecraft:stone", Map.of(), payload)));
    var recipe = recipe(List.of(box), new TreeMap<>(), List.of("wall"), Set.of(), snapshot);
    var result = (DesignCells.Owned) roundTrip(recipe).design().get().runs().getFirst();
    assertTrue(result.inPlace());
    var otherSnapshot =
        CellPlannerFixtures.holding(Map.of(at, new Content.Plain("minecraft:stone", Map.of())));
    var different = recipe(List.of(box), new TreeMap<>(), List.of("wall"), Set.of(), otherSnapshot);
    assertFalse(
        ((DesignCells.Owned) roundTrip(different).design().get().runs().getFirst()).inPlace());
  }

  private static Lowered.SetCell overlay(String element, Map<String, String> state) {
    var role = new PlanCell.Role("fixture.shapes:overlay", "overlay", false);
    return new Lowered.SetCell(
        "test:lamp",
        state,
        Optional.of(new PlanCell.Owner(element, role)),
        Lowered.Standing.STRUCTURE,
        Optional.empty());
  }

  @Test
  void roundTripStoredAndTiledSnapshots() {
    var chunks = new ArrayList<SnapshotChunk>();
    for (int z = 0; z < 2; z++) {
      for (int x = 0; x < 2112; x++) {
        chunks.add(new SnapshotChunk.Missing(new ChunkPos(x, z), ChunkStatus.UNGENERATED));
      }
    }
    var large =
        new StoredSnapshot(
            "minecraft:overworld", 4, 0, 16, new Snapshot.Area(0, 0, 2112, 2), chunks);
    var largeRoundTrip = roundTrip(recipe(List.of(), new TreeMap<>(), List.of(), Set.of(), large));
    assertEquals(large, largeRoundTrip.snapshot());

    var first = missingTile(0, 9);
    var second = missingTile(1, 12);
    var tiled = new TiledSnapshot("minecraft:overworld", 9, 0, 16, List.of(first, second));
    assertEquals(
        tiled,
        roundTrip(recipe(List.of(), new TreeMap<>(), List.of(), Set.of(), tiled)).snapshot());

    var biomes = new Biomes(List.of("minecraft:plains"), List.of(new SnapshotChunk.Run(0, 64)));
    var known =
        new SnapshotChunk.Ok(
            new ChunkPos(0, 0),
            List.of(
                new Content.WithPayload("minecraft:stone", Map.of(), "CgAACQAFSXRlbXMAAAAAAAA=")),
            List.of(new SnapshotChunk.Run(0, 4096)),
            biomes);
    var withBiomes =
        new StoredSnapshot(
            "minecraft:overworld", 15, 0, 16, new Snapshot.Area(0, 0, 1, 1), List.of(known));
    assertEquals(
        withBiomes,
        roundTrip(recipe(List.of(), new TreeMap<>(), List.of(), Set.of(), withBiomes)).snapshot());
  }

  @Test
  void preservesPartnerSparsePayloadAndFamilyRules() {
    var at = new Position(0, 0, 0);
    var partner =
        new Composition.Block(
            "minecraft:stone",
            Optional.of("CgAACQAFSXRlbXMAAAAAAAA="),
            Map.of("half", "lower"),
            Optional.of(Registry.Direction.UP),
            Optional.of(Map.of("half", "upper")));
    var box = new RecipeData.BoxElement("wall", new Box(at, new Position(0, 1, 0)), partner);
    var cells = new TreeMap<Position, Content>();
    cells.put(
        new Position(2, 0, 0),
        new Content.WithPayload("minecraft:stone", Map.of(), "CgAACQAFSXRlbXMAAAAAAAA="));
    var sparse = new RecipeData.SparseElement("sparse", cells);
    var rules = new TreeMap<String, Connection>();
    rules.put(
        "east",
        new Connection(
            Registry.Direction.EAST,
            "true",
            "false",
            List.of(
                new Connection.Neighbor.Block("minecraft:stone", Map.of("axis", "y")),
                new Connection.Neighbor.Sturdy(Registry.Direction.WEST))));
    var families =
        new FamilyDeclarations(
            Map.of(),
            Map.of("minecraft:stone", rules),
            Map.of("minecraft:stone", new Physics(Physics.Role.LEAF, Map.of("persistent", "true"))),
            Map.of("minecraft:stone", new Post("up", "true", "false")),
            Set.of("minecraft:stone"),
            Map.of(),
            Map.of(
                "minecraft:stone",
                new Mask(List.of("age"), List.of(List.of("custom")), List.of("minecraft:dirt"))));
    var recipe =
        new RecipeData(
            List.of(box),
            List.of(sparse),
            new TreeMap<>(),
            List.of("wall"),
            List.of("sparse"),
            Set.of("wall"),
            PlanData.airChunk(),
            PlanData.supported(),
            families);
    assertEquals(recipe, roundTrip(recipe));
  }

  // The families member as it was before a rule could have `covered` and a family a `corner`, so
  // a recipe of packs that declare neither must still read and write it.
  private static final String FAMILIES_OF_NO_NEW_MEMBER =
      "{\"connections\":{\"minecraft:stone\":{\"east\":{\"connected\":\"low\",\"direction\":\"EAST\","
          + "\"neighbors\":[{\"face\":\"WEST\",\"kind\":\"sturdy\"}],\"unconnected\":\"none\"}}},"
          + "\"masks\":{},\"physics\":{},\"posts\":{\"minecraft:stone\":{\"lowered\":\"false\","
          + "\"property\":\"up\",\"raised\":\"true\"}},\"raisers\":[\"minecraft:stone\"]}";

  @Test
  void writesNoMemberForWhatNoFamilyDeclares() {
    var east =
        new Connection(
            Registry.Direction.EAST,
            "low",
            "none",
            List.of(new Connection.Neighbor.Sturdy(Registry.Direction.WEST)));
    var recipe = familyRecipe(east, Map.of());

    assertEquals(FAMILIES_OF_NO_NEW_MEMBER, familiesText(recipe));
    assertEquals(recipe, roundTrip(recipe));
  }

  @Test
  void preservesCoveredSidesAndCorners() {
    var corner =
        new Corner(
            "shape",
            "facing",
            "half",
            "straight",
            "inner_left",
            "inner_right",
            "outer_left",
            "outer_right");
    var east =
        new Connection(
            Registry.Direction.EAST,
            "low",
            "none",
            List.of(new Connection.Neighbor.Sturdy(Registry.Direction.WEST)),
            Optional.of("tall"));
    var recipe = familyRecipe(east, Map.of("minecraft:stone", corner));

    assertNotEquals(FAMILIES_OF_NO_NEW_MEMBER, familiesText(recipe));
    assertEquals(recipe, roundTrip(recipe));
  }

  private static RecipeData familyRecipe(Connection east, Map<String, Corner> corners) {
    var rules = new TreeMap<String, Connection>();
    rules.put("east", east);
    var families =
        new FamilyDeclarations(
            Map.of(),
            Map.of("minecraft:stone", rules),
            Map.of(),
            Map.of("minecraft:stone", new Post("up", "true", "false")),
            Set.of("minecraft:stone"),
            Map.of(),
            Map.of(),
            Map.of(),
            corners);
    return new RecipeData(
        List.of(),
        List.of(),
        new TreeMap<>(),
        List.of(),
        List.of(),
        Set.of(),
        PlanData.airChunk(),
        PlanData.supported(),
        families);
  }

  private static String familiesText(RecipeData recipe) {
    var root =
        (JsonObject)
            ((ReadResult.Accepted) CanonicalJson.read(Engine.encodeDesignRecipe(recipe))).value();
    return new String(CanonicalJson.write(root.members().get("families")), StandardCharsets.UTF_8);
  }

  @Test
  void staysLazyAndCompact() {
    var box =
        new RecipeData.BoxElement(
            "huge",
            new Box(new Position(0, 0, 0), new Position(1_000_000, 1_000_000, 1_000_000)),
            new Composition.Block(
                "minecraft:stone", Optional.empty(), Map.of(), Optional.empty(), Optional.empty()));
    var recipe =
        recipe(List.of(box), new TreeMap<>(), List.of("huge"), Set.of(), PlanData.airChunk());
    var original = recipe.design();
    byte[] bytes = Engine.encodeDesignRecipe(original.recipe().orElseThrow());
    var restored = Engine.decodeDesignRecipe(bytes).design();
    assertFalse(original.isWorkedOut());
    assertFalse(restored.isWorkedOut());
    assertTrue(bytes.length < 100_000);
    var empty =
        roundTrip(recipe(List.of(), new TreeMap<>(), List.of(), Set.of(), PlanData.airChunk()))
            .design();
    assertEquals(DesignCells.NONE, empty.get());
    assertSame(empty.get(), empty.get());
  }

  @Test
  void canonicalAcrossOrderingAndLocale() {
    var forward = new LinkedHashMap<String, String>();
    forward.put("a", "one");
    forward.put("b", "two");
    var backward = new LinkedHashMap<String, String>();
    backward.put("b", "two");
    backward.put("a", "one");
    var at = new Position(0, 0, 0);
    var box = new Box(at, at);
    var one =
        new RecipeData.BoxElement(
            "wall",
            box,
            new Composition.Block(
                "minecraft:stone", Optional.empty(), forward, Optional.empty(), Optional.empty()));
    var two =
        new RecipeData.BoxElement(
            "wall",
            box,
            new Composition.Block(
                "minecraft:stone", Optional.empty(), backward, Optional.empty(), Optional.empty()));
    var first =
        recipe(
            List.of(one),
            new TreeMap<>(),
            List.of("wall"),
            new LinkedHashSet<>(List.of("a", "b")),
            PlanData.airChunk());
    var second =
        recipe(
            List.of(two),
            new TreeMap<>(),
            List.of("wall"),
            new LinkedHashSet<>(List.of("b", "a")),
            PlanData.airChunk());
    byte[] expected = Engine.encodeDesignRecipe(first);
    Locale previous = Locale.getDefault();
    try {
      Locale.setDefault(Locale.forLanguageTag("tr-TR"));
      assertArrayEquals(expected, Engine.encodeDesignRecipe(second));
    } finally {
      Locale.setDefault(previous);
    }
  }

  @Test
  void rejectsMalformedRecipe() {
    var root =
        encodedRecipe(recipe(List.of(), new TreeMap<>(), List.of(), Set.of(), PlanData.airChunk()));
    assertThrows(EngineFault.class, () -> Engine.decodeDesignRecipe(new byte[] {1}));
    assertRefused(root, "version", new JsonInteger(2));
    assertRefused(root, "registry", new JsonObject(Map.of()));
    assertMalformedSnapshotRefused(root);
    assertRefused(root, "setting_boxes", new JsonArray(List.of(new JsonString("missing"))));
    assertRefused(root, "held", new JsonArray(List.of(new JsonString("a"), new JsonString("a"))));
    assertInvalidFamilyPhysicsRefused(root);
    assertUnknownSharedSourceRefused(root);
    assertMalformedBoxesRefused();
    assertDuplicateSparseCellRefused();
  }

  private static void assertMalformedSnapshotRefused(JsonObject root) {
    assertRefused(root, "snapshot", new JsonObject(Map.of()));
    var snapshot = (JsonObject) root.members().get("snapshot");
    assertRefused(root, "snapshot", replace(snapshot, "kind", new JsonString("future")));
    JsonObject tile =
        (JsonObject) ((JsonArray) snapshot.members().get("tiles")).elements().getFirst();
    assertRefused(
        root,
        "snapshot",
        replace(
            snapshot,
            "tiles",
            new JsonArray(List.of(replace(tile, "chunks", new JsonArray(List.of()))))));
  }

  private static void assertInvalidFamilyPhysicsRefused(JsonObject root) {
    var families = (JsonObject) root.members().get("families");
    var physics =
        new JsonObject(
            Map.of(
                "minecraft:stone",
                new JsonObject(
                    Map.of(
                        "role",
                        new JsonString("LOG"),
                        "kept",
                        new JsonObject(Map.of("persistent", new JsonString("true")))))));
    assertRefused(root, "families", replace(families, "physics", physics));
  }

  private static void assertUnknownSharedSourceRefused(JsonObject root) {
    var at = new JsonArray(List.of(new JsonInteger(0), new JsonInteger(0), new JsonInteger(0)));
    var content =
        new JsonObject(
            Map.of(
                "block", new JsonString("minecraft:stone"),
                "properties", new JsonObject(Map.of()),
                "payload", JsonNull.NULL));
    var shared =
        new JsonObject(
            Map.of(
                "at",
                at,
                "kind",
                new JsonString("won"),
                "source",
                new JsonString("missing"),
                "content",
                content));
    assertRefused(root, "shared", new JsonArray(List.of(shared)));
  }

  private static void assertMalformedBoxesRefused() {
    var at = new Position(0, 0, 0);
    var box =
        new RecipeData.BoxElement(
            "wall",
            new Box(at, at),
            new Composition.Block(
                "minecraft:stone", Optional.empty(), Map.of(), Optional.empty(), Optional.empty()));
    JsonObject boxed =
        encodedRecipe(
            recipe(List.of(box), new TreeMap<>(), List.of("wall"), Set.of(), PlanData.airChunk()));
    var encodedBox = (JsonObject) ((JsonArray) boxed.members().get("boxes")).elements().getFirst();
    assertRefused(boxed, "boxes", new JsonArray(List.of(encodedBox, encodedBox)));
    var outsideIntRange =
        new JsonArray(
            List.of(new JsonInteger(Long.MAX_VALUE), new JsonInteger(0), new JsonInteger(0)));
    assertRefused(
        boxed, "boxes", new JsonArray(List.of(replace(encodedBox, "max", outsideIntRange))));
  }

  private static void assertDuplicateSparseCellRefused() {
    var cells = new TreeMap<Position, Content>();
    cells.put(new Position(0, 0, 0), new Content.Plain("minecraft:stone", Map.of()));
    var sparse = new RecipeData.SparseElement("sparse", cells);
    var sparseRecipe =
        new RecipeData(
            List.of(),
            List.of(sparse),
            new TreeMap<>(),
            List.of(),
            List.of("sparse"),
            Set.of(),
            PlanData.airChunk(),
            PlanData.supported(),
            FamilyDeclarations.NONE);
    JsonObject sparseRoot = encodedRecipe(sparseRecipe);
    JsonObject encodedSparse =
        (JsonObject) ((JsonArray) sparseRoot.members().get("sparse")).elements().getFirst();
    JsonValue encodedCell =
        ((JsonArray) encodedSparse.members().get("cells")).elements().getFirst();
    assertRefused(
        sparseRoot,
        "sparse",
        new JsonArray(
            List.of(
                replace(
                    encodedSparse, "cells", new JsonArray(List.of(encodedCell, encodedCell))))));
  }

  private static JsonObject encodedRecipe(RecipeData recipe) {
    return (JsonObject)
        ((ReadResult.Accepted) CanonicalJson.read(Engine.encodeDesignRecipe(recipe))).value();
  }

  @Test
  void independentOfSourceFiles(@TempDir Path directory) throws Exception {
    StoredSnapshot source = PlanData.airChunk();
    byte[] snapshotBytes =
        new Snapshot(
                source.dimension(),
                source.tick(),
                source.minY(),
                source.height(),
                source.box(),
                source.chunks())
            .toBytes();
    String name = StoredKind.SNAPSHOT.fileName(StoreReader.digest(snapshotBytes));
    var file = directory.resolve(name);
    Files.write(file, snapshotBytes);
    var load =
        (Reading.Accepted<SnapshotLoad>) StoreReader.readSnapshot(name, Files.readAllBytes(file));
    var recipe = recipe(List.of(), new TreeMap<>(), List.of(), Set.of(), load.value().snapshot());
    byte[] encoded = Engine.encodeDesignRecipe(recipe);
    Files.writeString(file, "changed");
    assertEquals(source, ((RecipeData) Engine.decodeDesignRecipe(encoded)).snapshot());
    assertEquals(DesignCells.NONE, Engine.decodeDesignRecipe(encoded).design().get());
  }

  private static void assertRefused(JsonObject root, String key, JsonValue value) {
    byte[] bytes = CanonicalJson.write(replace(root, key, value));
    assertThrows(
        EngineFault.class,
        () -> Engine.decodeDesignRecipe(bytes),
        () -> "accepted malformed " + key + " = " + value);
  }

  private static JsonObject replace(JsonObject root, String key, JsonValue value) {
    var members = new LinkedHashMap<>(root.members());
    members.put(key, value);
    return new JsonObject(members);
  }

  private static StoredSnapshot missingTile(int x, long tick) {
    return new StoredSnapshot(
        "minecraft:overworld",
        tick,
        0,
        16,
        new Snapshot.Area(x, 0, 1, 1),
        List.of(new SnapshotChunk.Missing(new ChunkPos(x, 0), ChunkStatus.UNREADABLE)));
  }

  private static RecipeData roundTrip(RecipeData recipe) {
    return (RecipeData) Engine.decodeDesignRecipe(Engine.encodeDesignRecipe(recipe));
  }

  private static RecipeData recipe(
      List<RecipeData.BoxElement> boxes,
      SortedMap<Position, RecipeData.Shared> shared,
      List<String> setting,
      Set<String> held,
      SnapshotTiles snapshot) {
    return new RecipeData(
        boxes,
        List.of(),
        shared,
        setting,
        List.of(),
        held,
        snapshot,
        PlanData.supported(),
        FamilyDeclarations.NONE);
  }
}
