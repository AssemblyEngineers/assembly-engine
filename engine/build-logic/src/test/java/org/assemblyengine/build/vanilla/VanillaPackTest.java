package org.assemblyengine.build.vanilla;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;
import org.assemblyengine.build.findings.Finding;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/// The generator of the vanilla block pack and the check on its jar and source.
class VanillaPackTest {
  private static final Path REPOSITORY =
      Path.of(System.getProperty("assembly.engineDir")).getParent();
  private static final ObjectMapper JSON = new ObjectMapper();
  private static final String SOURCE =
      """
      bars minecraft:glass_pane
      bars minecraft:iron_bars
      gate minecraft:oak_fence_gate
      nether_fence minecraft:nether_brick_fence
      wall minecraft:cobblestone_wall
      wooden_fence minecraft:oak_fence
      wooden_fence minecraft:spruce_fence
      """;
  // A block of each physics kind, two of the kind with several shapes, beside connection kinds
  // whose rules list neighbors, so a physics block listed as a neighbor would show.
  private static final String PHYSICS =
      """
      bars minecraft:glass_pane
      falls minecraft:anvil
      falls minecraft:sand
      leaf minecraft:oak_leaves
      log minecraft:oak_log
      wall minecraft:cobblestone_wall
      wooden_fence minecraft:oak_fence
      """;
  // Two blocks that raise a post, beside a block of each other kind with a family of its own, so a
  // post or `raises_post` given to the wrong kind would show.
  private static final String POSTS =
      """
      bars minecraft:glass_pane
      falls minecraft:sand
      gate minecraft:oak_fence_gate
      leaf minecraft:oak_leaves
      log minecraft:oak_log
      nether_fence minecraft:nether_brick_fence
      raises_post minecraft:oak_sign
      raises_post minecraft:torch
      wall minecraft:cobblestone_wall
      wooden_fence minecraft:oak_fence
      """;

  @TempDir Path temp;

  @Test
  void theCheckedInJarIsWhatTheGeneratorWritesForTheCheckedInSource() throws IOException {
    assertEquals(List.of(), VanillaPack.check(REPOSITORY));
  }

  @Test
  void theGeneratorWritesTheSameBytesEveryTime() throws IOException {
    var blocks = VanillaPack.parse(SOURCE).blocks();

    assertArrayEquals(VanillaPack.jar(blocks, snowed()), VanillaPack.jar(blocks, snowed()));
    assertArrayEquals(
        Files.readAllBytes(REPOSITORY.resolve(VanillaPack.JAR)),
        VanillaPack.jar(VanillaPack.parse(read(VanillaPack.SOURCE)).blocks(), snowed()));
  }

  @Test
  void theSnowedBlocksAreTheBlocksOfTheDumpWithTheProperty() {
    String dump =
        """
        {"blocks":{
          "minecraft:b":{"states":{"properties":{"snowy":["false","true"]}}},
          "minecraft:c":{"states":{"properties":{"lit":["false","true"]}}},
          "minecraft:a":{"states":{"properties":{"axis":["x"],"snowy":["false","true"]}}}}}
        """;

    assertEquals(
        List.of("minecraft:a", "minecraft:b"),
        List.copyOf(VanillaPack.snowed(dump.getBytes(StandardCharsets.UTF_8))));
  }

  @Test
  void aBlockOfTheDumpWithSnowyGetsAFamilyThatOnlyMasksItInCodePointOrder() throws IOException {
    assertEquals(
        List.of("minecraft:grass_block", "minecraft:mycelium", "minecraft:podzol"),
        List.copyOf(snowed()));

    JsonNode families =
        JSON.readTree(VanillaPack.familiesJson(VanillaPack.parse(SOURCE).blocks(), snowed()));

    var ids = new ArrayList<String>();
    families.propertyNames().forEach(ids::add);
    assertEquals(
        List.of(
            "minecraft:cobblestone_wall",
            "minecraft:glass_pane",
            "minecraft:grass_block",
            "minecraft:iron_bars",
            "minecraft:mycelium",
            "minecraft:nether_brick_fence",
            "minecraft:oak_fence",
            "minecraft:oak_fence_gate",
            "minecraft:podzol",
            "minecraft:spruce_fence"),
        ids);
    for (String id : snowed()) {
      assertEquals(
          "{\"mask\":{\"fields\":[],\"properties\":[\"snowy\"],\"transition\":[]}}",
          families.path(id).toString(),
          id);
    }
  }

