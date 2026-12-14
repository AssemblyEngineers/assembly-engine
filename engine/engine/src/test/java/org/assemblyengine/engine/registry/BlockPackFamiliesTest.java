package org.assemblyengine.engine.registry;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.TreeSet;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.plan.core.Connection;
import org.assemblyengine.engine.plan.core.Post;
import org.assemblyengine.sync.protocol.Mask;
import org.assemblyengine.sync.protocol.Registry;
import org.assemblyengine.world.physics.Physics;
import org.junit.jupiter.api.Test;

/// Pins the family a block pack's `families.json` gives for each block: every member the file
/// declares lands in the family under its own name, the merge keeps the order the file lists it in,
/// the pack's id and jar path are the family's component and jar, and a member the file leaves out
/// reads back empty.
class BlockPackFamiliesTest {
  private static final String JAR = ".ae/components/walls.jar";

  private static final String FENCE =
      """
      {
        "mask": {"fields": [], "properties": ["east", "north", "south", "west"], "transition": []},
        "default_payload": "AAAA",
        "connections": {
          "east": {"connected": "yes", "direction": "east", "neighbors": [{"sturdy": "up"}],
                   "unconnected": "no"},
          "north": {"connected": "yes", "direction": "north", "neighbors": [{"sturdy": "up"}],
                    "unconnected": "no"},
          "south": {"connected": "yes", "direction": "south", "neighbors": [{"sturdy": "up"}],
                    "unconnected": "no"},
          "west": {"connected": "yes", "direction": "west", "neighbors": [{"sturdy": "up"}],
                   "unconnected": "no"}
        },
        "physics": {"kept": {"age": "1"}, "role": "leaf"},
        "post": {"lowered": "low", "property": "post", "raised": "high"},
        "raises_post": true,
        "merge": ["waterlogged", "lit", "powered"]
      }
      """;

  private static final String STONE =
      "{\"mask\":{\"fields\":[],\"properties\":[],\"transition\":[]}}";

  private static List<Family> families() {
    String file = "{\"minecraft:stone\": " + STONE + ", \"minecraft:oak_fence\": " + FENCE + "}";

    return families(Map.of("fixture.walls", pack(JAR, file)));
  }

  private static List<Family> families(Map<String, Jar.Held> packs) {
    SortedMap<String, Jar.Held> held = new TreeMap<>(packs);

    return ((Outcome.Done<List<Family>>) BlockPacks.check(held)).value();
  }

  private static Jar.Held pack(String path, String familiesFile) {
    var read = assertInstanceOf(ReadResult.Accepted.class, readJson(familiesFile));
    byte[] canonical = CanonicalJson.write(read.value());
    var descriptor =
        new Jar.Descriptor(
            List.of(), List.of(), "fixture.Entry", Optional.empty(), Optional.empty());

    return new Jar.Held(
        path,
        descriptor,
        new TreeMap<>(),
        new TreeSet<>(),
        Optional.of(canonical),
        new TreeSet<>());
  }

  private static ReadResult readJson(String json) {
    return CanonicalJson.readValue(json.getBytes(StandardCharsets.UTF_8));
  }

  @Test
  void theFamiliesAreInTheOrderOfTheirBlocks() {
    List<String> blocks = families().stream().map(Family::block).toList();

    assertEquals(List.of("minecraft:oak_fence", "minecraft:stone"), blocks);
  }

  @Test
  void aFamilyThatDeclaresEveryMemberReadsThemBackUnderTheirOwnNames() {
    Family fence = families().getFirst();

    assertEquals("fixture.walls", fence.origin().component());
    assertEquals(JAR, fence.origin().jar());
    assertEquals(Optional.of("AAAA"), fence.defaultPayload());
    assertEquals(
        new Mask(List.of("east", "north", "south", "west"), List.of(), List.of()), fence.mask());
    assertEquals(
        List.of("east", "north", "south", "west"), List.copyOf(fence.connections().keySet()));
    assertEquals(
        new Connection(
            Registry.Direction.SOUTH,
            "yes",
            "no",
            List.of(new Connection.Neighbor.Sturdy(Registry.Direction.UP))),
        fence.connections().get("south"));
    assertEquals(Optional.of(new Physics(Physics.Role.LEAF, Map.of("age", "1"))), fence.physics());
    assertEquals(Optional.of(new Post("post", "high", "low")), fence.post());
    assertEquals(true, fence.raisesPost());
    assertEquals(List.of("waterlogged", "lit", "powered"), fence.merge());
  }

  @Test
  void aFamilyThatDeclaresOnlyAMaskReadsEverythingElseBackEmpty() {
    Family stone = families().getLast();

    assertEquals("fixture.walls", stone.origin().component());
    assertEquals(JAR, stone.origin().jar());
    assertEquals(STONE, stone.declared().declaration());

    assertEquals(Optional.empty(), stone.defaultPayload());
    assertEquals(new Mask(List.of(), List.of(), List.of()), stone.mask());
    assertEquals(new TreeMap<String, Connection>(), stone.connections());
    assertEquals(Optional.empty(), stone.physics());
    assertEquals(Optional.empty(), stone.post());
    assertEquals(false, stone.raisesPost());

    assertEquals(List.of(), stone.merge());
  }

  @Test
  void eachFamilyTakesTheComponentAndJarOfThePackThatDeclaresIt() {
    var packs =
        Map.of(
            "fixture.a", pack("a.jar", "{\"minecraft:stone\": " + STONE + "}"),
            "fixture.b", pack("b.jar", "{\"minecraft:dirt\": " + STONE + "}"));

    List<Family> families = families(packs);

    assertEquals(
        List.of("minecraft:dirt", "minecraft:stone"),
        families.stream().map(Family::block).toList());
    assertEquals("fixture.b", families.getFirst().origin().component());
    assertEquals("b.jar", families.getFirst().origin().jar());
    assertEquals("fixture.a", families.getLast().origin().component());
    assertEquals("a.jar", families.getLast().origin().jar());
  }

  @Test
  void theFingerprintCoversTheBlockAndItsDeclaration() {
    for (Family family : families()) {
      var declaration =
          assertInstanceOf(ReadResult.Accepted.class, readJson(family.declared().declaration()));

      assertEquals(
          BlockPacks.fingerprint(family.block(), declaration.value()).text(), family.fingerprint());
    }
  }
}
