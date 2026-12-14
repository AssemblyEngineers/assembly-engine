package org.assemblyengine.sync.core;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.assemblyengine.sync.protocol.Cell;
import org.assemblyengine.sync.protocol.Parsed;
import org.assemblyengine.sync.protocol.TransactionRequest;

/// The lines of a transaction's journal file. The first line is the accepted request, in the wire
/// form. Every later line is one batch, in the same wire form: the request's key and dimension, no
/// masks, and units whose cells hold what each cell held before the batch as `expect` and what it
/// held once the batch was written as `write`. The first unit holds the cells the batch's units
/// changed, in the order it wrote them. Any further units, of at most 4,096 cells each, hold the
/// batch's collateral cells in the order the game first changed them. Reusing the request's shape
/// means the journal needs no second reader or writer for contents, and the line a restore reads is
/// checked by the protocol's own rules.
final class JournalLines {
  /// A batch as its journal line holds it.
  ///
  /// @param changes the cells the batch's units changed, in the order the batch wrote them
  /// @param collateral the batch's collateral cells, in the order the game first changed them
  record BatchLine(List<CellChange> changes, List<CellChange> collateral) {
    BatchLine {
      changes = List.copyOf(changes);
      collateral = List.copyOf(collateral);
    }
  }

  /// A transaction's journal file as it was read back.
  ///
  /// @param request the accepted request, which the first line holds
  /// @param batches the batch lines after it, oldest first
  record Run(TransactionRequest request, List<BatchLine> batches) {
    Run {
      batches = List.copyOf(batches);
    }
  }

  // A transaction's file begins with the accepted request, and its batches follow.
  private static final int REQUEST_LINE = 0;
  private static final int FIRST_BATCH_LINE = 1;
  // A batch line is not a request to accept, so it has no last tick to name.
  private static final long NO_LAST_TICK = 0;
  // The unit of a batch line that holds the cells the batch's units changed.
  private static final int CHANGES_UNIT = 0;
  // The most cells a unit of the wire form holds.
  private static final int MAX_UNIT_CELLS = 4096;

  private JournalLines() {}

  /// The file name of a transaction's journal.
  static String fileOf(String id) {
    return id + ".jsonl";
  }

  /// Reads the journal file of a transaction the mod accepted. Its first line was made durable
  /// before the transaction was answered 202, so a file that is missing or empty is a broken
  /// journal.
  static Run read(Journal journal, String id) throws IOException {
    String file = fileOf(id);
    List<Journal.Span> spans = journal.scan(file);
    if (spans.isEmpty()) {
      throw new IllegalStateException("the journal of an accepted transaction is missing: " + file);
    }

    TransactionRequest request = accepted(journal.read(file, spans.get(REQUEST_LINE)));
    var batches = new ArrayList<BatchLine>();
    for (Journal.Span span : spans.subList(FIRST_BATCH_LINE, spans.size())) {
      batches.add(batchOf(journal.read(file, span)));
    }
    return new Run(request, batches);
  }

  /// The line of a batch, which changed at least one cell.
  static byte[] batch(String key, String dimension, BatchLine batch) {
    var units = new ArrayList<List<Cell>>();
    units.add(cellsOf(batch.changes()));
    List<CellChange> collateral = batch.collateral();
    for (int from = 0; from < collateral.size(); from += MAX_UNIT_CELLS) {
      int to = Math.min(collateral.size(), from + MAX_UNIT_CELLS);
      units.add(cellsOf(collateral.subList(from, to)));
    }

    return new TransactionRequest(key, dimension, NO_LAST_TICK, Map.of(), units).toBytes();
  }

  /// The cells of a unit of a batch line, one for each change, in the same order.
  private static List<Cell> cellsOf(List<CellChange> changes) {
    var cells = new ArrayList<Cell>();
    for (CellChange change : changes) {
      cells.add(new Cell(change.at(), change.before(), change.after()));
    }
    return cells;
  }

  /// The batch a batch line holds. A line with one unit holds no collateral cells.
  static BatchLine batchOf(byte[] line) {
    List<List<Cell>> units = accepted(line).units();
    var collateral = new ArrayList<CellChange>();
    for (List<Cell> unit : units.subList(CHANGES_UNIT + 1, units.size())) {
      collateral.addAll(changesOf(unit));
    }

    return new BatchLine(changesOf(units.get(CHANGES_UNIT)), collateral);
  }

  /// The changes a unit of a batch line holds, in its order.
  private static List<CellChange> changesOf(List<Cell> unit) {
    var changes = new ArrayList<CellChange>();
    for (Cell cell : unit) {
      changes.add(new CellChange(cell.at(), cell.expect(), cell.write()));
    }
    return changes;
  }

  /// The accepted request that a transaction's first line holds.
  static TransactionRequest accepted(byte[] line) {
    Parsed<TransactionRequest> parsed = TransactionRequest.read(line);
    if (parsed instanceof Parsed.Accepted<TransactionRequest> accepted) {
      return accepted.value();
    }
    String reason = ((Parsed.Invalid<TransactionRequest>) parsed).refusal().message();
    throw new IllegalStateException("a journal line is not a request: " + reason);
  }
}
