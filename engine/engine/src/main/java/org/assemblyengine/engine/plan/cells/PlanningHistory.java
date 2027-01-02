package org.assemblyengine.engine.plan.cells;

import java.io.IOException;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.assemblyengine.engine.index.Chunk;
import org.assemblyengine.engine.language.OpenedWorld;
import org.assemblyengine.engine.plan.cells.ClaimEvidence.State;
import org.assemblyengine.engine.reader.Abort;
import org.assemblyengine.engine.receipt.ReceiptStore;
import org.assemblyengine.engine.receipt.StoredReceipt;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.world.Coordinates;
import org.jspecify.annotations.Nullable;

/// One comparison under the world lock and a single HistoryReads.planning scope. Inventory
/// establishes where to look. Only the replayed selection can supply applied evidence.
final class PlanningHistory {
  /// Receipts retain their original order. States cover the acting dimension, while the paths
  /// include every dimension reached by selection.
  record Checked(List<StoredReceipt> receipts, Map<Position, State> states, Set<String> paths) {}

  private final OpenedWorld world;
  private final HistoryInventory.Planning inventory;
  private final ReceiptStore store;
  private final Set<Chunk> seeds = new LinkedHashSet<>();
  private final Set<String> required = new LinkedHashSet<>();
  private @Nullable Checked checked;

  private PlanningHistory(OpenedWorld world, HistoryInventory.Planning inventory) {
    this.world = world;
    this.inventory = inventory;
    store = new ReceiptStore(world);
  }

  /// Failed proposals have no heads. Read their bodies and inverse targets before deciding which
  /// committed predecessors their proposed transitions require.
  static PlanningHistory open(OpenedWorld world) throws IOException {
    var history = new PlanningHistory(world, HistoryInventory.planning(world));
    if (history.inventory.receipts().stream().anyMatch(r -> r.indexAfter().isEmpty())) {
      var failures = history.bodies(Set.of());
      history.seeds.addAll(ClaimHistory.failedChunks(world, history.inventory.index(), failures));
    }
    return history;
  }

  HistoryInventory.Planning inventory() {
    return inventory;
  }

  /// The caller supplies exact positions in the acting dimension, including empty lookups. Growing
  /// the reading boundary never adds positions to the design footprint.
  Checked select(Set<Position> positions) throws IOException {
    var previous = checked;
    boolean expanded = false;
    for (var at : positions) {
      var chunk = Chunk.of(world.dimension(), Coordinates.toSync(at));
      if (previous == null || !previous.paths().contains(chunk.path())) {
        seeds.add(chunk);
        expanded = true;
      }
    }
    if (previous != null && !expanded) return previous;
    return replay();
  }

  /// A check by name or another unbounded key needs every change, even one with empty path lists.
  /// Include every installed chunk so an unexplained companion cannot escape comparison.
  Checked full() throws IOException {
    for (var path : inventory.index().chunks().keySet()) {
      seeds.add(Chunk.parse(path).orElseThrow());
    }
    inventory
        .states()
        .forEach((dimension, cells) ->
            cells.keySet().forEach(at -> seeds.add(Chunk.of(dimension, Coordinates.toSync(at)))));
    // Later positions can extend the paths without dropping distant or pathless changes.
    for (var receipt : inventory.receipts()) required.add(receipt.id());
    return replay();
  }

  /// Publish a new selection only after all its transitions agree with the installed evidence.
  private Checked replay() throws IOException {
    var selection =
        HistorySelection.select(
            inventory.heads(),
            inventory.receipts(),
            inventory.index().acceptances(),
            seeds,
            required);
    // Acceptances participate in closure and replay, but their bodies are already inline.
    var ids = new LinkedHashSet<String>();
    for (var receipt : inventory.receipts()) {
      if (selection.ids().contains(receipt.id())) ids.add(receipt.id());
    }
    var receipts = bodies(ids);
    var states = ClaimHistory.readSelected(world, inventory, receipts, selection);
    var result = new Checked(receipts, Map.copyOf(states), selection.paths());
    checked = result;
    return result;
  }

  /// Preserve the reader's diagnosis when the receipt or its request fails validation.
  private List<StoredReceipt> bodies(Set<String> ids) throws IOException {
    try {
      return store.selected(inventory.receipts(), ids);
    } catch (Abort abort) {
      var refusal = abort.refusal();
      if (refusal.file().isPresent()) {
        throw ClaimHistory.refusal(refusal.file().orElseThrow(), refusal.reason());
      }
      throw ClaimHistory.refusal(store.directory(), refusal.reason());
    }
  }
}
