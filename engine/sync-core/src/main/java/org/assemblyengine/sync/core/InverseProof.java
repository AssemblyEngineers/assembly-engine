package org.assemblyengine.sync.core;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Optional;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.sync.protocol.Cell;
import org.assemblyengine.sync.protocol.Place;
import org.assemblyengine.sync.protocol.Position;
import org.assemblyengine.sync.protocol.Progress;
import org.assemblyengine.sync.protocol.Purpose;
import org.assemblyengine.sync.protocol.RefusalCode;
import org.assemblyengine.sync.protocol.TransactionRequest;
import org.assemblyengine.sync.protocol.TransactionState;

/// Only the server's own completed request can authorize a relaxed expectation. This runs on the
/// HTTP thread, after the ordinary checks and before the transaction reserves its key.
final class InverseProof {
  private InverseProof() {}

  /// Ordinary requests need no journal lookup. One reference suffices to check the whole inverse.
  static Optional<Reply> refusal(Transactions transactions, TransactionRequest request) {
    for (List<Cell> unit : request.units()) {
      for (Cell cell : unit) {
        if (cell.runningWaterOf().isPresent()) {
          return check(transactions, request, cell);
        }
      }
    }
    return Optional.empty();
  }

  /// Require a completed plan and its own request bytes before using them as evidence.
  private static Optional<Reply> check(
      Transactions transactions, TransactionRequest request, Cell marked) {
    String id = marked.runningWaterOf().orElseThrow();
    TransactionState state = transactions.lookup(id).orElse(null);
    if (state == null
        || !(state.progress() instanceof Progress.Done)
        || state.purpose() != Purpose.PLAN) {
      return invalid(marked, "Running water needs a completed plan transaction on this server.");
    }
    if (request.purpose() != Purpose.PLAN) {
      return invalid(marked, "A fidelity run cannot expect running water.");
    }
    try {
      String file = JournalLines.fileOf(id);
      List<Journal.Span> spans = transactions.journal.firstLine(file);
      if (spans.isEmpty()) {
        return invalid(marked, "The completed transaction's request is missing.");
      }
      byte[] body = transactions.journal.read(file, spans.get(0));
      if (!state.request().records(Fingerprint.of(body).text())) {
        return invalid(marked, "The completed transaction's request has a different fingerprint.");
      }
      TransactionRequest original = JournalLines.accepted(body);
      if (!original.key().equals(state.key())
          || original.purpose() != Purpose.PLAN
          || !original.dimension().equals(request.dimension())
          || !reverses(original, request, id)) {
        return invalid(marked, "Running water requires the inverse of the completed transaction.");
      }
      return Optional.empty();
    } catch (IOException | IllegalStateException e) {
      return Optional.of(Refusals.fault("the completed transaction's request could not be read."));
    }
  }

  private static Optional<Reply> invalid(Cell marked, String message) {
    return Optional.of(
        Refusals.of(RefusalCode.INVALID_CELLS, message, List.of(new Place.AtCell(marked.at()))));
  }

  /// The rollback may reorder units and omit whole units, so match each by its last cell.
  private static boolean reverses(
      TransactionRequest original, TransactionRequest request, String id) {
    var byLast = new LinkedHashMap<Position, List<Cell>>();
    for (List<Cell> unit : original.units()) {
      for (Cell cell : unit) {
        if (cell.runningWaterOf().isPresent()) {
          return false;
        }
      }
      byLast.put(unit.get(unit.size() - 1).at(), unit);
    }
    for (List<Cell> unit : request.units()) {
      List<Cell> applied = byLast.get(unit.get(0).at());
      if (applied == null || applied.size() != unit.size()) {
        return false;
      }
      for (int i = 0; i < unit.size(); i++) {
        Cell sent = unit.get(i);
        Cell before = applied.get(unit.size() - 1 - i);
        if (!sent.at().equals(before.at())
            || !sent.write().equals(before.expect())
            || !sent.expect().equals(before.write())) {
          return false;
        }
        if (sent.runningWaterOf().isPresent()
            && (!sent.runningWaterOf().get().equals(id)
                || !Cell.airOrRunningWater(before.write()))) {
          return false;
        }
      }
    }
    return true;
  }
}
