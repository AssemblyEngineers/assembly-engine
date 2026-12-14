package org.assemblyengine.sync.mod.v1_20_1;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assemblyengine.sync.protocol.Registry.Direction.DOWN;
import static org.assemblyengine.sync.protocol.Registry.Direction.EAST;
import static org.assemblyengine.sync.protocol.Registry.Direction.NORTH;
import static org.assemblyengine.sync.protocol.Registry.Direction.SOUTH;
import static org.assemblyengine.sync.protocol.Registry.Direction.UP;
import static org.assemblyengine.sync.protocol.Registry.Direction.WEST;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Stream;
import net.minecraft.SharedConstants;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.server.Bootstrap;
import org.assemblyengine.sync.protocol.Parsed;
import org.assemblyengine.sync.protocol.Registry;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;

/// Holds the registry fixture of `engine/conformance/fixtures/sync-protocol` to the game's own
/// block registry. The fixture is the answer of a server of this game version, and the stored
/// registry dumps of the plan directory fixtures and of the snapshot store's `registry` case are
/// copies of its bytes or of the `registry-support`, `registry-partner`, `registry-sturdy` or
/// `registry-exception` answer's, so a block of any of them that differs from what the game
/// declares, such as a property's values in another order, a support rule, a partner rule, a sturdy
/// rule, a replaceable flag or a connection exception flag, fails here instead of reaching those
/// fixtures unnoticed. The snapshot store case `registry-exception-pre-trait` is that answer
/// without the connection exception flag, as a dump fetched before the trait. The two snapshot
/// store cases that break a requirement, `registry-block-dropped` and `registry-no-traits`, are not
/// copies: each is the answer with one fault, so the test holds each whole file to the game's
/// blocks with that fault and no other.
class RegistryFixtureConformanceTest {
  private static final String DIRT = "minecraft:dirt";
  private static final Path FIXTURE =
      Path.of("..", "conformance", "fixtures", "sync-protocol", "registry", "response.json");
  private static final Path SUPPORT =
      Path.of(
          "..", "conformance", "fixtures", "sync-protocol", "registry-support", "response.json");
  private static final Path PARTNER =
      Path.of(
          "..", "conformance", "fixtures", "sync-protocol", "registry-partner", "response.json");
  private static final Path STURDY =
      Path.of("..", "conformance", "fixtures", "sync-protocol", "registry-sturdy", "response.json");
  private static final Path EXCEPTION =
      Path.of(
          "..", "conformance", "fixtures", "sync-protocol", "registry-exception", "response.json");
  private static final Path SNAPSHOT_STORE =
      Path.of("..", "conformance", "fixtures", "snapshot-store");
  private static Registry dump;

  @BeforeAll
  static void bootstrapTheGame() {
    SharedConstants.tryDetectVersion();
    Bootstrap.bootStrap();
    dump =
        BlockDump.of(
            "1.20.1",
            Map.of("minecraft", "1.20.1"),
            VanillaRegistries.createLookup().lookupOrThrow(Registries.BIOME));
  }

  @TestFactory
  Stream<DynamicTest> everyBlockOfTheFixtureIsTheBlockTheGameDeclares() throws IOException {
    Registry fixture = accepted(Registry.read(Files.readAllBytes(FIXTURE)));

    assertEquals("1.20.1", fixture.game());
    return fixture.blocks().entrySet().stream()
        .map(block ->
            dynamicTest(
                block.getKey(),
                () -> {
                  Registry.Family declared = dump.blocks().get(block.getKey());
                  assertNotNull(declared, "the game registers " + block.getKey());
                  assertEquals(declared, block.getValue());
                }));
  }

  @Test
  void theSupportAnswerAndItsStoredCopyAreTheGamesAnswerForItsBlocks() throws IOException {
    Map<String, Registry.Family> blocks = theGamesAnswer(SUPPORT, "registry-support");

    assertTrue(
        blocks.values().stream().anyMatch(family -> !family.traits().support().isEmpty()),
        "the answer has a block with support");
  }