  @Test
  void aListedBlockWithSnowyIsReportedAtItsLine() throws IOException {
    String source = read(VanillaPack.SOURCE);
    String mutated =
        source.replace(
            "falls minecraft:gravel\n", "falls minecraft:grass_block\nfalls minecraft:gravel\n");
    assertEquals(source.lines().count() + 1, mutated.lines().count());
    Path site = repository(mutated, read(VanillaPack.REGISTRY));

    assertEquals(
        List.of(
            VanillaPack.SOURCE
                + ":"
                + line(mutated, "falls minecraft:grass_block")
                + ": minecraft:grass_block has `snowy` in "
                + VanillaPack.REGISTRY
                + ", so the generator gives it its family and the source does not list it"),
        VanillaPack.check(site).stream().map(Finding::toString).toList());
  }

  @Test
  void aFamilyIsDeclaredForEachBlockOfTheSourceInCodePointOrder() {
    JsonNode families = families(SOURCE);

    var ids = new ArrayList<String>();
    families.propertyNames().forEach(ids::add);
    assertEquals(
        List.of(
            "minecraft:cobblestone_wall",
            "minecraft:glass_pane",
            "minecraft:iron_bars",
            "minecraft:nether_brick_fence",
            "minecraft:oak_fence",
            "minecraft:oak_fence_gate",
            "minecraft:spruce_fence"),
        ids);
  }

  @Test
  void aGateMasksItsInWallAndHasNoConnectionRuleOrPayload() {
    JsonNode gate = families(SOURCE).path("minecraft:oak_fence_gate");

    assertEquals(List.of("mask"), names(gate));
    assertEquals(List.of("in_wall"), names(gate.path("mask").path("properties")));
    assertEquals(0, gate.path("mask").path("fields").size());
    assertEquals(0, gate.path("mask").path("transition").size());
  }

  // Every family of the vanilla pack's table, every side and every member of a rule at once, so a
  // rule written for the wrong side, a neighbor dropped from one kind and a value of another kind
  // each fail here without a comparison with the checked-in jar.
  @Test
  void eachRuleOfEachFamilyIsExactlyWhatTheTableGivesItsKindAndSide() {
    JsonNode families = families(SOURCE);
    var fences = List.of("minecraft:oak_fence", "minecraft:spruce_fence");
    var sides = List.of("east", "north", "south", "west");
    var bars = List.of("minecraft:glass_pane", "minecraft:iron_bars");

    for (String side : sides) {
      var gates = across(side);
      for (String fence : fences) {
        assertRule(families, fence, side, "true", "false", concat(gates, fences));
      }
      assertRule(
          families,
          "minecraft:nether_brick_fence",
          side,
          "true",
          "false",
          concat(gates, List.of("minecraft:nether_brick_fence")));
      for (String pane : bars) {
        assertRule(
            families,
            pane,
            side,
            "true",
            "false",
            concat(bars, List.of("minecraft:cobblestone_wall")));
      }
      assertRule(
          families,
          "minecraft:cobblestone_wall",
          side,
          "low",
          "none",
          concat(concat(bars, gates), List.of("minecraft:cobblestone_wall")));
    }

    for (String id :
        List.of(
            "minecraft:oak_fence",
            "minecraft:spruce_fence",
            "minecraft:nether_brick_fence",
            "minecraft:glass_pane",
            "minecraft:iron_bars")) {
      assertEquals(sides, names(families.path(id).path("connections")), id);
      assertEquals(sides, names(families.path(id).path("mask").path("properties")), id);
    }
    // No family of a connection kind declares physics, and beyond its rules and mask a wall
    // declares its post and bars and fences that they raise one.
    families.propertyNames().forEach(id -> assertFalse(families.path(id).has("physics"), id));
    assertEquals(
        List.of("connections", "mask", "post"), names(families.path("minecraft:cobblestone_wall")));
    assertEquals(
        List.of("connections", "mask", "raises_post"), names(families.path("minecraft:oak_fence")));
  }

