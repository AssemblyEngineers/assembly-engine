package org.assemblyengine.engine.command;

import java.util.List;
import org.assemblyengine.engine.core.Finding;

/// The verdict of `ae index diff`: the index agrees with the snapshot, it has drift, or it could
/// not be judged. A verdict that could not be judged is never an agreement.
public sealed interface DiffOutcome
    permits DiffOutcome.Agrees, DiffOutcome.Drifted, DiffOutcome.NotChecked {
  /// The snapshot reads every live record and gives each its expected content.
  ///
  /// @param read the count of live records read
  record Agrees(long read) implements DiffOutcome {}

  /// At least one read live record lost its content.
  ///
  /// @param drifted the count of drifted records; at least one
  /// @param read the count of live records read
  /// @param receipts the ids of the `since` receipts of the drifted records, each once, ascending
  /// @param unread the count of live records not read
  /// @param records the drifting records of a shared world, in index order
  record Drifted(long drifted, long read, List<String> receipts, long unread, List<Cell> records)
      implements DiffOutcome {
    /// Ordinary worlds report the aggregate verdict.
    public Drifted(long drifted, long read, List<String> receipts, long unread) {
      this(drifted, read, receipts, unread, List.of());
    }

    /// Copies the receipts and records.
    public Drifted {
      receipts = List.copyOf(receipts);
      records = List.copyOf(records);
    }
  }

  /// The visible record and all its applied contributors, including hidden claims.
  record Cell(
      String dimension, long x, long y, long z, String assembly, List<String> contributors) {
    public Cell {
      contributors = List.copyOf(contributors);
    }
  }

  /// The index could not be judged, so nothing is claimed about it.
  ///
  /// @param finding the finding that says why
  record NotChecked(Finding finding) implements DiffOutcome {}
}