  @Test
  void thePartnerAnswerAndItsStoredCopyAreTheGamesAnswerForItsBlocks() throws IOException {
    Map<String, Registry.Family> blocks = theGamesAnswer(PARTNER, "registry-partner");

    assertTrue(
        blocks.values().stream().anyMatch(family -> !family.traits().partner().isEmpty()),
        "the answer has a block with a partner");
    // Grass and tall grass are replaceable, and air, which the game counts replaceable
    // too, is left out.
    assertTrue(blocks.get("minecraft:grass").traits().replaceable());
    assertTrue(blocks.get("minecraft:tall_grass").traits().replaceable());
    assertFalse(blocks.get("minecraft:air").traits().replaceable());
    assertFalse(blocks.get("minecraft:stone").traits().replaceable());
  }

  @Test
  void theSturdyAnswerAndItsStoredCopyAreTheGamesAnswerForItsBlocks() throws IOException {
    Map<String, Registry.Family> blocks = theGamesAnswer(STURDY, "registry-sturdy");

    var all = List.of(DOWN, UP, NORTH, SOUTH, WEST, EAST);
    assertEquals(all, sturdyFaces(blocks, "minecraft:stone", Map.of()));
    assertEquals(all, sturdyFaces(blocks, "minecraft:glass", Map.of()));
    assertEquals(List.of(), sturdyFaces(blocks, "minecraft:air", Map.of()));
    assertEquals(
        List.of(UP),
        sturdyFaces(blocks, "minecraft:oak_slab", Map.of("type", "top", "waterlogged", "false")));
    assertEquals(
        List.of(DOWN),
        sturdyFaces(blocks, "minecraft:oak_slab", Map.of("type", "bottom", "waterlogged", "true")));
    assertEquals(
        List.of(),
        sturdyFaces(
            blocks,
            "minecraft:oak_fence",
            Map.of(
                "east", "true",
                "north", "false",
                "south", "false",
                "waterlogged", "false",
                "west", "false")));
  }

  @Test
  void theExceptionAnswerAndItsStoredCopyAreTheGamesAnswerForItsBlocks() throws IOException {
    Map<String, Registry.Family> blocks = theGamesAnswer(EXCEPTION, "registry-exception");

    // Leaves and a pumpkin are excepted from connection, and the pumpkin keeps its
    // sturdy faces. A fence, stone and air are not.
    assertTrue(blocks.get("minecraft:oak_leaves").traits().connectionException());
    assertTrue(blocks.get("minecraft:pumpkin").traits().connectionException());
    assertEquals(
        List.of(DOWN, UP, NORTH, SOUTH, WEST, EAST),
        sturdyFaces(blocks, "minecraft:pumpkin", Map.of()));
    assertFalse(blocks.get("minecraft:oak_fence").traits().connectionException());
    assertFalse(blocks.get("minecraft:stone").traits().connectionException());
    assertFalse(blocks.get("minecraft:air").traits().connectionException());
  }

  @Test
  void thePreTraitDumpIsTheExceptionAnswerWithoutItsFlags() throws IOException {
    Registry answer = accepted(Registry.read(Files.readAllBytes(EXCEPTION)));
    var blocks = new TreeMap<String, Registry.Family>();
    for (var block : answer.blocks().entrySet()) {
      Registry.Traits traits = block.getValue().traits();
      blocks.put(
          block.getKey(),
          new Registry.Family(
              block.getValue().mod(),
              block.getValue().states(),
              new Registry.Traits(
                  traits.blockEntity(),
                  traits.support(),
                  traits.partner(),
                  traits.sturdy(),
                  traits.replaceable(),
                  false)));
    }

    assertEquals(
        new String(new Registry(answer.game(), answer.mods(), blocks).toBytes(), UTF_8),
        new String(Files.readAllBytes(onlyDumpOf("registry-exception-pre-trait")), UTF_8));
  }

  private static List<Registry.Direction> sturdyFaces(
      Map<String, Registry.Family> blocks, String id, Map<String, String> properties) {
    return blocks.get(id).traits().sturdyFacesOf(properties);
  }