  // Every family of a source with each kind, so a post or a `raises_post` on another kind, a post
  // with another property or values, and any further member of a block of the tag's kind each
  // fail here. Bars and fences raise a post too, beside the rules that give them arms.
  @Test
  void aWallDeclaresThePostUpAndBarsFencesAndTheTagsBlocksRaiseAPostAndNoOtherKindDoes() {
    JsonNode families = families(POSTS);
    String bareMask = "{\"fields\":[],\"properties\":[],\"transition\":[]}";

    assertEquals(
        JSON.readTree("{\"lowered\":\"false\",\"property\":\"up\",\"raised\":\"true\"}"),
        families.path("minecraft:cobblestone_wall").path("post"));
    for (String id : List.of("minecraft:oak_sign", "minecraft:torch")) {
      assertEquals(
          JSON.readTree("{\"mask\":" + bareMask + ",\"raises_post\":true}"), families.path(id), id);
    }
    List<String> raisers =
        List.of(
            "minecraft:glass_pane",
            "minecraft:nether_brick_fence",
            "minecraft:oak_fence",
            "minecraft:oak_sign",
            "minecraft:torch");
    families
        .propertyNames()
        .forEach(id -> {
          assertEquals(id.equals("minecraft:cobblestone_wall"), families.path(id).has("post"), id);
          assertEquals(raisers.contains(id), families.path(id).has("raises_post"), id);
        });
    // No rule lists a block that raises a post as a neighbor.
    for (String side : List.of("east", "north", "south", "west")) {
      assertFalse(
          blocks(families.path("minecraft:cobblestone_wall").path("connections").path(side))
              .contains("minecraft:torch"),
          side);
    }
  }

  // A block that raises a post may have any properties, so it is checked only to exist, and a block
  // of a connection kind's shape listed as one is reported.
  @Test
  void aBlockThatRaisesAPostTheDumpLacksOrOfAConnectionShapeIsReportedAtItsLine()
      throws IOException {
    String source = read(VanillaPack.SOURCE);
    String mutated =
        source
            .replace("raises_post minecraft:torch\n", "raises_post minecraft:torchh\n")
            .replace(
                "raises_post minecraft:redstone_torch\n",
                "raises_post minecraft:redstone_torch\nraises_post minecraft:sandstone_wall\n")
            .replace("wall minecraft:sandstone_wall\n", "");
    assertEquals(source.lines().count(), mutated.lines().count());
    Path site = repository(mutated, read(VanillaPack.REGISTRY));

    assertEquals(
        List.of(
            VanillaPack.SOURCE
                + ":"
                + line(mutated, "raises_post minecraft:torchh")
                + ": minecraft:torchh is no block of the registry dump "
                + VanillaPack.REGISTRY,
            VanillaPack.SOURCE
                + ":"
                + line(mutated, "raises_post minecraft:sandstone_wall")
                + ": minecraft:sandstone_wall has the shape of wall in "
                + VanillaPack.REGISTRY
                + " and is listed as raises_post"),
        VanillaPack.check(site).stream().map(Finding::toString).toList());
  }

  @Test
  void eachPhysicsFamilyIsExactlyThePhysicsAndMaskTheTableGivesItsKind() {
    JsonNode families = families(PHYSICS);
    String bareMask = "{\"fields\":[],\"properties\":[],\"transition\":[]}";

    assertEquals(
        JSON.readTree("{\"mask\":" + bareMask + ",\"physics\":{\"role\":\"falls\"}}"),
        families.path("minecraft:sand"));
    assertEquals(
        JSON.readTree("{\"mask\":" + bareMask + ",\"physics\":{\"role\":\"falls\"}}"),
        families.path("minecraft:anvil"));
    assertEquals(
        JSON.readTree("{\"mask\":" + bareMask + ",\"physics\":{\"role\":\"log\"}}"),
        families.path("minecraft:oak_log"));
    assertEquals(
        JSON.readTree(
            "{\"mask\":{\"fields\":[],\"properties\":[\"distance\"],\"transition\":[]},"
                + "\"physics\":{\"kept\":{\"persistent\":\"true\"},\"role\":\"leaf\"}}"),
        families.path("minecraft:oak_leaves"));
  }

