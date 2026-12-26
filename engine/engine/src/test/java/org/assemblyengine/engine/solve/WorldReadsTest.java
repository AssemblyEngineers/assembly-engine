package org.assemblyengine.engine.solve;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonBoolean;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.engine.solve.SolveInputs.Query;
import org.assemblyengine.engine.solve.SolveInputs.Read;
import org.junit.jupiter.api.Test;

/// Checks what a record keeps of repeated and concurrent reads and how it refuses too many cells.
class WorldReadsTest {
  private static final int THREADS = 4;
  private static final int CELLS = 40_000;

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

  /// A solver may read from several threads, and a read that a race drops is a change that a later
  /// compile does not look for. The rounds give such a race many chances to show.
  @Test
  void keepsEveryReadOfSeveralThreads() throws InterruptedException {
    for (int round = 0; round < 20; round++) {
      var record = new WorldReads();
      var waiting = new AtomicInteger(THREADS);
      var threads = new ArrayList<Thread>();
      for (int thread = 0; thread < THREADS; thread++) {
        int first = thread;
        Runnable reads =
            () -> {
              waiting.decrementAndGet();
              while (waiting.get() > 0) Thread.onSpinWait();
              for (int y = first; y < CELLS; y += THREADS) {
                record.record(new Query(y % 7, y, 0, Read.ENTITY), () -> JsonBoolean.FALSE);
              }
            };
        threads.add(Thread.ofPlatform().daemon().start(reads));
      }
      // A record broken by a race can leave a thread in a loop.
      for (Thread thread : threads) assertTrue(thread.join(Duration.ofMinutes(1)), "still reading");
      assertEquals(CELLS, cells(record), "round " + round);
    }
  }

  private static long cells(WorldReads record) {
    var runs = (JsonArray) record.encode().members().get("runs");
    return runs.elements().stream()
        .mapToLong(run -> ((JsonInteger) ((JsonArray) run).elements().get(3)).value())
        .sum();
  }

  private static String written(WorldReads record) {
    return new String(CanonicalJson.write(record.encode()), StandardCharsets.UTF_8);
  }
}