  /// Holds an answer of the sync protocol fixtures, and the copy a snapshot store case stores, to
  /// the game's answer for the answer's blocks, byte for byte, and gives those blocks.
  private static Map<String, Registry.Family> theGamesAnswer(Path answer, String stored)
      throws IOException {
    byte[] bytes = Files.readAllBytes(answer);
    Registry fixture = accepted(Registry.read(bytes));
    var blocks = new TreeMap<String, Registry.Family>();
    for (String id : fixture.blocks().keySet()) {
      Registry.Family declared = dump.blocks().get(id);
      assertNotNull(declared, "the game registers " + id);
      blocks.put(id, declared);
    }

    assertEquals(
        new String(new Registry(fixture.game(), fixture.mods(), blocks).toBytes(), UTF_8),
        new String(bytes, UTF_8));
    assertArrayEquals(bytes, Files.readAllBytes(onlyDumpOf(stored)));
    return blocks;
  }

  @TestFactory
  Stream<DynamicTest> eachDerivedDumpIsTheGamesBlocksWithItsOneFault() throws IOException {
    Registry whole = answerFromTheGame();
    String text = new String(whole.toBytes(), UTF_8);

    var withoutDirt = new TreeMap<>(whole.blocks());
    withoutDirt.remove(DIRT);
    String dropped =
        new String(new Registry(whole.game(), whole.mods(), withoutDirt).toBytes(), UTF_8);

    // A family without traits is no `Registry.Family`, so that dump is the whole one with the
    // traits cut out of dirt's member, which a block writes after its mod and its states.
    String dirt = member(whole, DIRT);
    int traits = dirt.indexOf(",\"traits\":{\"block_entity\":");
    assertTrue(traits > 0 && dirt.endsWith("}}"), dirt);
    assertTrue(text.contains(dirt), "the registry holds " + DIRT);
    String untraited = text.replace(dirt, dirt.substring(0, traits) + "}");

    return Stream.of(
            Map.entry("registry-block-dropped", dropped),
            Map.entry("registry-no-traits", untraited))
        .map(expected ->
            dynamicTest(
                expected.getKey(),
                () ->
                    assertEquals(
                        expected.getValue(),
                        new String(Files.readAllBytes(onlyDumpOf(expected.getKey())), UTF_8),
                        expected.getKey() + " is the game's blocks with one fault")));
  }

  /// The blocks of the answer as the game declares them, written as a registry. The mods are the
  /// answer's, since the game does not know the sync mod that is one of them.
  private static Registry answerFromTheGame() throws IOException {
    Registry answer = accepted(Registry.read(Files.readAllBytes(FIXTURE)));
    var blocks = new TreeMap<String, Registry.Family>();
    for (String id : answer.blocks().keySet()) {
      Registry.Family declared = dump.blocks().get(id);
      assertNotNull(declared, "the game registers " + id);
      blocks.put(id, declared);
    }
    return new Registry(answer.game(), answer.mods(), blocks);
  }

  /// A block as canonical JSON, the bytes a registry holds between its `blocks` braces for it.
  private static String member(Registry registry, String id) {
    String alone =
        new String(
            new Registry(registry.game(), registry.mods(), Map.of(id, registry.blocks().get(id)))
                .toBytes(),
            UTF_8);
    String before = "{\"blocks\":{";
    String after = "},\"game\"";
    assertTrue(alone.startsWith(before) && alone.contains(after), alone);
    return alone.substring(before.length(), alone.indexOf(after));
  }

  private static Path onlyDumpOf(String name) throws IOException {
    try (Stream<Path> files = Files.list(SNAPSHOT_STORE.resolve(name).resolve(".ae/registry"))) {
      List<Path> dumps = files.toList();
      assertEquals(1, dumps.size(), name + " holds one dump");
      return dumps.get(0);
    }
  }

  private static <T> T accepted(Parsed<T> parsed) {
    if (parsed instanceof Parsed.Accepted<T> accepted) {
      return accepted.value();
    }
    throw new AssertionError("the fixture is not valid: " + parsed);
  }
}
