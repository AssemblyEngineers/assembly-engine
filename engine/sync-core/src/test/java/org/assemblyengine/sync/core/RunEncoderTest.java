package org.assemblyengine.sync.core;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.Map;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.SnapshotChunk;
import org.junit.jupiter.api.Test;

/// Pins the palette and runs of a chunk: contents listed once in the order cells first hold them,
/// and no two adjacent runs with one index.
class RunEncoderTest {
  private static final Content DIRT = new Content.Plain("minecraft:dirt", Map.of());
  private static final Content STONE = new Content.Plain("minecraft:stone", Map.of());
  private static final Content CHEST =
      new Content.WithPayload("minecraft:chest", Map.of("facing", "north"), "CgAA");
  private static final Content OTHER_CHEST =
      new Content.WithPayload("minecraft:chest", Map.of("facing", "north"), "CgAB");

  @Test
  void aContentThatReturnsKeepsItsPaletteIndexAndEqualNeighborsMergeIntoOneRun() {
    var encoder = new RunEncoder<Content>();

    for (Content cell : List.of(STONE, STONE, DIRT, DIRT, DIRT, STONE)) {
      encoder.accept(cell);
    }

    RunEncoder.Encoded<Content> encoded = encoder.finish();
    assertEquals(List.of(STONE, DIRT), encoded.palette());
    assertEquals(
        List.of(
            new SnapshotChunk.Run(0, 2), new SnapshotChunk.Run(1, 3), new SnapshotChunk.Run(0, 1)),
        encoded.runs());
  }

  @Test
  void biomesAreEncodedAsTheCellsAre() {
    var encoder = new RunEncoder<String>();

    for (String biome : List.of("b:swamp", "b:plains", "b:plains", "b:swamp", "b:desert")) {
      encoder.accept(biome);
    }

    RunEncoder.Encoded<String> encoded = encoder.finish();
    assertEquals(List.of("b:swamp", "b:plains", "b:desert"), encoded.palette());
    assertEquals(
        List.of(
            new SnapshotChunk.Run(0, 1),
            new SnapshotChunk.Run(1, 2),
            new SnapshotChunk.Run(0, 1),
            new SnapshotChunk.Run(2, 1)),
        encoded.runs());
  }

  @Test
  void twoContentsOfOneBlockThatDifferInTheirPayloadAreTwoPaletteEntries() {
    var encoder = new RunEncoder<Content>();

    for (Content cell : List.of(CHEST, OTHER_CHEST, OTHER_CHEST)) {
      encoder.accept(cell);
    }

    RunEncoder.Encoded<Content> encoded = encoder.finish();
    assertEquals(List.of(CHEST, OTHER_CHEST), encoded.palette());
    assertEquals(List.of(new SnapshotChunk.Run(0, 1), new SnapshotChunk.Run(1, 2)), encoded.runs());
  }
}
