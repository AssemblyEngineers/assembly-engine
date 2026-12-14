package org.assemblyengine.engine.receipt;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.sync.protocol.Cell;
import org.assemblyengine.sync.protocol.Mask;
import org.assemblyengine.sync.protocol.Position;
import org.assemblyengine.sync.protocol.TransactionRequest;

/// Builds the request of a rollback receipt from the apply receipt it undoes and the post
/// properties of the site's block pack data: the same dimension, the apply's masks with each post
/// property added, the units in the order the apply receipt records with each unit's cells in
/// reverse order, without the units a live rollback leaves, and each cell writing what the apply
/// found and expecting what the apply wrote.
final class RollbackRequest {
  private RollbackRequest() {}

  /// The inputs for the request of a rollback receipt.
  ///
  /// @param left the positions of the cells the rollback does not write back, which are whole units
  /// @param order the positions of the units of `request`, counted from 0, in the order the
  ///   rollback sends them: the `rollback_order` of `applied`, or plain reverse order for a receipt
  ///   that has none
  record Input(
      StoredReceipt applied,
      TransactionRequest request,
      String rollbackId,
      long notAfterTick,
      Map<String, String> posts,
      Set<Position> left,
      List<Integer> order) {}

  /// The positions of `units` units in reverse order, the order a rollback sends the units of an
  /// apply receipt that records none.
  static List<Integer> plainReverse(int units) {
    var order = new ArrayList<Integer>(units);
    for (int position = units - 1; position >= 0; position--) {
      order.add(position);
    }

    return order;
  }

  /// The request that the rollback receipt with the id `rollbackId` sends to undo `applied`, which
  /// expires after `notAfterTick`. `request` is the request of `applied`, which the store loads and
  /// checks against the receipt's fingerprint. `posts` gives the post property of each block whose
  /// family declares a post, by block id.
  ///
  /// The rollback clears the cells of a run of walls one after another, and the game settles the
  /// `up` of each neighbor of a cell it clears, so a wall the rollback has not reached yet no
  /// longer holds the `up` the apply expected of it. The apply masks no post, since the plan tells
  /// it, so the rollback names it in its own masks.
  static TransactionRequest of(Input input) {
    var units = new ArrayList<List<Cell>>();
    for (int position : input.order()) {
      List<Cell> unit = input.request().units().get(position);
      if (input.left().contains(unit.getFirst().at())) {
        continue;
      }

      var cells = new ArrayList<Cell>();
      for (Cell cell : unit.reversed()) {
        cells.add(new Cell(cell.at(), cell.write(), cell.expect()));
      }

      units.add(cells);
    }

    return new TransactionRequest(
        input.applied().planId() + ":" + input.rollbackId(),
        input.request().dimension(),
        input.notAfterTick(),
        withPosts(input.request().masks(), input.posts()),
        units);
  }

  /// The masks with the post property of each block that has one added to its mask's properties
  /// after those it has, unless the mask names it already. A block with no mask of the apply gets
  /// none, since the rollback sends the apply's members and no other.
  static Map<String, Mask> withPosts(Map<String, Mask> masks, Map<String, String> posts) {
    var named = new TreeMap<String, Mask>(CodePointOrder.INSTANCE);
    for (Map.Entry<String, Mask> entry : masks.entrySet()) {
      Mask mask = entry.getValue();
      String post = posts.get(entry.getKey());
      if (post != null && !mask.properties().contains(post)) {
        var properties = new ArrayList<>(mask.properties());
        properties.add(post);
        mask = new Mask(properties, mask.fields(), mask.transition());
      }

      named.put(entry.getKey(), mask);
    }

    return named;
  }

  /// Whether the masks of a rollback request are those of the request it undoes, each block's mask
  /// either the same or with exactly one property added after its properties. A receipt keeps no
  /// block pack data, so a reader cannot tell which block has a post, and this is all it can hold
  /// the masks to; the post itself is the writer's to keep.
  static boolean follow(Map<String, Mask> rollback, Map<String, Mask> applied) {
    if (!rollback.keySet().equals(applied.keySet())) {
      return false;
    }

    for (Map.Entry<String, Mask> entry : applied.entrySet()) {
      Mask same = entry.getValue();
      Mask sent = rollback.get(entry.getKey());
      if (sent == null) {
        return false;
      }

      int size = same.properties().size();
      boolean added =
          sent.properties().size() == size + 1
              && sent.properties().subList(0, size).equals(same.properties());
      boolean rest =
          sent.fields().equals(same.fields()) && sent.transition().equals(same.transition());
      if (!rest || !(added || sent.properties().equals(same.properties()))) {
        return false;
      }
    }

    return true;
  }
}
