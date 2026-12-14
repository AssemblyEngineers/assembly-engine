package org.assemblyengine.sync.protocol;

import java.util.List;

/// How far a transaction has come, with what only that stage of it holds.
///
/// The state moves from `queued` to `running` to `done`, or from `queued` or `running` to
/// `restoring` to `failed`. A restart that restores a transaction the server stopped during moves
/// it from `queued` straight to `failed`. `done` and `failed` are final. The mod journals `queued`,
/// `done` and `failed` only. Each stage holds the members its variant lists: `finished_tick` in
/// `done` and `failed`, `failure` in `restoring` and `failed`, and `skipped` in `failed` only.
public sealed interface Progress
    permits Progress.Queued, Progress.Running, Progress.Restoring, Progress.Done, Progress.Failed {
  /// The state's name on the wire.
  String state();

  /// Accepted and waiting to be written. Moves on to `running` or `restoring`, and to `failed`
  /// directly when a restart restores a transaction the server stopped during.
  record Queued() implements Progress {
    @Override
    public String state() {
      return "queued";
    }
  }

  /// Being written. Moves on to `done`, or to `restoring` when the transaction fails.
  record Running() implements Progress {
    @Override
    public String state() {
      return "running";
    }
  }

  /// Failed, and restoring the cells written. Moves on to `failed`.
  ///
  /// @param failure why the transaction failed
  record Restoring(Failure failure) implements Progress {
    @Override
    public String state() {
      return "restoring";
    }
  }

  /// Written in full. Final.
  ///
  /// @param finishedTick the game time of the tick in which the transaction reached `done`
  record Done(long finishedTick) implements Progress {
    /// Refuses a negative tick.
    public Done {
      Rules.tick(finishedTick, "/finished_tick");
    }

    @Override
    public String state() {
      return "done";
    }
  }

  /// Failed and restored. Final.
  ///
  /// @param failure why the transaction failed
  /// @param finishedTick the game time of the tick in which the transaction reached `failed`
  /// @param skipped each cell restoring skipped because someone else changed it, ascending by y,
  ///   then z, then x
  record Failed(Failure failure, long finishedTick, List<Position> skipped) implements Progress {
    /// Refuses a negative tick and skipped cells that are not in ascending order.
    public Failed {
      Rules.tick(finishedTick, "/finished_tick");
      skipped = List.copyOf(skipped);
      for (int i = 1; i < skipped.size(); i++) {
        if (Position.compareYzx(skipped.get(i - 1), skipped.get(i)) >= 0) {
          throw Violation.at("/skipped/" + i, "must come after the cell before it, by y, z and x");
        }
      }
    }

    @Override
    public String state() {
      return "failed";
    }
  }
}
