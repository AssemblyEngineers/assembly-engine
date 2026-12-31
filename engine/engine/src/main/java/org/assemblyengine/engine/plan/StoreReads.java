package org.assemblyengine.engine.plan;

import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.index.IndexReader;
import org.assemblyengine.engine.index.IndexView;
import org.assemblyengine.engine.layout.WorldView;
import org.assemblyengine.engine.ownership.ElementWrites;
import org.assemblyengine.engine.reader.Reading;
import org.assemblyengine.engine.receipt.ReceiptStore;
import org.assemblyengine.engine.receipt.StoredReceipt;
import org.jspecify.annotations.Nullable;

/// The receipts and the ownership index of one compile. A saved solve may have to ask them before
/// the elements are lowered, and the plan reads them after, so each is read once and kept.
final class StoreReads implements ElementWrites.Reads {
  private final Path site;
  private final @Nullable WorldView layout;
  private @Nullable Outcome<List<StoredReceipt>> checked;
  private @Nullable Part judged;
  private @Nullable IndexView whole;

  /// The index as a saved solve read it, with every chunk file of one dimension.
  private record Part(String dimension, IndexView view) {}

  StoreReads(Path site) {
    this.site = site;
    layout = null;
  }

  StoreReads(WorldView layout) {
    this.site = layout.root();
    this.layout = layout;
  }

  /// The final ownership checks require fresh receipts and index records.
  void refresh() {
    checked = null;
    judged = null;
    whole = null;
  }

  /// The receipts of the store, or the findings that refuse them.
  Outcome<List<StoredReceipt>> checked() throws EngineIoException {
    var read = checked;
    if (read == null) {
      read = (layout == null ? new ReceiptStore(site) : new ReceiptStore(layout)).checked();
      checked = read;
    }
    return read;
  }

  @Override
  public Optional<List<StoredReceipt>> receipts() throws EngineIoException {
    return checked() instanceof Outcome.Done<List<StoredReceipt>>(var receipts)
        ? Optional.of(receipts)
        : Optional.empty();
  }

  @Override
  public Optional<IndexView> whole(Path site, List<StoredReceipt> receipts)
      throws EngineIoException {
    if (whole == null) whole = ElementWrites.Reads.super.whole(site, receipts).orElse(null);
    return Optional.ofNullable(whole);
  }

  @Override
  public Optional<IndexView> whole(WorldView layout, List<StoredReceipt> receipts)
      throws EngineIoException {
    if (whole == null) whole = ElementWrites.Reads.super.whole(layout, receipts).orElse(null);
    return Optional.ofNullable(whole);
  }

  @Override
  public Optional<IndexView> index(List<StoredReceipt> receipts, String dimension)
      throws EngineIoException {
    if (whole != null) return Optional.of(whole.in(dimension));
    var result =
        layout == null
            ? IndexReader.partWithDimension(site, receipts, List.of(), dimension)
            : IndexReader.partWithDimension(layout, receipts, List.of(), dimension);
    if (!(result instanceof Reading.Accepted<IndexView>(var view))) {
      return Optional.empty();
    }
    judged = new Part(dimension, view);
    return Optional.of(view);
  }

  /// The part of the index that a plan reads, from what a saved solve read where it did.
  Reading<IndexView> forPlan(List<StoredReceipt> receipts, IndexReader.PlanScope scope)
      throws EngineIoException {
    if (whole != null) return new Reading.Accepted<>(whole.in(scope.dimension()));
    var read = judged;
    if (layout != null) {
      return read != null && read.dimension().equals(scope.dimension())
          ? IndexReader.extend(layout, receipts, read.view(), scope.chunks())
          : IndexReader.forPlan(layout, receipts, scope);
    }
    return read != null && read.dimension().equals(scope.dimension())
        ? IndexReader.extend(site, receipts, read.view(), scope.chunks())
        : IndexReader.forPlan(site, receipts, scope);
  }
}
