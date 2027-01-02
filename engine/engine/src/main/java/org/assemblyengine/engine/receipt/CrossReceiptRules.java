package org.assemblyengine.engine.receipt;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.engine.command.RollbackOutcome;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.reader.Refusal;
import org.assemblyengine.sync.protocol.CellSource;
import org.assemblyengine.sync.protocol.Position;

/// The reading side of the rules of a receipt store that relate one receipt to another: a rollback
/// receipt against the apply receipt it names, and the states that follow from the rollbacks. The
/// reader must refuse a store that breaks them; nothing here builds or runs a rollback, which
/// [RollbackRequest] and the rollback pipeline do.
final class CrossReceiptRules {
  private CrossReceiptRules() {}

  /// Gives the cells of the request of a receipt. The rules ask for them only to compare a rollback
  /// receipt's cells with those of the receipt it names, and take them one at a time, so a store
  /// holds no request's cells in memory except the compact index of the named receipt's.
  @FunctionalInterface
  interface Requests {
    /// The cells of the request of the receipt.
    CellSource of(StoredReceipt receipt) throws EngineIoException;
  }

  /// Gives the order in which a rollback of an apply receipt sends the units of its request, which
  /// the rules ask for only to hold a rollback receipt's units to it.
  @FunctionalInterface
  interface Orders {
    /// The `rollback_order` of the receipt, or none when it has none.
    Optional<List<Integer>> of(StoredReceipt receipt) throws EngineIoException;
  }

  /// The first rule the receipts break, or none. The receipts are in the order of their ids.
  static Optional<Refusal> check(List<StoredReceipt> receipts, Requests requests, Orders orders)
      throws EngineIoException {
    var byId = new LinkedHashMap<String, StoredReceipt>();
    for (StoredReceipt receipt : receipts) {
      byId.put(receipt.id(), receipt);
    }

    for (StoredReceipt receipt : receipts) {
      if (receipt.kind() instanceof StoredReceipt.Kind.Rollback rollback) {
        StoredReceipt named = byId.get(rollback.rollsBack());
        Optional<Refusal> broken =
            named == null
                ? broken(
                    receipt,
                    "rolls_back names "
                        + rollback.rollsBack()
                        + ", which is not a receipt of the store")
                : against(receipt, named, requests, orders);
        if (broken.isPresent()) {
          return broken;
        }
      }
    }

    return states(receipts, byId);
  }

  /// A rollback receipt against the receipt of the store it names.
  static Optional<Refusal> against(
      StoredReceipt rollback, StoredReceipt named, Requests requests, Orders orders)
      throws EngineIoException {
    var link = link(rollback, named);
    if (link.isPresent()) return link;
    String rolledBack = named.id() + ", the receipt it rolls back";
    List<RollbackOutcome.LeftCell> left =
        rollback.kind() instanceof StoredReceipt.Kind.Rollback kind ? kind.left() : List.of();
    // A rollback of a receipt that sent no transaction sends none either, and they are in one
    // dimension; with no request on either side there are no cells to compare.
    if (named.request() instanceof StoredReceipt.Request.Unsent unsent) {
      if (!(rollback.request() instanceof StoredReceipt.Request.Unsent other)) {
        return broken(rollback, "sends a transaction, but " + rolledBack + ", sends none");
      }

      if (!unsent.dimension().equals(other.dimension())) {
        return broken(rollback, "dimension is not the dimension of " + rolledBack);
      }

      return left.isEmpty()
          ? Optional.empty()
          : broken(rollback, "left holds a position, but " + rolledBack + ", has no request");
    }
    // The named request goes into the index and is let go before the rollback's is loaded, so
    // the two requests' files are never held together.
    var index =
        new CellIndex(
            named.id(),
            requests.of(named),
            named.request().cellCount(),
            named.sentRequest().runningWater());
    Optional<Refusal> brokenLeft = index.checkLeft(rollback.id(), left);
    if (brokenLeft.isPresent()) {
      return brokenLeft;
    }

    if (rollback.request() instanceof StoredReceipt.Request.Unsent other) {
      return index.checkUnsent(rollback.id(), other.dimension(), left);
    }

    // The units are those of the named request in the order its apply recorded, or in reverse
    // order for a receipt written before the order was recorded.
    List<Integer> order =
        orders.of(named).orElseGet(() -> RollbackRequest.plainReverse(index.unitCount()));
    return index.check(rollback.id(), requests.of(rollback), left, order);
  }

