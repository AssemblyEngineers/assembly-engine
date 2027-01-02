package org.assemblyengine.engine.plan.cells;

import static org.assemblyengine.engine.plan.cells.ClaimHistory.refusal;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.assemblyengine.engine.index.Chunk;
import org.assemblyengine.engine.index.IndexAcceptance;
import org.assemblyengine.engine.index.IndexReader;
import org.assemblyengine.engine.index.IndexView;
import org.assemblyengine.engine.language.OpenedWorld;
import org.assemblyengine.engine.plan.cells.ClaimDesign.Refusal;
import org.assemblyengine.engine.receipt.ReceiptStore;
import org.assemblyengine.engine.receipt.StoredReceipt;
import org.jspecify.annotations.Nullable;

/// Compare the selected bodies to the checked canonical projections before replay can use their
/// paths as a boundary. The inventory has already checked all metadata and manifest bindings.
final class SelectedHistory {
  private SelectedHistory() {}

  /// A failed proposal can depend on a distant predecessor even when no committed change touches
  /// the initial footprint. Include its request, claim rows and dependencies as new seeds.
  static Set<Chunk> failedChunks(OpenedWorld world, IndexView index, List<StoredReceipt> selected)
      throws IOException {
    var codec = new HistoryHeads(world, ClaimHistory.roles(index));
    var directory = new ReceiptStore(world).directory();
    var earlier = new LinkedHashMap<String, StoredReceipt>();
    var chunks = new LinkedHashSet<Chunk>();
    for (var receipt : selected) {
      if (receipt.indexAfter().isEmpty()) {
        var proposal = codec.selected(receipt, transition(receipt, earlier));
        var request = directory + "/" + receipt.id() + "/request.json";
        for (var path : proposal.chunks()) chunks.add(failedChunk(request, path));
        for (var path : proposal.dependencies()) chunks.add(failedChunk(request, path));
      }
      earlier.put(receipt.id(), receipt);
    }
    return chunks;
  }

  /// A protocol dimension can contain an empty segment that the ownership tree cannot represent.
  private static Chunk failedChunk(String request, String path) throws Refusal {
    return Chunk.parse(path)
        .orElseThrow(() -> refusal(request, "invalid ownership chunk path " + path));
  }

  /// Check the closure in both directions. A missing predecessor must not look like an empty cell,
  /// even if the first selected row happens to have a null before state.
  static void verify(
      OpenedWorld world,
      IndexView index,
      List<StoredReceipt> selected,
      List<HistoryHead> heads,
      HistorySelection selection,
      int earlierLimit)
      throws IOException {
    var directory = IndexReader.directory(world) + "/";
    var expected = expected(directory, heads, selection);
    checkSpans(directory, index, selected, selection);
    var remaining = new LinkedHashSet<>(selection.ids());
    var codec = new HistoryHeads(world, ClaimHistory.roles(index));
    var earlier = new LinkedHashMap<String, StoredReceipt>();
    long previous = 0;
    for (var receipt : selected) {
      var id = receipt.id();
      var entry = receipt.claimEntry().orElseThrow(() -> refusal(id, "missing checked receipt"));
      if (!remaining.remove(id)
          || receipt.number() <= previous
          || (receipt.number() <= earlierLimit) != entry.fingerprint().isEmpty()) {
        throw refusal(id, "wrong receipt order or activation boundary");
      }
      previous = receipt.number();
      var projection = codec.selected(receipt, transition(receipt, earlier));
      if (receipt.indexAfter().isPresent()) {
        compare(directory, expected.remove(id), projection);
      }
      if (!selection.paths().containsAll(projection.chunks())
          || !selection.paths().containsAll(projection.dependencies())) {
        throw refusal(id, "missing paths in selected history");
      }
      earlier.put(id, receipt);
    }
    long number = 0;
    for (var acceptance : index.acceptances()) {
      String id = IndexAcceptance.id(++number);
      if (!remaining.remove(id)) continue;
      if (!earlier.containsKey(acceptance.receipt())
          || acceptance.records().stream().anyMatch(r -> !earlier.containsKey(r.since()))) {
        throw refusal(directory + IndexAcceptance.path(number), "missing receipt pointer");
      }
      compare(directory, expected.remove(id), codec.acceptance(number, acceptance));
    }
    if (!remaining.isEmpty() || !expected.isEmpty()) {
      throw refusal(directory + "manifest.json", "missing selected history evidence");
    }
  }

  /// A numerical predecessor can be needed even when the last surviving span starts later. Check
  /// every endpoint before handing the sparse receipt map to the ordinary ownership reader.
  private static void checkSpans(
      String directory, IndexView index, List<StoredReceipt> selected, HistorySelection selection)
      throws Refusal {
    var numbers = new LinkedHashSet<Long>();
    for (var receipt : selected) numbers.add(receipt.number());
    for (var path : selection.paths()) {
      var records = index.chunks().getOrDefault(path, List.of());
      for (var record : records) {
        if (!numbers.contains(record.since())
            || (!record.isLive() && !numbers.contains(record.until()))) {
          throw refusal(directory + path, "missing receipt for span at " + record.position());
        }
      }
    }
  }

  /// Every incomplete head and every change touching a selected path belongs to the replay.
  private static Map<String, HistoryHead> expected(
      String directory, List<HistoryHead> heads, HistorySelection selection) throws Refusal {
    var expected = new LinkedHashMap<String, HistoryHead>();
    for (var head : heads) {
      if (selection.ids().contains(head.id())) {
        expected.put(head.id(), head);
      } else if (!head.complete()
          || head.chunks().stream().anyMatch(selection.paths()::contains)
          || head.dependencies().stream().anyMatch(selection.paths()::contains)) {
        throw refusal(directory + head.path(), "missing change in selected history");
      }
    }
    return expected;
  }

  /// An inverse needs the target's checked request and declarations even when it writes nothing.
  private static HistoryHeads.Transition transition(
      StoredReceipt receipt, Map<String, StoredReceipt> earlier) throws Refusal {
    if (!(receipt.kind() instanceof StoredReceipt.Kind.Rollback inverse)) {
      return HistoryHeads.Transition.APPLY;
    }
    var target = earlier.get(inverse.rollsBack());
    if (target == null) throw refusal(receipt.id(), "missing inverse target");
    return new HistoryHeads.Transition(Optional.of(target), Optional.empty());
  }

  /// Equality of all members implies equality of the canonical bytes checked by the inventory.
  private static void compare(String directory, @Nullable HistoryHead expected, HistoryHead actual)
      throws Refusal {
    if (expected == null || !expected.matchesProjection(actual)) {
      throw refusal(directory + actual.path(), "history head differs from checked evidence");
    }
  }
}
