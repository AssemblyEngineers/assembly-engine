package org.assemblyengine.engine.solve;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.JsonBoolean;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.engine.solve.SolveInputs.Query;
import org.assemblyengine.engine.solve.SolveInputs.Read;
import org.junit.jupiter.api.Test;

/// Checks what a record keeps of repeated reads and how it refuses too many cells.
class WorldReadsTest {
  @Test
  void keepsTheFirstAnswerToAQuestion() {
    var record = new WorldReads();
    var query = new Query(0, 0, 0, Read.ENTITY);
    record.record(query, () -> JsonBoolean.TRUE);
    record.record(
        query,
        () -> {
          throw new AssertionError("a question asked before needs no answer");
        });

    assertEquals("{\"cells\":[{\"entity\":true}],\"runs\":[[0,0,0,1,0]]}", written(record));
  }

  /// The limit counts cells and not questions. A smaller limit stands for the real one, which takes
  /// gigabytes of reads to reach.
  @Test
  void refusesMoreCellsThanTheLimit() {
    int limit = 1_000;
    var record = new WorldReads(limit);
    for (int y = 0; y < limit; y++) {
      record.record(new Query(0, y, 0, Read.ENTITY), () -> JsonBoolean.TRUE);
      record.record(new Query(0, y, 0, Read.BIOME), () -> JsonNull.NULL);
    }
    assertTrue(written(record).contains("[0,0,0,1000,0]"));

    record.record(new Query(0, limit, 0, Read.ENTITY), () -> JsonBoolean.TRUE);
    var refusal = assertThrows(IllegalArgumentException.class, record::encode);
    assertEquals("a solve reads at most 1,000 cells", refusal.getMessage());
    assertEquals(67_108_864, WorldReads.MAX_CELLS);
  }

  private static String written(WorldReads record) {
    return new String(CanonicalJson.write(record.encode()), StandardCharsets.UTF_8);
  }
}
