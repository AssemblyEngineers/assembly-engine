package org.assemblyengine.engine.ownership;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Function;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.index.Chunk;
import org.assemblyengine.engine.index.IndexReader;
import org.assemblyengine.engine.index.IndexRecord;
import org.assemblyengine.engine.index.IndexView;
import org.assemblyengine.engine.ownership.OwnershipHistory.Written;
import org.assemblyengine.engine.reader.Reading;
import org.assemblyengine.engine.receipt.ReceiptStore;
import org.assemblyengine.engine.receipt.StoredReceipt;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.world.Coordinates;
import org.jspecify.annotations.Nullable;

/// Which of some elements wrote the block that each cell still holds, as the ownership index and
/// the receipts say. A block that an element adopted is not one it wrote. A solver may ask cell by
/// cell, so the receipts and the index are read at the first question and kept, and each request
/// and plan is read once however many questions follow.
///
/// It takes no lock and writes nothing. A store it cannot judge gives no answer and no finding,
/// since planning reports such a store.
public final class ElementWrites {
  private final Path site;
  private final String dimension;
  private final Function<Position, Optional<Content>> blocks;
  private final Set<String> elements;
  private boolean opened;
  private @Nullable Store store;

  /// Answers for cells of one dimension of a site.
  ///
  /// @param blocks what the snapshot holds in a cell, or empty for an unknown cell
  /// @param elements the names of the elements to answer for
  public ElementWrites(
      Path site,
      String dimension,
      Function<Position, Optional<Content>> blocks,
      Set<String> elements) {
    this.site = site;
    this.dimension = dimension;
    this.blocks = blocks;
    this.elements = Set.copyOf(elements);
  }

  /// The element that wrote the block at each position. A position none of the elements answers for
  /// has no entry.
  public Map<Position, String> writers(Collection<Position> positions) {
    try {
      if (!opened) {
        opened = true;
        store = open();
      }
      return store == null ? Map.of() : judge(store, positions);
    } catch (EngineIoException unreadable) {
      store = null;
      return Map.of();
    }
  }

  /// What the first question reads: the records an answer can rest on, by cell, the history that
  /// accounts for them and the names of their elements.
  private record Store(
      Map<org.assemblyengine.sync.protocol.Position, IndexRecord> records,
      Map<Integer, String> names,
      OwnershipHistory history) {}

  /// Nothing when a receipt is not merged, since the index then does not say what the cells hold,
  /// or when a store is refused.
  private @Nullable Store open() throws EngineIoException {
    var receiptStore = new ReceiptStore(site);
    if (!Chunk.directories(dimension)
        || !(receiptStore.checked() instanceof Outcome.Done<List<StoredReceipt>>(var receipts))
        || receipts.stream().anyMatch(RecordedContent::unmerged)) {
      return null;
    }
    if (!(IndexReader.partWithDimension(site, receipts, List.of(), dimension)
        instanceof Reading.Accepted<IndexView>(var view))) {
      return null;
    }

    var names = new LinkedHashMap<Integer, String>();
    view.manifest()
        .elements()
        .forEach((name, id) -> {
          if (elements.contains(name)) names.put(id, name);
        });
    var records = new LinkedHashMap<org.assemblyengine.sync.protocol.Position, IndexRecord>();
    for (List<IndexRecord> chunk : view.chunks().values()) {
      ScopedClaims claims = ScopedClaims.in(chunk, view.scopedRoles());
      for (IndexRecord record : chunk) {
        if (record.isLive() && names.containsKey(record.element()) && !claims.retains(record)) {
          records.put(record.position(), record);
        }
      }
    }

    var byNumber = new TreeMap<Long, StoredReceipt>();
    receipts.forEach(receipt -> byNumber.put(receipt.number(), receipt));
    var history = new OwnershipHistory(site, receiptStore, view, byNumber, dimension);
    history.covering(List.copyOf(records.values()));
    return new Store(records, names, history);
  }

  /// The records of the positions that the history accounts for as written, and whose cells still
  /// hold what was written.
  private Map<Position, String> judge(Store opened, Collection<Position> positions)
      throws EngineIoException {
    var asked = new ArrayList<IndexRecord>();
    for (Position at : positions) {
      IndexRecord record = opened.records().get(Coordinates.toSync(at));
      if (record != null) asked.add(record);
    }

    var writers = new LinkedHashMap<Position, String>();
    opened
        .history()
        .established(asked)
        .forEach((record, evidence) -> {
          if (!(evidence instanceof Written written)) return;
          Position at = Coordinates.fromSync(record.position());
          boolean left =
              blocks
                  .apply(at)
                  .filter(found ->
                      !RecordedContent.drifted(written, found, record.position(), Map.of()))
                  .isPresent();
          if (left) writers.put(at, opened.names().get(record.element()));
        });
    return writers;
  }
}
