package org.assemblyengine.sync.core;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import org.assemblyengine.sync.protocol.ChunkPos;
import org.assemblyengine.sync.protocol.Position;
import org.assemblyengine.sync.protocol.Progress;
import org.assemblyengine.sync.protocol.TransactionState;

/// Shared observations of transaction execution in the fake game.
final class ExecutionTestFixtures {
  private ExecutionTestFixtures() {}

  static Position at(long x, long y, long z) {
    return new Position(x, y, z);
  }

  static ChunkPos chunk(int cx, int cz) {
    return new ChunkPos(cx, cz);
  }

  static List<Position> writtenPositions(FakeGame game) {
    var positions = new ArrayList<Position>();
    for (FakeGame.Write write : game.writes()) {
      positions.add(write.at());
    }
    return positions;
  }

  static List<Position> skippedOf(TransactionState state) {
    return ((Progress.Failed) state.progress()).skipped();
  }

  /// The sizes of the batches a transaction journaled, in order.
  static List<Integer> batchSizes(Harness mod, String key) throws IOException {
    String file = JournalLines.fileOf(Harness.idOf(key));
    var sizes = new ArrayList<Integer>();
    try (var journal = new Journal(mod.game.journalDirectory(), Journal::force)) {
      List<Journal.Span> spans = journal.scan(file);
      for (Journal.Span span : spans.subList(1, spans.size())) {
        sizes.add(JournalLines.batchOf(journal.read(file, span)).changes().size());
      }
    }
    return sizes;
  }
}
