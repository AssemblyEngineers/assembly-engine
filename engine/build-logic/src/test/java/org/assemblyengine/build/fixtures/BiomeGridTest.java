package org.assemblyengine.build.fixtures;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/// Checks the biome grid the gate works out chunks from: the order of the cells, the palette and
/// the rules a palette and its runs must follow.
class BiomeGridTest {
  private static final ObjectMapper JSON = new ObjectMapper();
  private static final BigInteger OVERWORLD = BigInteger.valueOf(384);

  @Test
  void aChunkOfOneBiomeIsOneRunOfAllItsCells() {
    var problems = new ArrayList<String>();

    var encoded = BiomeGrid.encode("minecraft:plains", List.of(), 384, problems).orElseThrow();

    assertEquals(List.of("minecraft:plains"), encoded.palette());
    assertEquals(List.of(0L, 1536L), encoded.runs());
    assertEquals(List.of(), problems);
  }

  @Test
  void aChunkOfTheEndHasAThirdFewerCells() {
    var encoded =
        BiomeGrid.encode("minecraft:the_end", List.of(), 256, new ArrayList<>()).orElseThrow();

    assertEquals(List.of(0L, 1024L), encoded.runs());
  }

  @Test
  void cellsRunAlongXThenZThenUp() {
    var spots =
        List.of(
            new BiomeGrid.Spot(1, 0, 0, "b:x"),
            new BiomeGrid.Spot(0, 0, 1, "b:z"),
            new BiomeGrid.Spot(0, 1, 0, "b:y"));

    var encoded = BiomeGrid.encode("b:base", spots, 384, new ArrayList<>()).orElseThrow();

    // The cell at x 1 is the second, the one at z 1 the fifth and the one a layer up the
    // seventeenth.
    assertEquals(List.of("b:base", "b:x", "b:z", "b:y"), encoded.palette());
    assertEquals(
        List.of(0L, 1L, 1L, 1L, 0L, 2L, 2L, 1L, 0L, 11L, 3L, 1L, 0L, 1519L), encoded.runs());
  }

  @Test
  void aPaletteIsInTheOrderTheCellsFirstHoldTheBiomes() {
    var spots = List.of(new BiomeGrid.Spot(0, 0, 0, "b:first"));

    var encoded = BiomeGrid.encode("b:base", spots, 384, new ArrayList<>()).orElseThrow();

    assertEquals(List.of("b:first", "b:base"), encoded.palette());
    assertEquals(List.of(0L, 1L, 1L, 1535L), encoded.runs());
  }

  @Test
  void aSpotOutOfTheChunkOrTwiceAtOneCellIsReported() {
    var problems = new ArrayList<String>();

    var encoded =
        BiomeGrid.encode(
            "b:base",
            List.of(
                new BiomeGrid.Spot(4, 0, 0, "b:x"),
                new BiomeGrid.Spot(0, 96, 0, "b:y"),
                new BiomeGrid.Spot(0, 0, 0, "b:z"),
                new BiomeGrid.Spot(0, 0, 0, "b:w")),
            384,
            problems);

    assertTrue(encoded.isEmpty());
    assertEquals(
        List.of(
            "the spot [4,0,0] is not a biome cell of a chunk of height 384",
            "the spot [0,96,0] is not a biome cell of a chunk of height 384",
            "two spots are at the biome cell [0,0,0]"),
        problems);
  }

  @Test
  void aValidChunkBreaksNoRule() {
    assertEquals(List.of(), problems("{\"palette\":[\"a:a\",\"a:b\"],\"runs\":[0,1530,1,6]}"));
  }

  @Test
  void eachRuleOfAPaletteAndItsRunsIsChecked() {
    assertTrue(
        problems("{\"palette\":[\"a:a\",\"a:a\"],\"runs\":[0,1530,1,6]}")
            .get(0)
            .contains("repeats"));
    assertTrue(
        problems("{\"palette\":[\"a:a\"],\"runs\":[0,1536,0]}").get(0).contains("not pairs"));
    assertTrue(
        problems("{\"palette\":[\"a:a\"],\"runs\":[1,1536]}").get(0).contains("not an index"));
    assertTrue(
        problems("{\"palette\":[\"a:a\",\"a:b\",\"a:c\"],\"runs\":[0,1000,2,500,1,36]}")
            .get(0)
            .contains("before an earlier one"));
    assertTrue(
        problems("{\"palette\":[\"a:a\",\"a:b\"],\"runs\":[0,1000,1,0,0,536]}")
            .get(0)
            .contains("count below 1"));
    assertTrue(
        problems("{\"palette\":[\"a:a\",\"a:b\"],\"runs\":[0,1000,0,36,1,500]}")
            .get(0)
            .contains("repeats the index"));
    assertTrue(problems("{\"palette\":[\"a:a\",\"a:b\"],\"runs\":[0,1535,1,0]}").size() >= 1);
    assertTrue(
        problems("{\"palette\":[\"a:a\"],\"runs\":[0,1535]}")
            .get(0)
            .contains("cover 1535 biome cells, not the chunk's 1536"));
    assertTrue(
        problems("{\"palette\":[\"a:a\",\"a:b\"],\"runs\":[0,1536]}")
            .get(0)
            .contains("lists a biome no run uses"));
  }

  private static List<String> problems(String biomes) {
    JsonNode node = JSON.readTree(biomes);
    return BiomeGrid.problems(node, OVERWORLD, "biomes");
  }
}
