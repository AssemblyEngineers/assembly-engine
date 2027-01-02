package org.assemblyengine.engine.plan.cells;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.assemblyengine.engine.index.Chunk;
import org.assemblyengine.engine.index.IndexAcceptance;
import org.assemblyengine.engine.receipt.ReceiptIdentity;
import org.assemblyengine.engine.receipt.StoredReceipt;

/// The bodies needed for shared planning and their numerical chunk paths. Paths are a reading
/// boundary only. They must never widen the exact positions used to admit designs.
record HistorySelection(Set<String> ids, Set<String> paths) {
  /// Use the checked inventory, including failed receipts without heads. The caller supplies
  /// additional IDs required by checks that cannot be answered by position, and uses full replay if
  /// the evidence cannot be bounded. Replay follows the original inventory order.
  static HistorySelection select(
      List<HistoryHead> heads,
      List<? extends ReceiptIdentity> receipts,
      List<IndexAcceptance> acceptances,
      Set<Chunk> seeds,
      Set<String> requiredIds) {
    var closure = new Closure();
    for (var head : heads) {
      closure.index(head);
    }
    for (var receipt : receipts) {
      if (receipt.kind() instanceof StoredReceipt.Kind.Rollback inverse) {
        closure.link(receipt.id(), inverse.rollsBack());
      }
      if (receipt.status() instanceof StoredReceipt.Status.Failed
          || receipt.status() instanceof StoredReceipt.Status.FailedUnanswered) {
        closure.include(receipt.id());
      }
    }
    long number = 0;
    for (var acceptance : acceptances) {
      closure.link(IndexAcceptance.id(++number), acceptance.receipt());
    }
    for (var seed : seeds) {
      closure.reach(seed.path());
    }
    requiredIds.forEach(closure::include);
    return closure.finish();
  }

  /// Index the relationships once. Each reached path visits its incident changes once, and each
  /// selected change expands its paths and links once, even across cycles.
  private static final class Closure {
    private final Map<String, HistoryHead> heads = new LinkedHashMap<>();
    private final Map<String, List<String>> byPath = new LinkedHashMap<>();
    private final Map<String, List<String>> links = new LinkedHashMap<>();
    private final Set<String> ids = new LinkedHashSet<>();
    private final Set<String> paths = new LinkedHashSet<>();
    private final ArrayDeque<String> pending = new ArrayDeque<>();

    /// A dependency alone can select a change, even if its changed chunks are all distant.
    void index(HistoryHead head) {
      heads.put(head.id(), head);
      for (var path : head.chunks()) {
        byPath.computeIfAbsent(path, key -> new ArrayList<>()).add(head.id());
      }
      for (var path : head.dependencies()) {
        byPath.computeIfAbsent(path, key -> new ArrayList<>()).add(head.id());
      }
      // An incomplete earlier inverse may affect any request, confirmation or release chunk
      // of its target. Following the link includes all of those even if the spans disappeared.
      if (!head.complete()) include(head.id());
    }

    void link(String from, String to) {
      links.computeIfAbsent(from, key -> new ArrayList<>()).add(to);
      links.computeIfAbsent(to, key -> new ArrayList<>()).add(from);
    }

    void include(String id) {
      if (ids.add(id)) pending.addLast(id);
    }

    void reach(String path) {
      if (paths.add(path)) byPath.getOrDefault(path, List.of()).forEach(this::include);
    }

    /// Expand each queued ID until every newly reached path and link has been followed.
    HistorySelection finish() {
      while (!pending.isEmpty()) {
        var id = pending.removeFirst();
        links.getOrDefault(id, List.of()).forEach(this::include);
        var head = heads.get(id);
        if (head != null) {
          head.chunks().forEach(this::reach);
          head.dependencies().forEach(this::reach);
        }
      }
      return new HistorySelection(
          Collections.unmodifiableSet(ids), Collections.unmodifiableSet(paths));
    }
  }
}
