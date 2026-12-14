package org.assemblyengine.build.reference;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.math.BigInteger;
import java.util.List;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/// How `SnapshotChunks` counts the cells a chunk's runs cover. No schema bounds a height or a run's
/// count, so a count that wrapped around a long would let runs that miss a chunk pass.
class SnapshotChunksTest {
  private static final ObjectMapper JSON = new ObjectMapper();
  private static final String PALETTE =
      "\"palette\":[{\"block\":\"minecraft:air\",\"properties\":{}},{\"block\":\"minecraft:stone\",\"properties\":{}}]";

  @Test
  void runsThatCoverTheChunkPass() {
    assertEquals(List.of(), problems("[0,256,1,98048]", BigInteger.valueOf(384)));
  }

  @Test
  void runsBeyondALongDoNotWrapToTheChunk() {
    assertEquals(
        List.of(
            "/chunks/0/runs cover 18446744073709649920 cells, not the chunk's 98304 (`R-SYNC-54`)"),
        problems("[0,9223372036854775807,1,9223372036854775807,0,98306]", BigInteger.valueOf(384)));
  }

  @Test
  void aHeightBeyondALongDoesNotWrapToTheRuns() {
    assertEquals(
        List.of(
            "/chunks/0/runs cover 98304 cells, not the chunk's 18446744073709649920 (`R-SYNC-54`)"),
        problems("[0,256,1,98048]", new BigInteger("72057594037928320")));
  }

  @Test
  void anIndexBeyondALongIsNoIndexOfThePalette() {
    assertEquals(
        List.of(
            "/chunks/0/runs/2 is not an index of the palette (`R-SYNC-54`)",
            "/chunks/0/palette lists a content no run uses (`R-SYNC-53`)"),
        problems("[0,256,18446744073709551616,98048]", BigInteger.valueOf(384)));
  }

  // The problems of a box of one `ok` chunk with two palette entries and the given runs.
  private static List<String> problems(String runs, BigInteger height) {
    JsonNode chunks =
        JSON.readTree(
            "[{\"chunk\":[0,0]," + PALETTE + ",\"runs\":" + runs + ",\"status\":\"ok\"}]");
    return SnapshotChunks.problems(chunks, 0, 0, 1, 1, height);
  }
}