  @Test
  void noConnectionRuleListsABlockOfAPhysicsKindAsANeighbor() {
    JsonNode families = families(PHYSICS);

    for (String side : List.of("east", "north", "south", "west")) {
      assertEquals(
          List.of("minecraft:oak_fence"),
          blocks(families.path("minecraft:oak_fence").path("connections").path(side)),
          side);
      assertEquals(
          List.of("minecraft:glass_pane", "minecraft:cobblestone_wall"),
          blocks(families.path("minecraft:glass_pane").path("connections").path(side)),
          side);
      assertEquals(
          List.of("minecraft:glass_pane", "minecraft:cobblestone_wall"),
          blocks(families.path("minecraft:cobblestone_wall").path("connections").path(side)),
          side);
    }
    var connecting =
        List.of("minecraft:cobblestone_wall", "minecraft:glass_pane", "minecraft:oak_fence");
    families
        .propertyNames()
        .forEach(
            id -> assertEquals(connecting.contains(id), !families.path(id).has("physics"), id));
  }

  // A falling block of no shape the dump can check is only checked to exist, a log has exactly
  // `axis`, and the leaf list is held complete, a leaf listed as a falling block included. A
  // falling
  // block or a log the source drops gives no finding, since the dump holds no tags to find it by.
  @Test
  void aPhysicsSourceThatDisagreesWithTheRegistryDumpIsReportedAtItsLine() throws IOException {
    String source = read(VanillaPack.SOURCE);
    String mutated =
        source
            .replace(
                "falls minecraft:anvil\n", "falls minecraft:anvil\nfalls minecraft:birch_leaves\n")
            .replace("leaf minecraft:birch_leaves\n", "")
            .replace("falls minecraft:sand\n", "falls minecraft:sandd\n")
            .replace("log minecraft:acacia_log\n", "log minecraft:acacia_leaves\n")
            .replace("leaf minecraft:acacia_leaves\n", "")
            .replace("leaf minecraft:oak_leaves\n", "")
            .replace("log minecraft:oak_wood\n", "");
    assertEquals(source.lines().count() - 3, mutated.lines().count());
    Path site = repository(mutated, read(VanillaPack.REGISTRY));

    String dump = " in " + VanillaPack.REGISTRY;
    assertEquals(
        List.of(
            VanillaPack.SOURCE
                + ":"
                + line(mutated, "falls minecraft:sandd")
                + ": minecraft:sandd is no block of the registry dump "
                + VanillaPack.REGISTRY,
            VanillaPack.SOURCE
                + ":"
                + line(mutated, "log minecraft:acacia_leaves")
                + ": minecraft:acacia_leaves does not have the properties and values of a log"
                + dump,
            VanillaPack.SOURCE
                + ":"
                + line(mutated, "falls minecraft:birch_leaves")
                + ": minecraft:birch_leaves has the shape of leaf"
                + dump
                + " and is listed as falls",
            VanillaPack.SOURCE
                + ":0: minecraft:oak_leaves has the properties and values of a leaf"
                + dump
                + " and is not listed"),
        VanillaPack.check(site).stream().map(Finding::toString).toList());
  }

