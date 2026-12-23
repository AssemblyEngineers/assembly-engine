package org.assemblyengine.sync.core;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.TimeUnit;
import org.assemblyengine.sync.core.JournalLines.BatchLine;
import org.assemblyengine.sync.core.game.GameAccess;
import org.assemblyengine.sync.protocol.ChunkPos;
import org.assemblyengine.sync.protocol.Cleanup;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Equality;
import org.assemblyengine.sync.protocol.Position;
import org.assemblyengine.sync.protocol.TransactionState;

/// The cleanup of a fidelity run that is `done`: puts back every cell the run changed, newest batch
/// first, then reads each of those cells back in one tick and records the cleanup `restored` with
/// the cells that differ.
///
/// The cells are put back as a failed transaction's are, by [Restorer], so a cell someone else
/// changed since is left as it is. The readback compares each cell with what it held before the
/// first batch that changed it, by the masks of the run's request. The cleanup of a client's
/// restore runs one batch a tick and its readback in a tick of its own; the cleanup at startup runs
/// each batch and the readback as a task of its own on the server thread, as the restoration of a
/// stopped transaction does.
final class CleanupRun {
  private static final System.Logger LOG = System.getLogger("assembly-sync");

  private final Transactions owner;
  private final GameAccess game;
  private final TransactionState done;
  private final String dimension;
  private final Equality equality;
  private final Restorer restorer;
  private final List<BatchLine> batches;
  // The batch to put back next, counting down from the newest.
  private int next;

  /// Prepares the cleanup of a run from what its journal file holds.
  private CleanupRun(Transactions owner, TransactionState done, JournalLines.Run run) {
    this.owner = owner;
    this.game = owner.game;
    this.done = done;
    this.dimension = run.request().dimension();
    this.equality = new Equality(run.request().masks());
    this.restorer = new Restorer(game, run.request());
    this.batches = run.batches();
    this.next = batches.size() - 1;
  }

  /// Reads the journal file of a fidelity run that is `done`. A file that is missing or does not
  /// read fails with an [IOException] or an [IllegalStateException], and nothing is restored.
  static CleanupRun load(Transactions owner, TransactionState done) throws IOException {
    return new CleanupRun(owner, done, JournalLines.read(owner.journal, done.id()));
  }

  /// Begins putting the run back, in the first tick after its restore was answered 202. The run's
  /// state is `restoring` already.
  void start() {
    game.afterTick(this::step);
  }

  /// Puts back the next batch and goes on in the next tick, or, once every batch is back, reads the
  /// cells back and records the outcome.
  private void step() {
    guarded(() -> {
      if (next >= 0) {
        restorer.restore(batches.get(next));
        next--;
        game.afterTick(this::step);
      } else {
        record(readBack());
      }
    });
  }

  /// Makes the cleanup `restored` durable, and only then lets a lookup answer it. A line that
  /// cannot be written or flushed, or whose flush stalls for 30 seconds, shuts the server down
  /// instead. The run stays `restoring` for readers until then, so the mod accepts no other
  /// transaction, and the next start puts the run back again and records it.
  private void record(TransactionState restored) {
    // The callback only hands the outcome over, so the future it returns has nothing to check.
    // Error Prone needs it bound, and Java 17 has no `_` to bind it to.
    @SuppressWarnings("unused")
    var unused =
        owner
            .journal
            .append(Journal.REGISTRY, restored.toBytes())
            .orTimeout(owner.stall.toMillis(), TimeUnit.MILLISECONDS)
            .whenComplete((offset, error) -> {
              if (error == null) {
                game.afterTick(() -> owner.publish(restored));
              } else {
                LOG.log(
                    System.Logger.Level.ERROR,
                    "The cleanup of a fidelity run could not be journaled",
                    error);
                game.shutDown();
              }
            });
  }

  /// Runs the work of a tick. A broken invariant, or anything else that leaves the work, leaves the
  /// run partly put back with no way to finish it in this start, so the server shuts down and the
  /// next start cleans the run up from its journal. An exception that is not a broken invariant
  /// goes on to the game, which logs a task that throws, because main source may not catch a broad
  /// type.
  private void guarded(Runnable work) {
    boolean settled = false;
    try {
      work.run();
      settled = true;
    } catch (IllegalStateException | IllegalArgumentException | UncheckedIOException e) {
      LOG.log(System.Logger.Level.ERROR, "The cleanup of a fidelity run broke an invariant", e);
      game.shutDown();
      settled = true;
    } finally {
      if (!settled) {
        game.shutDown();
      }
    }
  }

  /// Puts the run back and records its cleanup `restored`, before the mod accepts any request. Each
  /// batch, newest first, and then the readback is a task of its own on the server thread. A
  /// journal that does not take the line stops the mod from starting.
  TransactionState restoreNow() throws IOException {
    for (int i = batches.size() - 1; i >= 0; i--) {
      BatchLine batch = batches.get(i);
      game.onServerThread(() -> {
        restorer.restore(batch);
        return Boolean.TRUE;
      });
    }
    TransactionState restored = game.onServerThread(this::readBack);
    owner.confirm(owner.journal.append(Journal.REGISTRY, restored.toBytes()));
    return restored;
  }

  /// Reads every cell the run changed, in the tick this runs in, and returns the run with its
  /// cleanup `restored` and each cell that does not equal what it held before the run, ascending by
  /// y, then z, then x. The cells' chunks are retained while they are read, as a restoration
  /// retains them.
  private TransactionState readBack() {
    Map<Position, Content> before = before();
    Set<ChunkPos> chunks = new LinkedHashSet<>();
    for (Position at : before.keySet()) {
      chunks.add(Chunks.of(at));
    }
    var differing = new TreeSet<Position>(Restorer.BY_Y_THEN_Z_THEN_X);
    var retained = new ArrayList<ChunkPos>();
    try {
      for (ChunkPos chunk : chunks) {
        game.retain(dimension, chunk);
        retained.add(chunk);
      }
      for (Map.Entry<Position, Content> cell : before.entrySet()) {
        if (!equality.matches(game.readCell(dimension, cell.getKey()), cell.getValue())) {
          differing.add(cell.getKey());
        }
      }
    } finally {
      for (ChunkPos chunk : retained) {
        game.release(dimension, chunk);
      }
    }
    return done.withCleanup(new Cleanup.Restored(List.copyOf(differing)));
  }

  /// What each cell the run changed held before the first batch that changed it: the cells its
  /// units changed and its collateral cells, from the oldest batch that names each.
  private Map<Position, Content> before() {
    var before = new LinkedHashMap<Position, Content>();
    for (BatchLine batch : batches) {
      for (CellChange change : batch.changes()) {
        before.putIfAbsent(change.at(), change.before());
      }
      for (CellChange change : batch.collateral()) {
        before.putIfAbsent(change.at(), change.before());
      }
    }
    return before;
  }
}
