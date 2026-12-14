package org.assemblyengine.sync.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.util.List;
import org.assemblyengine.sync.protocol.Cell;
import org.assemblyengine.sync.protocol.Failure;
import org.assemblyengine.sync.protocol.Progress;
import org.assemblyengine.sync.protocol.TransactionRequest;
import org.assemblyengine.sync.protocol.TransactionState;

/// Shared transaction fixtures used by the execution and shutdown tests.
final class TransactionTestSupport {
  static final String KEY = "site-a:apply:0001";
  static final long TWENTY_MS = 20_000_000L;

  private TransactionTestSupport() {}

  static List<Cell> unit(Cell... cells) {
    return List.of(cells);
  }

  static boolean ended(TransactionState state) {
    return state.progress() instanceof Progress.Done || state.progress() instanceof Progress.Failed;
  }

  static void runToEnd(Harness mod) {
    mod.game.tickUntil(() -> ended(mod.state(KEY)));
  }

  static void assertQuiet(Harness mod) {
    assertEquals(0, mod.game.retainedNow(), "no chunk is still retained");
    assertUnfenced(mod);
  }

  private static void assertUnfenced(Harness mod) {
    for (int cx = -2; cx <= 40; cx++) {
      for (int cz = -2; cz <= 40; cz++) {
        assertFalse(
            mod.transactions.fence.holds(TxFixtures.WORLD, cx, cz), "fenced: " + cx + "," + cz);
      }
    }
  }

  static Failure failureOf(TransactionState state) {
    return ((Progress.Failed) state.progress()).failure();
  }

  /// A game with stone under every cell the request expects, ready for the request.
  static FakeGame worldFor(TransactionRequest request) {
    return TxFixtures.stoneUnder(TxFixtures.game(), request);
  }
}
