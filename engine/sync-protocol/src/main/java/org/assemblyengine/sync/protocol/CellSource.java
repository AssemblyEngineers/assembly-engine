package org.assemblyengine.sync.protocol;

import java.util.function.Consumer;

/// A transaction request that presents its cells one at a time, so that a use that needs one cell
/// at once, such as a check of a request that holds millions of them, need not hold them all. A
/// [TransactionRequest] presents the cells it holds, and [TransactionRequest#scan] reads them from
/// the bytes of a request body.
@FunctionalInterface
public interface CellSource {
  /// Gives each cell to the consumer, units in order and each unit's cells in order, and returns
  /// the request without its cells. The consumer may be given cells of a request that turns out not
  /// to be one, where a source reads a body, so what it keeps is kept for the request returned and
  /// not before.
  TransactionRequest.Outline walk(Consumer<Cell> cells);
}
