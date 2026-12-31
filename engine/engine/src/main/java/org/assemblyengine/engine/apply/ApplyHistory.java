package org.assemblyengine.engine.apply;

import java.nio.file.Path;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.history.PendingOperation;
import org.assemblyengine.engine.index.Chunk;
import org.assemblyengine.engine.index.IndexFiles;
import org.assemblyengine.engine.index.IndexReader;
import org.assemblyengine.engine.index.IndexView;
import org.assemblyengine.engine.layout.WorldView;
import org.assemblyengine.engine.reader.Reading;
import org.assemblyengine.engine.receipt.ReceiptStore;
import org.assemblyengine.engine.receipt.StoredReceipt;
import org.assemblyengine.engine.store.SnapshotStore;
import org.jspecify.annotations.Nullable;

/// Keep receipt, index and snapshot reads in the namespace selected for the operation.
record ApplyHistory(Path root, @Nullable WorldView layout) {
  ApplyHistory(Path root) {
    this(root, null);
  }

  ApplyHistory(WorldView layout) {
    this(layout.root(), layout);
  }

  ReceiptStore receipts() {
    return layout == null ? new ReceiptStore(root) : new ReceiptStore(layout);
  }

  SnapshotStore snapshots() {
    return layout == null ? new SnapshotStore(root) : new SnapshotStore(layout);
  }

  IndexFiles.Lock lock() throws EngineIoException {
    return layout == null ? IndexFiles.lock(root) : IndexFiles.lock(layout);
  }

  /// Never start a new operation over pending work. Settlement is an explicit world command.
  Optional<Finding> unsettled() throws EngineIoException {
    return layout == null ? Optional.empty() : PendingOperation.preflight(layout);
  }

  Reading<IndexView> whole(List<StoredReceipt> receipts) throws EngineIoException {
    return layout == null ? IndexReader.whole(root, receipts) : IndexReader.whole(layout, receipts);
  }

  /// Read exactly the affected chunks against the accepted history.
  Reading<IndexView> part(List<StoredReceipt> receipts, Collection<Chunk> chunks)
      throws EngineIoException {
    return layout == null
        ? IndexReader.part(root, receipts, chunks)
        : IndexReader.part(layout, receipts, chunks);
  }

  /// A release can affect cells outside the request's chunks.
  Reading<IndexView> partWithDimension(
      List<StoredReceipt> receipts, Collection<Chunk> chunks, String dimension)
      throws EngineIoException {
    return layout == null
        ? IndexReader.partWithDimension(root, receipts, chunks, dimension)
        : IndexReader.partWithDimension(layout, receipts, chunks, dimension);
  }
}