  // A block the dump gives a connection kind's shape is listed with a kind that has a shape, so a
  // fence, pane, iron bars, wall or gate moved to the falling blocks is reported.
  @Test
  void aBlockOfAConnectionShapeListedAsAFallingBlockIsReportedAtItsLine() throws IOException {
    String source = read(VanillaPack.SOURCE);
    String dump = " in " + VanillaPack.REGISTRY;
    var cases =
        List.of(
            List.of("wooden_fence", "minecraft:warped_fence", "bars, nether_fence or wooden_fence"),
            List.of("bars", "minecraft:glass_pane", "bars, nether_fence or wooden_fence"),
            List.of("bars", "minecraft:iron_bars", "bars, nether_fence or wooden_fence"),
            List.of("wall", "minecraft:cobblestone_wall", "wall"),
            List.of("gate", "minecraft:oak_fence_gate", "gate"));

    for (List<String> listed : cases) {
      String moved = listedAsFalling(source, listed.get(0), listed.get(1));
      Path site = repository(moved, read(VanillaPack.REGISTRY));

      assertEquals(
          List.of(
              VanillaPack.SOURCE
                  + ":"
                  + line(moved, "falls " + listed.get(1))
                  + ": "
                  + listed.get(1)
                  + " has the shape of "
                  + listed.get(2)
                  + dump
                  + " and is listed as falls"),
          VanillaPack.check(site).stream().map(Finding::toString).toList(),
          listed.get(1));
    }
  }

  @Test
  void aWoodenFenceConnectsToWoodenFencesAndToGatesAcrossIt() {
    JsonNode east = families(SOURCE).path("minecraft:oak_fence").path("connections").path("east");

    assertEquals("true", east.path("connected").asString());
    assertEquals("false", east.path("unconnected").asString());
    assertEquals("east", east.path("direction").asString());
    // A gate connects across the side: one that faces north or south for a fence's east side.
    assertEquals(
        List.of(
            "minecraft:oak_fence_gate north",
            "minecraft:oak_fence_gate south",
            "minecraft:oak_fence",
            "minecraft:spruce_fence"),
        List.of(neighbor(east, 0), neighbor(east, 1), neighbor(east, 2), neighbor(east, 3)));
    // The sturdy face toward the fence, which a neighbor east of it has on its west, ends the rule.
    assertEquals("sturdy west", neighbor(east, 4));
    assertEquals(5, east.path("neighbors").size());

    JsonNode north = families(SOURCE).path("minecraft:oak_fence").path("connections").path("north");
    assertEquals("minecraft:oak_fence_gate east", neighbor(north, 0));
    assertEquals("minecraft:oak_fence_gate west", neighbor(north, 1));
    assertEquals(
        List.of("east", "north", "south", "west"),
        names(families(SOURCE).path("minecraft:oak_fence").path("mask").path("properties")));
  }

  @Test
  void theNetherBrickFenceConnectsToNoWoodenFence() {
    JsonNode south =
        families(SOURCE).path("minecraft:nether_brick_fence").path("connections").path("south");

    // Its gates are there, which the game connects to every fence, and no wooden fence is.
    assertEquals(
        List.of(
            "minecraft:oak_fence_gate east",
            "minecraft:oak_fence_gate west",
            "minecraft:nether_brick_fence"),
        List.of(neighbor(south, 0), neighbor(south, 1), neighbor(south, 2)));
    assertEquals("sturdy north", neighbor(south, 3));
    assertEquals(4, south.path("neighbors").size());
  }

  @Test
  void aPaneAndIronBarsConnectToEachOtherAndToWallsAndNotToGates() {
    JsonNode west = families(SOURCE).path("minecraft:glass_pane").path("connections").path("west");

    assertEquals(
        List.of("minecraft:glass_pane", "minecraft:iron_bars", "minecraft:cobblestone_wall"),
        blocks(west));
    assertEquals(
        blocks(west),
        blocks(families(SOURCE).path("minecraft:iron_bars").path("connections").path("west")));
  }

  @Test
  void aWallFollowsWallsPanesAndGatesWithLowAndMasksItsTallSidesButNotItsPost() {
    JsonNode wall = families(SOURCE).path("minecraft:cobblestone_wall");
    JsonNode east = wall.path("connections").path("east");

    assertEquals("low", east.path("connected").asString());
    assertEquals("none", east.path("unconnected").asString());
    assertEquals(
        List.of(
            "minecraft:glass_pane",
            "minecraft:iron_bars",
            "minecraft:oak_fence_gate",
            "minecraft:oak_fence_gate",
            "minecraft:cobblestone_wall"),
        blocks(east));
    assertEquals(List.of("east", "north", "south", "west"), names(wall.path("connections")));
    assertEquals(
        List.of("east", "north", "south", "west"), names(wall.path("mask").path("properties")));
  }

