package org.assemblyengine.engine.apply;

import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.assemblyengine.engine.command.RollbackOutcome.Blocker;
import org.assemblyengine.engine.command.RollbackOutcome.Reason;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.index.Chunk;
import org.assemblyengine.engine.index.IndexRecord;
import org.assemblyengine.engine.index.IndexView;
import org.assemblyengine.engine.layout.WorldView;
import org.assemblyengine.engine.receipt.ReceiptStore;
import org.assemblyengine.engine.receipt.StoredReceipt;
import org.assemblyengine.sync.protocol.Position;
import org.jspecify.annotations.Nullable;

/// Collect all surviving dependencies before the first server lookup or receipt allocation.
final class WorldDependents {
  private static final Comparator<Blocker> ORDER =
      Comparator.comparing(Blocker::receiptId)
          .thenComparingLong(Blocker::y)
          .thenComparingLong(Blocker::z)
          .thenComparingLong(Blocker::x)
          .thenComparing(Blocker::reason);

  private final WorldView layout;
  private final Rollbacker.Cells cells;
  private final long target;
  private final StoredReceipt applied;
  private boolean directWrite;
  private boolean laterStageBlocked;
  private final Map<String, Set<Position>> stagePositions = new LinkedHashMap<>();
  private final Set<Position> affected;
  private final Set<Blocker> blockers = new TreeSet<>(ORDER);
  private final Set<String> expandedStages = new LinkedHashSet<>();
  private final Map<String, Set<Position>> retained = new LinkedHashMap<>();
  private final Map<Integer, String> elements = new LinkedHashMap<>();
  private final Map<String, Map<Position, Set<String>>> owners = new LinkedHashMap<>();

  /// The footprint includes adopted and released positions outside the transaction.
  private WorldDependents(WorldView layout, StoredReceipt applied, Rollbacker.Cells cells) {
    this.layout = layout;
    this.cells = cells;
    this.target = applied.number();
    this.applied = applied;
    affected = new LinkedHashSet<>(cells.positions());
  }

  /// Read each later request and its supports at most once. An index refusal cannot hide a
  /// dependency proven by the requests alone.
  static WorldDependents find(
      WorldView layout,
      ReceiptStore store,
      List<StoredReceipt> receipts,
      StoredReceipt applied,
      Rollbacker.Cells cells,
      @Nullable IndexView index)
      throws EngineIoException {
    var evidence = new WorldDependents(layout, applied, cells);
    for (var receipt : receipts) {
      if (receipt.kind() instanceof StoredReceipt.Kind.Rollback rollback
          && receipt.status() instanceof StoredReceipt.Status.Done
          && receipt.indexAfter().isPresent()
          && !rollback.left().isEmpty()) {
        var positions = new LinkedHashSet<Position>();
        for (var left : rollback.left()) positions.add(new Position(left.x(), left.y(), left.z()));
        evidence.retained.put(rollback.rollsBack(), positions);
      }
    }
    if (index != null) evidence.ownership(index, receipts);
    for (StoredReceipt later : receipts) {
      if (evidence.survives(later)) evidence.request(store, later);
    }
    evidence.requireLaterStages(receipts);
    return evidence;
  }

  /// A blocking stage can only be reversed once every surviving higher stage is undone.
  private void requireLaterStages(List<StoredReceipt> receipts) {
    var blockingIds = new LinkedHashSet<String>();
    for (var blocker : blockers) blockingIds.add(blocker.receiptId());
    for (var first : receipts) {
      if (!blockingIds.contains(first.id())) continue;
      for (var next : receipts) {
        if (survives(next) && laterStage(first, next) && expandedStages.add(next.id())) {
          for (var at : stagePositions.getOrDefault(next.id(), Set.of())) {
            add(next, at, Reason.LATER_STAGE);
          }
        }
      }
    }
  }

  /// A later stage can occupy chunks untouched by the receipt being reversed.
  Set<Chunk> blockerChunks() {
    var chunks = new LinkedHashSet<Chunk>();
    for (var blocker : blockers) {
      chunks.add(Chunk.of(cells.dimension(), new Position(blocker.x(), blocker.y(), blocker.z())));
    }
    chunks.removeAll(cells.chunks());
    return chunks;
  }

  /// Attribute blockers after the checked view has been extended to their own chunks.
  void includeOwners(IndexView index, List<StoredReceipt> receipts, Set<Chunk> chunks) {
    for (var chunk : chunks) {
      for (var record : index.records(chunk)) {
        if (record.since() <= target) continue;
        var later = receipts.get(Math.toIntExact(record.since() - 1));
        if (survives(later)) rememberOwners(later, record);
      }
    }
  }

  /// Keep the position and reason order independent of the additional owner evidence.
  List<Blocker> blockers() {
    return blockers.stream().map(this::withOwners).toList();
  }

  /// Use the primary and co-owners of this receipt at this position only.
  private Blocker withOwners(Blocker blocker) {
    var at = new Position(blocker.x(), blocker.y(), blocker.z());
    var names = owners.getOrDefault(blocker.receiptId(), Map.of()).getOrDefault(at, Set.of());
    return new Blocker(
        blocker.receiptId(),
        blocker.assembly(),
        blocker.dimension(),
        blocker.x(),
        blocker.y(),
        blocker.z(),
        blocker.reason(),
        List.copyOf(names),
        blocker.retained());
  }

