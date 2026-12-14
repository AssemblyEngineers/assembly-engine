package org.assemblyengine.sync.protocol;

import java.util.List;

/// The cleanup of a fidelity run that reached `done`, or none for any other transaction.
///
/// A cleanup moves only from `awaiting` to `restoring` to `restored`, or from `awaiting` or
/// `restoring` to `restored` at startup. `restored` is final. Only a fidelity run in state `done`
/// holds a cleanup, and one in that state always does.
public sealed interface Cleanup
    permits Cleanup.None, Cleanup.Awaiting, Cleanup.Restoring, Cleanup.Restored {
  /// The transaction has no cleanup: it is a plan transaction, or a fidelity run that is not
  /// `done`. A fidelity run that reaches `done` moves on to `awaiting`.
  record None() implements Cleanup {}

  /// The run is `done` and waits for `POST /v1/transactions/{id}/restore`. Moves on to `restoring`,
  /// or to `restored` at startup.
  record Awaiting() implements Cleanup {}

  /// The mod is putting back the cells the run changed. Moves on to `restored`.
  record Restoring() implements Cleanup {}

  /// The mod has put back the cells the run changed and read them. Final.
  ///
  /// @param differing each cell the run changed that does not hold, by the readback, the content it
  ///   held before the run, ascending by y, then z, then x
  record Restored(List<Position> differing) implements Cleanup {
    /// Refuses cells that are not in ascending order.
    public Restored {
      differing = List.copyOf(differing);
      for (int i = 1; i < differing.size(); i++) {
        if (Position.compareYzx(differing.get(i - 1), differing.get(i)) >= 0) {
          throw Violation.at(
              "/differing/" + i, "must come after the cell before it, by y, z and x");
        }
      }
    }
  }
}