  @Test
  void eachSideOfAWallIsCoveredAsTallAndNoOtherRuleHasACoveredValue() {
    JsonNode families = families(SOURCE);

    families
        .propertyNames()
        .forEach(id -> {
          JsonNode connections = families.path(id).path("connections");
          connections
              .propertyNames()
              .forEach(side ->
                  assertEquals(
                      id.equals("minecraft:cobblestone_wall") ? "tall" : "",
                      connections.path(side).path("covered").asString(""),
                      id + " " + side));
        });
    assertEquals(
        List.of("connected", "covered", "direction", "neighbors", "unconnected"),
        names(families.path("minecraft:cobblestone_wall").path("connections").path("east")));
  }

  @Test
  void aStairDeclaresItsCornerAndMasksItsShapeAndConnectsToNothing() {
    JsonNode families = families("stairs minecraft:oak_stairs\nwall minecraft:cobblestone_wall\n");
    JsonNode stair = families.path("minecraft:oak_stairs");

    assertEquals(List.of("corner", "mask"), names(stair));
    assertEquals(
        JSON.readTree(
            "{\"facing\":\"facing\",\"half\":\"half\",\"inner_left\":\"inner_left\","
                + "\"inner_right\":\"inner_right\",\"outer_left\":\"outer_left\","
                + "\"outer_right\":\"outer_right\",\"property\":\"shape\","
                + "\"straight\":\"straight\"}"),
        stair.path("corner"));
    assertEquals(List.of("shape"), names(stair.path("mask").path("properties")));
    assertFalse(families.path("minecraft:cobblestone_wall").has("corner"));
    assertFalse(
        blocks(families.path("minecraft:cobblestone_wall").path("connections").path("east"))
            .contains("minecraft:oak_stairs"));
  }

  @Test
  void aBlockOfTheDumpWithTheShapeOfAStairThatTheSourceLeavesOutIsReported() throws IOException {
    String source = read(VanillaPack.SOURCE).replace("stairs minecraft:oak_stairs\n", "");
    Path site = repository(source, read(VanillaPack.REGISTRY));

    assertEquals(
        List.of(
            VanillaPack.SOURCE
                + ":0: minecraft:oak_stairs has the properties and values of a stairs in "
                + VanillaPack.REGISTRY
                + " and is not listed"),
        VanillaPack.check(site).stream().map(Finding::toString).toList());
  }

  @Test
  void aSourceThatIsNotCanonicalOrBreaksItsFormatIsReported() {
    var source =
        VanillaPack.parse(
            """
            # comment

            wall minecraft:b_wall
            wall minecraft:a_wall
            wall minecraft:a_wall
            bars minecraft:c
            roof minecraft:d_roof
            wall Minecraft:e_wall
            wall minecraft:f_wall extra
            """);

    assertEquals(
        List.of(
            VanillaPack.SOURCE + ":4: minecraft:a_wall is out of order",
            VanillaPack.SOURCE + ":5: minecraft:a_wall is listed twice",
            VanillaPack.SOURCE + ":6: minecraft:c is out of order",
            VanillaPack.SOURCE
                + ":7: is not a kind of the vanilla pack, a space and a minecraft block id",
            VanillaPack.SOURCE
                + ":8: is not a kind of the vanilla pack, a space and a minecraft block id",
            VanillaPack.SOURCE
                + ":9: is not a kind of the vanilla pack, a space and a minecraft block id"),
        source.findings().stream().map(Finding::toString).toList());
  }

