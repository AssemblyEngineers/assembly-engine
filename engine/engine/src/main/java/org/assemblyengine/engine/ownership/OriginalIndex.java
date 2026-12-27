package org.assemblyengine.engine.ownership;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.engine.index.Chunk;
import org.assemblyengine.engine.index.IndexAcceptance;
import org.assemblyengine.engine.index.IndexChange;
import org.assemblyengine.engine.index.IndexManifest;
import org.assemblyengine.engine.index.IndexRecord;
import org.assemblyengine.engine.index.IndexView;
import org.assemblyengine.engine.receipt.StoredReceipt;
import org.assemblyengine.sync.protocol.Cell;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Position;
import org.jspecify.annotations.Nullable;

/// Reconstruct the index in receipt order. A missing plan can obscure only the cells named by its
/// checked request, confirmation and release coverage. The checked manifest still binds every
/// unaffected span, even when an earlier merge cannot be reconstructed in full.
final class OriginalIndex {
  private final IndexView actual;
  private final Map<String, Applied> applied = new LinkedHashMap<>();
  private final Map<IndexRecord, Content> contents = new LinkedHashMap<>();
  private final Set<Chunk> uncertain = new LinkedHashSet<>();
  private IndexView current =
      new IndexView(false, IndexManifest.empty(), new TreeMap<>(), List.of());
  private boolean complete = true;

  /// A reversal visits the named apply's write, confirmation and release chunks.
  private record Applied(StoredReceipt receipt, List<Chunk> chunks) {}

  OriginalIndex(IndexView actual) {
    this.actual = actual;
  }

  /// Bind the plan to the prior ownership, withholding its coverage when it cannot be checked.
  void apply(
      StoredReceipt receipt,
      StoredReceipt.Kind.Apply apply,
      String dimension,
      List<Cell> cells,
      @Nullable ReceiptPlan plan,
      Set<Chunk> unknown) {
    var chunks = new LinkedHashSet<Chunk>();
    cells.forEach(cell -> chunks.add(Chunk.of(dimension, cell.at())));
    apply
        .confirmChunks()
        .forEach(chunk -> chunks.add(new Chunk(dimension, chunk.cx(), chunk.cz())));
    apply
        .releaseChunks()
        .forEach(chunk -> chunks.add(new Chunk(dimension, chunk.cx(), chunk.cz())));
    applied.put(receipt.id(), new Applied(receipt, List.copyOf(chunks)));
    if (plan == null || !plan.matchesIndex(apply, current)) {
      complete = false;
      uncertain.addAll(chunks);
      unknown.addAll(chunks);
      return;
    }
    var request = plan.request();
    var change = IndexChange.merge(current, receipt, request);
    remember(change, receipt, cells, plan);
    advance(change, receipt.indexAfter().orElseThrow());
  }

  /// Carry the content of a surviving role across a co-owner release.
  private void remember(
      IndexChange change, StoredReceipt receipt, List<Cell> cells, ReceiptPlan plan) {
    var writes = new LinkedHashMap<Position, Content>();
    cells.forEach(cell -> writes.put(cell.at(), cell.write()));
    plan.request().cells().confirms().forEach(confirm -> writes.put(confirm.at(), confirm.from()));
    for (var records : change.chunks().values()) {
      var carried = new LinkedHashMap<Position, Content>();
      for (var record : records) {
        if (record.until() == receipt.number()) {
          carried.put(record.position(), contents.get(record.withUntil(0)));
        }
        if (record.since() == receipt.number()) {
          var content = writes.getOrDefault(record.position(), carried.get(record.position()));
          if (content == null) throw invalid();
          contents.put(record, content);
        }
      }
    }
  }

  /// Unmerge only the records that the checked apply could have changed.
  void undo(StoredReceipt receipt, StoredReceipt.Kind.Rollback undo) {
    var target = applied.remove(undo.rollsBack());
    if (target == null) throw invalid();
    var change = IndexChange.unmerge(current, target.receipt(), receipt, target.chunks());
    advance(change, receipt.indexAfter().orElseThrow());
  }

  /// Each accepted share must be present with the expected content of its source.
  void accept(IndexAcceptance acceptance) {
    var retired = new TreeMap<String, List<IndexRecord>>();
    for (var entry : acceptance.records()) {
      var chunk = Chunk.of(acceptance.dimension(), entry.at());
      if (uncertain.contains(chunk)) continue;
      var record = accepted(entry);
      if (!entry.expected().equals(contents.get(record))) throw invalid();
      retired.computeIfAbsent(chunk.path(), _ -> new ArrayList<>()).add(record);
    }
    advance(IndexChange.accept(current, retired), acceptance.after());
  }

  /// Interpret the acceptance's names through the manifest at that boundary.
  private IndexRecord accepted(IndexAcceptance.Accepted entry) {
    var manifest = current.manifest();
    var role = manifest.roles().get(entry.role());
    var owner = manifest.elements().get(entry.element());
    if (role == null || owner == null) throw invalid();
    var shares =
        entry.coOwners().stream()
            .map(name -> {
              var id = manifest.elements().get(name);
              if (id == null) throw invalid();
              return id;
            })
            .toList();
    return IndexRecord.live(
        entry.at(), role.id(), owner, Long.parseLong(entry.since().substring(2)), shares);
  }

  /// Check the intermediate manifest while every preceding merge is known.
  private void advance(IndexChange change, String after) {
    if (complete && !Fingerprint.of(change.manifest().bytes()).text().equals(after))
      throw invalid();
    var chunks = new TreeMap<>(current.chunks());
    change
        .chunks()
        .forEach((path, records) -> {
          if (records.isEmpty()) chunks.remove(path);
          else chunks.put(path, records);
        });
    current = new IndexView(true, change.manifest(), chunks, List.of());
  }

  /// The current index must agree on every unaffected span.
  boolean complete() {
    if (complete)
      return current.manifest().equals(actual.manifest())
          && current.chunks().equals(actual.chunks());
    var paths = new LinkedHashSet<>(actual.chunks().keySet());
    paths.addAll(current.chunks().keySet());
    for (String path : paths) {
      var chunk = Chunk.parse(path).orElseThrow();
      if (!uncertain.contains(chunk) && !current.records(chunk).equals(actual.records(chunk)))
        return false;
    }
    return true;
  }

  private static IllegalArgumentException invalid() {
    return new IllegalArgumentException("inconsistent ownership evidence");
  }
}