  /// The link can be checked before either request is opened.
  private static Optional<Refusal> link(ReceiptIdentity rollback, ReceiptIdentity named) {
    String names = "rolls_back names " + named.id() + ", which ";
    if (CodePointOrder.INSTANCE.compare(named.id(), rollback.id()) >= 0) {
      return broken(rollback, names + "does not have a lower id");
    }
    if (!(named.kind() instanceof StoredReceipt.Kind.Apply)) {
      return broken(rollback, names + "is not an apply receipt");
    }

    boolean undoable =
        named.status() instanceof StoredReceipt.Status.Done
            || named.status() instanceof StoredReceipt.Status.RolledBack;
    if (!undoable) {
      return broken(rollback, names + "is not done or rolled_back");
    }

    String rolledBack = named.id() + ", the receipt it rolls back";
    if (!rollback.planId().equals(named.planId())) {
      return broken(rollback, "plan_id is not the plan id of " + rolledBack);
    }
    if (rollback.claimEntry().flatMap(StoredReceipt.ClaimEntry::fingerprint).isPresent()
        && !rollback.server().equals(named.server())) {
      return broken(rollback, "server is not the server of " + rolledBack);
    }
    return Optional.empty();
  }

  /// An imported apply keeps its original bytes even after a later world inverse commits.
  static Optional<Refusal> metadata(List<ReceiptMetadata> receipts, long imported) {
    var byId = new LinkedHashMap<String, ReceiptMetadata>();
    for (var receipt : receipts) {
      byId.put(receipt.id(), receipt);
      if (!(receipt.kind() instanceof StoredReceipt.Kind.Rollback inverse)) continue;
      var target = byId.get(inverse.rollsBack());
      if (target == null) return broken(receipt, "missing earlier apply " + inverse.rollsBack());
      var broken = link(receipt, target);
      if (broken.isPresent()) return broken;
      if (!receipt
          .claimEntry()
          .orElseThrow()
          .assembly()
          .equals(target.claimEntry().orElseThrow().assembly()))
        return broken(receipt, "wrong assembly for " + target.id());
      if (target.offlineDimension().isPresent()
          && (!target.offlineDimension().equals(receipt.offlineDimension())
              || !inverse.left().isEmpty()))
        return broken(receipt, "inconsistent offline inverse of " + target.id());
      var counts = checkCounts(receipt, target, inverse.left());
      if (counts.isPresent()) return counts;
      if (receipt.indexAfter().isPresent()
          && !(receipt.status() instanceof StoredReceipt.Status.Done
              && (target.status() instanceof StoredReceipt.Status.RolledBack
                  || (target.number() <= imported && receipt.number() > imported))))
        return broken(receipt, "inconsistent committed inverse of " + target.id());
    }
    return states(receipts, byId);
  }

  /// The answers establish how many cells the inverse must account for. Only the requests can prove
  /// the exact positions and that omitted units are whole.
  private static Optional<Refusal> checkCounts(
      ReceiptMetadata receipt, ReceiptMetadata target, List<RollbackOutcome.LeftCell> left) {
    Position previous = null;
    for (var cell : left) {
      var at = new Position(cell.x(), cell.y(), cell.z());
      if (previous != null && !ReceiptScan.ascends(previous, at))
        return broken(receipt, "left is not in ascending order of y, then z, then x");
      previous = at;
    }
    if (target.request().isEmpty()) return Optional.empty();
    long original = ReceiptFiles.resultOf(target.status()).orElseThrow().cells();
    long remaining = original - left.size();
    if (receipt.request().isEmpty()) {
      return remaining == 0
          ? Optional.empty()
          : broken(receipt, "left does not hold every cell of " + target.id());
    }
    var result = ReceiptFiles.resultOf(receipt.status());
    if (remaining <= 0 || (result.isPresent() && result.orElseThrow().cells() != remaining))
      return broken(receipt, "inverse does not account for every cell of " + target.id());
    return Optional.empty();
  }

  /// A receipt is `rolled_back` only when a done rollback names it, and no two rollbacks that have
  /// not failed name one receipt.
  private static Optional<Refusal> states(
      List<? extends ReceiptIdentity> receipts, Map<String, ? extends ReceiptIdentity> byId) {
    Set<String> undone = new LinkedHashSet<>();
    Map<String, String> named = new LinkedHashMap<>();

    for (var receipt : receipts) {
      if (!(receipt.kind() instanceof StoredReceipt.Kind.Rollback rollback)) {
        continue;
      }

      boolean failed =
          receipt.status() instanceof StoredReceipt.Status.Failed
              || receipt.status() instanceof StoredReceipt.Status.FailedUnanswered;
      String first = failed ? null : named.putIfAbsent(rollback.rollsBack(), receipt.id());
      if (first != null) {
        return broken(
            receipt,
            "rolls_back names "
                + rollback.rollsBack()
                + ", which "
                + first
                + ", a rollback receipt that has not failed, already names");
      }
      if (receipt.status() instanceof StoredReceipt.Status.Done) {
        undone.add(rollback.rollsBack());
      }
    }

    for (var receipt : byId.values()) {
      boolean rolledBack = receipt.status() instanceof StoredReceipt.Status.RolledBack;
      if (rolledBack && !undone.contains(receipt.id())) {
        return broken(receipt, "its status is rolled_back, but no done rollback receipt names it");
      }
    }

    return Optional.empty();
  }

  /// The refusal found at the receipt, whose reason names any other receipt it involves.
  private static Optional<Refusal> broken(ReceiptIdentity at, String reason) {
    return Optional.of(ReceiptReading.disagreement(at.id(), reason));
  }
}