  /// Preserve the first refusal even when a later receipt supplies additional evidence.
  Reason reason() {
    if (laterStageBlocked) return Reason.LATER_STAGE;
    if (blockers.stream().anyMatch(b -> b.reason() == Reason.CLAIMED)) return Reason.CLAIMED;
    if (directWrite) return Reason.TOUCHED;
    return blockers.stream().anyMatch(b -> b.reason() == Reason.DEPENDENT)
        ? Reason.DEPENDENT
        : Reason.TOUCHED;
  }

  /// Failed and fully undone transactions contribute no surviving dependency.
  private boolean survives(StoredReceipt receipt) {
    return receipt.number() > target
        && receipt.kind() instanceof StoredReceipt.Kind.Apply
        && (receipt.status() instanceof StoredReceipt.Status.Done
            || (receipt.status() instanceof StoredReceipt.Status.RolledBack
                && retained.containsKey(receipt.id())))
        && receipt.indexAfter().isPresent();
  }

  /// Keep the receipt's dimension with its positions, including ownerless writes.
  private void request(ReceiptStore store, StoredReceipt later) throws EngineIoException {
    var writes = new LinkedHashSet<Position>();
    boolean stage = laterStage(applied, later);
    var walked =
        store.walk(
            later,
            cell -> {
              if (retained.containsKey(later.id()) && !retained.get(later.id()).contains(cell.at()))
                return;
              if (later.kind() instanceof StoredReceipt.Kind.Apply kind
                  && kind.stage().isPresent()) {
                stagePositions
                    .computeIfAbsent(later.id(), _ -> new LinkedHashSet<>())
                    .add(cell.at());
              }
              if (stage || affected.contains(cell.at())) writes.add(cell.at());
            });
    if (!cells.dimension().equals(walked.dimension())) return;
    if (stage) expandedStages.add(later.id());
    for (var at : writes) {
      if (stage) {
        laterStageBlocked = true;
        add(later, at, Reason.LATER_STAGE);
      }
      if (affected.contains(at)) {
        directWrite |= cells.positions().contains(at);
        add(later, at, Reason.TOUCHED);
      }
    }
    store.supports(
        later,
        at -> {
          if (affected.contains(at)) add(later, at, Reason.DEPENDENT);
        });
  }

  /// Stage order is local to a plan and target server.
  private static boolean laterStage(StoredReceipt earlier, StoredReceipt later) {
    return earlier.planId().equals(later.planId())
        && earlier.server().equals(later.server())
        && earlier.kind() instanceof StoredReceipt.Kind.Apply first
        && later.kind() instanceof StoredReceipt.Kind.Apply next
        && first.stage().isPresent()
        && next.stage().isPresent()
        && next.stage().getAsInt() > first.stage().getAsInt();
  }

  /// The receipt's request omits confirmations and releases, so consult the checked index too.
  private void ownership(IndexView index, List<StoredReceipt> receipts) {
    index.manifest().elements().forEach((name, id) -> elements.put(id, name));
    for (var chunk : cells.chunks()) {
      for (var record : index.records(chunk)) {
        if (record.since() == target || record.until() == target) affected.add(record.position());
        if (record.since() > target) {
          var later = receipts.get(Math.toIntExact(record.since() - 1));
          if (survives(later)) rememberOwners(later, record);
        }
      }
    }
    Set<Integer> scoped = index.scopedRoles();
    for (var chunk : cells.chunks()) {
      for (var record : index.records(chunk)) {
        if (affected.contains(record.position())) checkRecord(record, receipts, scoped);
      }
    }
  }

  /// A surviving write or retirement can prevent restoration of the preceding record.
  private void checkRecord(IndexRecord record, List<StoredReceipt> receipts, Set<Integer> scoped) {
    Position at = record.position();
    if (record.since() > target) {
      var later = receipts.get(Math.toIntExact(record.since() - 1));
      if (survives(later)) {
        boolean claimed =
            record.isLive() && scoped.contains(record.role()) && cells.positions().contains(at);
        add(later, at, claimed ? Reason.CLAIMED : Reason.TOUCHED);
      }
    }
    if (record.until() > target) {
      var later = receipts.get(Math.toIntExact(record.until() - 1));
      if (survives(later)) add(later, at, Reason.TOUCHED);
    }
  }

  /// Keep each record's primary name before the names of its co-owners.
  private void rememberOwners(StoredReceipt later, IndexRecord record) {
    var names =
        owners
            .computeIfAbsent(later.id(), _ -> new LinkedHashMap<>())
            .computeIfAbsent(record.position(), _ -> new LinkedHashSet<>());
    names.add(elements.get(record.element()));
    for (int id : record.coOwners()) names.add(elements.get(id));
  }

  /// A scoped claim is the more specific explanation for a touch by the same receipt.
  private void add(StoredReceipt later, Position at, Reason reason) {
    var blocker =
        new Blocker(
            later.id(),
            layout.assembly(),
            cells.dimension(),
            at.x(),
            at.y(),
            at.z(),
            reason,
            List.of(),
            retained.containsKey(later.id()));
    if (reason == Reason.TOUCHED
        && blockers.contains(
            new Blocker(
                later.id(),
                layout.assembly(),
                cells.dimension(),
                at.x(),
                at.y(),
                at.z(),
                Reason.CLAIMED))) return;
    if (reason == Reason.CLAIMED)
      blockers.remove(
          new Blocker(
              later.id(),
              layout.assembly(),
              cells.dimension(),
              at.x(),
              at.y(),
              at.z(),
              Reason.TOUCHED));
    blockers.add(blocker);
  }
}
