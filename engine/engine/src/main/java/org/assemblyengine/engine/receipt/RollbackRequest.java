package org.assemblyengine.engine.receipt;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.sync.protocol.Cell;
import org.assemblyengine.sync.protocol.Mask;
import org.assemblyengine.sync.protocol.Position;
import org.assemblyengine.sync.protocol.TransactionRequest;

/// Builds the request of a rollback receipt from the apply receipt it undoes and the post and
/// corner properties of the site's block pack data: the same dimension, the apply's masks with
/// those properties added where [#masks] says, the units in the order the apply receipt records
/// with each unit's cells in reverse order, without the units a live rollback leaves, and each cell
/// writing what the apply found and expecting what the apply wrote.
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
      Map<String, String> corners,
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
  /// checks against the receipt's fingerprint. `posts` and `corners` give the post property and the
  /// corner property of each block whose family declares one, by block id.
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
        masks(input, units),
        units);
  }

  /// The masks of a rollback that sends these units: the apply's, then the post property of each
  /// block, then the corner property of each block that no cell of the units writes over the same
  /// block ([CornerMasks]). Nothing the apply masked is taken out.
  ///
  /// The rollback clears the cells of a run of walls one after another, and the game settles the
  /// `up` of each neighbor of a cell it clears, so a wall the rollback has not reached yet no
  /// longer holds the `up` the apply expected of it. The apply masks no post, since the plan tells
  /// it, so the rollback names it in its own masks.
  private static Map<String, Mask> masks(Input input, List<List<Cell>> units) {
    Map<String, Mask> applied = input.request().masks();
    Map<String, Mask> posted = withAdded(applied, input.posts());
    Set<String> appliedOver = CornerMasks.overThemselves(input.request().units());
    Set<String> sentOver = CornerMasks.overThemselves(units);

    var corners = new TreeMap<>(input.corners());
    corners.keySet().removeAll(sentOver);
    // A reader takes a second added property only for a block the apply wrote over itself, which
    // is the one way an apply that knew the corner leaves it out of a mask.
    corners
        .keySet()
        .removeIf(block ->
            !appliedOver.contains(block) && !Objects.equals(posted.get(block), applied.get(block)));

    return withAdded(posted, corners);
  }

  /// The masks with the property that `added` gives for a block appended to that block's mask,
  /// unless the mask names it already. A block with no mask of the apply gets none, since the
  /// rollback sends the apply's members and no other.
  static Map<String, Mask> withAdded(Map<String, Mask> masks, Map<String, String> added) {
    var named = new TreeMap<String, Mask>(CodePointOrder.INSTANCE);
    for (Map.Entry<String, Mask> entry : masks.entrySet()) {
      Mask mask = entry.getValue();
      String property = added.get(entry.getKey());
      if (property != null && !mask.properties().contains(property)) {
        var properties = new ArrayList<>(mask.properties());
        properties.add(property);
        mask = new Mask(properties, mask.fields(), mask.transition());
      }

      named.put(entry.getKey(), mask);
    }

    return named;
  }

  /// Whether the masks of a rollback request are those of the request it undoes, each block's mask
  /// either the same or with properties added after its properties: one at most, and a second for a
  /// block in `reopened`, those the apply writes over the same block and the rollback does not. A
  /// receipt keeps no block pack data, so a reader cannot tell which block has a post or a corner,
  /// and this is all it can hold the masks to; the properties themselves are the writer's to keep.
  static boolean follow(
      Map<String, Mask> rollback, Map<String, Mask> applied, Set<String> reopened) {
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
      int added = sent.properties().size() - size;
      int most = reopened.contains(entry.getKey()) ? 2 : 1;
      boolean appended =
          added >= 0
              && added <= most
              && sent.properties().subList(0, size).equals(same.properties());
      boolean rest =
          sent.fields().equals(same.fields()) && sent.transition().equals(same.transition());
      if (!rest || !appended) {
        return false;
      }
    }

    return true;
  }
}