  @Test
  void aSourceThatDisagreesWithTheRegistryDumpIsReported() throws IOException {
    String source = read(VanillaPack.SOURCE);
    String dump = read(VanillaPack.REGISTRY);

    // A block the dump lacks, a block of another shape, and a block of a shape that is not listed.
    String wrongShape =
        source.replace(
            "wall minecraft:andesite_wall\n",
            "wall minecraft:andesite_wall\nwall minecraft:oak_fence_gate\n");
    wrongShape = wrongShape.replace("gate minecraft:oak_fence_gate\n", "");
    wrongShape = wrongShape.replace("bars minecraft:iron_bars\n", "bars minecraft:iron_barz\n");
    wrongShape = wrongShape.replace("wooden_fence minecraft:oak_fence\n", "");
    Path site = repository(wrongShape, dump);

    List<String> findings = VanillaPack.check(site).stream().map(Finding::toString).toList();

    assertTrue(
        findings.stream()
            .anyMatch(f ->
                f.endsWith(
                    "minecraft:iron_barz is no block of the registry dump "
                        + VanillaPack.REGISTRY)),
        findings.toString());
    assertTrue(
        findings.stream()
            .anyMatch(f ->
                f.endsWith(
                    "minecraft:oak_fence_gate does not have the properties and values of a wall in "
                        + VanillaPack.REGISTRY)),
        findings.toString());
    assertTrue(
        findings.stream()
            .anyMatch(f ->
                f.endsWith(
                    "minecraft:oak_fence has the properties and values of a bars in "
                        + VanillaPack.REGISTRY
                        + " and is not listed")),
        findings.toString());
    assertTrue(
        findings.stream()
            .anyMatch(f ->
                f.endsWith(
                    "minecraft:iron_bars has the properties and values of a bars in "
                        + VanillaPack.REGISTRY
                        + " and is not listed")),
        findings.toString());
  }

  @Test
  void aJarThatIsNotTheGeneratorsOutputIsReported() throws IOException {
    Path site = repository(read(VanillaPack.SOURCE), read(VanillaPack.REGISTRY));
    byte[] jar = Files.readAllBytes(REPOSITORY.resolve(VanillaPack.JAR));
    jar[jar.length / 2] ^= 1;
    Files.write(site.resolve(VanillaPack.JAR), jar);

    assertEquals(
        List.of(
            VanillaPack.JAR
                + ":0: is not what the generator writes for "
                + VanillaPack.SOURCE
                + "; run vanillaPackGenerate and commit the jar"),
        VanillaPack.check(site).stream().map(Finding::toString).toList());
  }

  @Test
  void aMissingFileIsReportedAndNothingElse() throws IOException {
    Path site = temp.resolve("empty");
    Files.createDirectories(site);

    assertEquals(
        List.of(
            VanillaPack.SOURCE + ":0: is missing",
            VanillaPack.REGISTRY + ":0: is missing",
            VanillaPack.JAR + ":0: is missing"),
        VanillaPack.check(site).stream().map(Finding::toString).toList());
  }

  @Test
  void generatingWritesTheJarTheCheckAccepts() throws IOException {
    Path site = repository(read(VanillaPack.SOURCE), read(VanillaPack.REGISTRY));
    Files.deleteIfExists(site.resolve(VanillaPack.JAR));
    Files.write(site.resolve(VanillaPack.JAR), new byte[] {1});

    assertFalse(VanillaPack.check(site).isEmpty());

    assertEquals(List.of(), VanillaPack.generate(site));
    assertEquals(List.of(), VanillaPack.check(site));
    assertArrayEquals(
        Files.readAllBytes(REPOSITORY.resolve(VanillaPack.JAR)),
        Files.readAllBytes(site.resolve(VanillaPack.JAR)));
  }

  private Path repository(String source, String dump) throws IOException {
    Path site = Files.createTempDirectory(temp, "site");
    Files.createDirectories(site.resolve(VanillaPack.DIRECTORY));
    Files.writeString(site.resolve(VanillaPack.SOURCE), source, StandardCharsets.UTF_8);
    Files.writeString(site.resolve(VanillaPack.REGISTRY), dump, StandardCharsets.UTF_8);
    Files.copy(REPOSITORY.resolve(VanillaPack.JAR), site.resolve(VanillaPack.JAR));
    return site;
  }

