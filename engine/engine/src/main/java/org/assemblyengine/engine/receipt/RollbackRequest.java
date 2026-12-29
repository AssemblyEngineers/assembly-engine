package org.assemblyengine.engine.receipt;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.sync.protocol.Cell;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Mask;
import org.assemblyengine.sync.protocol.Position;
import org.assemblyengine.sync.protocol.TransactionRequest;
import org.assemblyengine.sync.protocol.TransactionState;

/// Builds the request of a rollback receipt from the apply receipt it undoes and the post and
/// corner properties of the site's block pack data: the same dimension, the apply's masks in the
/// form [#masks] gives the server, the units in the order the apply receipt records with each
/// unit's cells in reverse order, without the units a live rollback leaves, and each cell writing
/// what the apply found and expecting what the apply wrote, or the running water or turned soil
/// read in its place.
final class RollbackRequest {
  private RollbackRequest() {}

  /// The inputs for the request of a rollback receipt.
  ///
  /// @param left the positions of the cells the rollback does not write back, which are whole units
  /// @param expectations running water observed at marked air writes, and soil observed where the
  ///   apply wrote soil that has since turned
  /// @param runningWater whether to name the completed apply at eligible inverse cells
  /// @param order the positions of the units of `request`, counted from 0, in the order the
  ///   rollback sends them: the `rollback_order` of `applied`, or plain reverse order for a receipt
  ///   that has none
  /// @param form the form of mask the server the request goes to reads
  record Input(
      StoredReceipt applied,
      TransactionRequest request,
      String rollbackId,
      long notAfterTick,
      Map<String, String> posts,
      Map<String, String> corners,
      RequestMasks.Form form,
      Set<Position> left,
      Map<Position, Content> expectations,
      boolean runningWater,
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
    Optional<String> original =
        input.runningWater()
            ? Optional.of(TransactionState.idOf(input.request().key()))
            : Optional.empty();
    for (int position : input.order()) {
      List<Cell> unit = input.request().units().get(position);
      if (input.left().contains(unit.getFirst().at())) {
        continue;
      }

      var cells = new ArrayList<Cell>();
      for (Cell cell : unit.reversed()) {
        if (original.isPresent() && Cell.airOrRunningWater(cell.write())) {
          cells.add(new Cell(cell.at(), cell.write(), cell.expect(), original));
        } else {
          cells.add(
              new Cell(
                  cell.at(),
                  input.expectations().getOrDefault(cell.at(), cell.write()),
                  cell.expect()));
        }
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

  /// The masks of a rollback that sends these units, in the form its server takes ([RequestMasks]).
  /// A server that takes `predicted` is given each post and corner property there. For one that
  /// does not, the masks are the apply's with each predicted property put back, then the post
  /// property of each block, then the corner property of each block that no cell of the units
  /// writes over the same block.
  ///
  /// The rollback clears the cells of a run of walls one after another, and the game settles the
  /// `up` of each neighbor of a cell it clears, so a wall the rollback has not reached yet no
  /// longer holds the `up` the apply expected of it. An apply to a server that takes no `predicted`
  /// masks no post, since the plan tells it, so the rollback names it in its own masks.
  private static Map<String, Mask> masks(Input input, List<List<Cell>> units) {
    if (input.form() == RequestMasks.Form.PREDICTING) {
      return RequestMasks.predicting(input.request().masks(), input.corners(), input.posts());
    }

    Set<String> appliedOver = RequestMasks.overThemselves(input.request().units());
    Set<String> sentOver = RequestMasks.overThemselves(units);
    Map<String, Mask> applied = RequestMasks.unpredicted(input.request().masks(), appliedOver);
    Map<String, Mask> posted = withAdded(applied, input.posts());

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
  /// unless the mask names it already, as owned or as predicted. A block with no mask of the apply
  /// gets none, since the rollback sends the apply's members and no other.
  static Map<String, Mask> withAdded(Map<String, Mask> masks, Map<String, String> added) {
    var named = new TreeMap<String, Mask>(CodePointOrder.INSTANCE);
    for (Map.Entry<String, Mask> entry : masks.entrySet()) {
      Mask mask = entry.getValue();
      String property = added.get(entry.getKey());
      if (property != null
          && !mask.properties().contains(property)
          && !mask.predicted().contains(property)) {
        var properties = new ArrayList<>(mask.properties());
        properties.add(property);
        mask = mask.withProperties(properties, mask.predicted());
      }

      named.put(entry.getKey(), mask);
    }

    return named;
  }

  /// Whether the masks of a rollback request can be those of a rollback of the request with the
  /// masks `applied`, which writes the blocks of `appliedOver` over themselves, where `reopened`
  /// holds those of them that the rollback does not. A receipt keeps no block pack data, so a
  /// reader cannot tell which block has a post or a corner, and this is all it can hold the masks
  /// to; the properties themselves are the writer's to keep.
  static boolean follow(
      Map<String, Mask> rollback,
      Map<String, Mask> applied,
      Set<String> appliedOver,
      Set<String> reopened) {
    if (!rollback.keySet().equals(applied.keySet())) {
      return false;
    }

    for (Map.Entry<String, Mask> entry : applied.entrySet()) {
      String block = entry.getKey();
      Mask same = entry.getValue();
      Mask sent = rollback.get(block);
      if (sent == null
          || !sent.fields().equals(same.fields())
          || !sent.transition().equals(same.transition())) {
        return false;
      }

      boolean properties =
          sent.predicted().isEmpty()
              ? appended(
                  sent.properties(),
                  RequestMasks.unpredicted(block, same, appliedOver).properties(),
                  reopened.contains(block) ? 2 : 1)
              : predictedFollows(sent, same);
      if (!properties) {
        return false;
      }
    }

    return true;
  }

  /// Whether a mask that predicts something has the apply's predicted properties with two more at
  /// most, and the apply's other properties without those.
  private static boolean predictedFollows(Mask sent, Mask applied) {
    List<String> owned =
        applied.properties().stream()
            .filter(property -> !sent.predicted().contains(property))
            .toList();

    return appended(sent.predicted(), applied.predicted(), 2) && sent.properties().equals(owned);
  }

  /// Whether `sent` is `first` followed by `most` names at most.
  private static boolean appended(List<String> sent, List<String> first, int most) {
    int added = sent.size() - first.size();

    return added >= 0 && added <= most && sent.subList(0, first.size()).equals(first);
  }
}
