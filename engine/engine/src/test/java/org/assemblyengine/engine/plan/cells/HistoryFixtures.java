package org.assemblyengine.engine.plan.cells;

import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeMap;
import org.assemblyengine.engine.index.IndexAcceptance;
import org.assemblyengine.engine.index.IndexManifest;
import org.assemblyengine.engine.index.IndexReader;
import org.assemblyengine.engine.index.IndexView;
import org.assemblyengine.engine.language.OpenedWorld;
import org.assemblyengine.engine.reader.Reading;
import org.assemblyengine.engine.receipt.ReceiptStore;
import org.assemblyengine.engine.receipt.StoredReceipt;

/// Attach projections to independently assembled receipt and chunk fixtures. The tests supply
/// numerical records and companion bytes separately so they can exercise replay disagreements.
public final class HistoryFixtures {
  private HistoryFixtures() {}

  /// Project the checked metadata before binding the final manifest to its last receipt.
  public static IndexManifest headed(
      OpenedWorld world, IndexManifest manifest, List<IndexAcceptance> acceptances)
      throws IOException {
    var store = new ReceiptStore(world);
    var receipts = new ArrayList<>(((Reading.Accepted<List<StoredReceipt>>) store.read()).value());
    var last = receipts.getLast();
    if (last.id().equals(manifest.receipt()) && last.indexAfter().isEmpty()) {
      // Only the final manifest fingerprint is still unknown, and the projection excludes it.
      receipts.set(receipts.size() - 1, last.withIndexAfter(last.requestFingerprint()));
    }
    var index = new IndexView(true, manifest, new TreeMap<>(), acceptances);
    var heads = HistoryInventory.project(world, index, receipts);
    var directory = world.root().resolve(IndexReader.directory(world));
    Files.createDirectories(directory.resolve("heads"));
    try (var previous = Files.list(directory.resolve("heads"))) {
      for (var file : previous.toList()) Files.delete(file);
    }
    for (var head : heads) Files.write(directory.resolve(head.path()), head.bytes());
    return manifest.withHeads(heads.stream().map(HistoryHead::pair).toList());
  }
}