  private static String read(String path) throws IOException {
    return Files.readString(REPOSITORY.resolve(path), StandardCharsets.UTF_8);
  }

  // The source with the block's line dropped and the block listed as a falling block, in code point
  // order, so the source is canonical and only the registry check can object.
  private static String listedAsFalling(String source, String kind, String id) {
    var lines = new ArrayList<>(source.lines().toList());
    assertTrue(lines.remove(kind + " " + id), id);
    int at = 0;
    for (int i = 0; i < lines.size(); i++) {
      if (lines.get(i).startsWith("falls ")
          && lines.get(i).substring("falls ".length()).compareTo(id) < 0) {
        at = i + 1;
      }
    }

    lines.add(at, "falls " + id);
    return String.join("\n", lines) + "\n";
  }

  // The 1-based number of the line of the text that is exactly the given line.
  private static int line(String text, String line) {
    List<String> lines = text.lines().toList();
    int index = lines.indexOf(line);
    assertTrue(index >= 0, line);
    return index + 1;
  }

  // The families of the source's own blocks, without the ones the dump adds.
  private static JsonNode families(String source) {
    return JSON.readTree(VanillaPack.familiesJson(VanillaPack.parse(source).blocks(), Set.of()));
  }

  private static Set<String> snowed() throws IOException {
    return VanillaPack.snowed(Files.readAllBytes(REPOSITORY.resolve(VanillaPack.REGISTRY)));
  }

  // The neighbor entries of the one fence gate of SOURCE across a side, in the order of the rule.
  private static List<String> across(String side) {
    boolean alongX = side.equals("north") || side.equals("south");
    return alongX
        ? List.of("minecraft:oak_fence_gate east", "minecraft:oak_fence_gate west")
        : List.of("minecraft:oak_fence_gate north", "minecraft:oak_fence_gate south");
  }

  private static List<String> concat(List<String> first, List<String> second) {
    return Stream.concat(first.stream(), second.stream()).toList();
  }

  // The rule has the neighbors and then the sturdy entry of the face toward the block.
  private static void assertRule(
      JsonNode families,
      String id,
      String side,
      String connected,
      String unconnected,
      List<String> neighbors) {
    JsonNode rule = families.path(id).path("connections").path(side);
    String at = id + " " + side;

    assertEquals(side, rule.path("direction").asString(), at);
    assertEquals(connected, rule.path("connected").asString(), at);
    assertEquals(unconnected, rule.path("unconnected").asString(), at);
    assertEquals(
        concat(neighbors, List.of("sturdy " + opposite(side))),
        Stream.iterate(0, i -> i + 1)
            .limit(rule.path("neighbors").size())
            .map(i -> neighbor(rule, i))
            .toList(),
        at);
  }

  private static String opposite(String side) {
    return switch (side) {
      case "east" -> "west";
      case "west" -> "east";
      case "north" -> "south";
      default -> "north";
    };
  }

  // A block entry as its block and its `facing`, if any, and a sturdy entry as its face.
  private static String neighbor(JsonNode rule, int index) {
    JsonNode entry = rule.path("neighbors").get(index);
    if (entry.has("sturdy")) {
      assertEquals(List.of("sturdy"), names(entry));
      return "sturdy " + entry.path("sturdy").asString();
    }
    String facing = entry.path("when").path("facing").asString();
    return entry.path("block").asString() + (facing.isEmpty() ? "" : " " + facing);
  }

  // The blocks of the rule's block entries.
  private static List<String> blocks(JsonNode rule) {
    return Stream.iterate(0, i -> i + 1)
        .limit(rule.path("neighbors").size())
        .map(i -> rule.path("neighbors").get(i))
        .filter(entry -> entry.has("block"))
        .map(entry -> entry.path("block").asString())
        .toList();
  }

  private static List<String> names(JsonNode node) {
    var names = new ArrayList<String>();
    if (node.isArray()) {
      node.forEach(name -> names.add(name.asString()));
    } else {
      node.propertyNames().forEach(names::add);
    }
    return names;
  }
}
