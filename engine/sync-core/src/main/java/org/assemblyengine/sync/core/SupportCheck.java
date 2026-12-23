package org.assemblyengine.sync.core;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import org.assemblyengine.sync.core.game.GameAccess;
import org.assemblyengine.sync.protocol.Cell;
import org.assemblyengine.sync.protocol.ChunkPos;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Equality;
import org.assemblyengine.sync.protocol.Failure;
import org.assemblyengine.sync.protocol.FailureCode;
import org.assemblyengine.sync.protocol.Info;
import org.assemblyengine.sync.protocol.Place;
import org.assemblyengine.sync.protocol.Position;
import org.assemblyengine.sync.protocol.TransactionRequest;
import org.jspecify.annotations.Nullable;

/// Finds the blocks beside, above or below a changed cell that would lose their support, over the
/// units of one transaction before the first write.
///
/// A neighbor is a cell next to a changed cell that the request does not name. A cell the request
/// names is the plan's to change, so it is never a neighbor, the other half of a unit among them.
/// Which neighbors lose their support is the game's own rule, so no extension code runs. The check
/// keeps the first 64 such neighbors by y, then z, then x, and how many it found in all, for the
/// failure that lists them.
///
/// Every method runs on the game's server thread.
final class SupportCheck {
  private static final int MAX_PLACES = 64;

  private final GameAccess game;
  private final TransactionRequest request;
  private final Equality equality;
  // The cells the request names, until the check is over.
  private Set<Position> requested;
  // The request's dimension, read when the check first needs its height.
  private Info.@Nullable Dimension dimension;
  private final TreeSet<Position> unkept = new TreeSet<>(Restorer.BY_Y_THEN_Z_THEN_X);
  private int unkeptCount;

  /// A neighbor of a changed cell, beside it, above it or below it.
  ///
  /// @param neighbor the neighbor
  /// @param cell the changed cell it is next to
  /// @param after what the cell is to hold once its unit is written, with what it keeps of itself
  /// @param clearedFirst whether the cell holds `minecraft:air` first
  record Neighbor(Position neighbor, Position cell, Content after, boolean clearedFirst) {}

  /// Prepares the check of the units of a request.
  ///
  /// @param requested the cells the request names
  SupportCheck(
      GameAccess game, TransactionRequest request, Equality equality, Set<Position> requested) {
    this.game = game;
    this.request = request;
    this.equality = equality;
    this.requested = requested;
  }

  /// The neighbors of a unit's changed cells that the request does not name, each with its cell, in
  /// the unit's order.
  ///
  /// @param current what each cell of the unit holds now, in the unit's order
  List<Neighbor> neighborsOf(List<Cell> unit, List<Content> current) {
    var found = new ArrayList<Neighbor>();
    for (int i = 0; i < unit.size(); i++) {
      Cell cell = unit.get(i);
      Content now = current.get(i);
      if (!equality.needsWrite(now, cell.write())) {
        continue;
      }
      Content after = equality.carriedForward(now, cell.write());
      boolean clearedFirst =
          unit.size() > 1 && new CellChange(cell.at(), now, after).leavesItsBlock();
      for (Position neighbor : around(cell.at())) {
        if (!requested.contains(neighbor)) {
          found.add(new Neighbor(neighbor, cell.at(), after, clearedFirst));
        }
      }
    }
    return found;
  }

  /// The cells next to a cell: in x and in z, at its y, within the range of a chunk coordinate, and
  /// below and above it, within the dimension's height.
  private List<Position> around(Position at) {
    var cells = new ArrayList<Position>();
    for (Position cell :
        List.of(
            new Position(at.x() - 1, at.y(), at.z()),
            new Position(at.x() + 1, at.y(), at.z()),
            new Position(at.x(), at.y(), at.z() - 1),
            new Position(at.x(), at.y(), at.z() + 1))) {
      if (Chunks.isInRange(cell.x()) && Chunks.isInRange(cell.z())) {
        cells.add(cell);
      }
    }
    Info.Dimension height = dimension();
    for (long y : new long[] {at.y() - 1, at.y() + 1}) {
      if (y >= height.minY() && y < height.minY() + height.height()) {
        cells.add(new Position(at.x(), y, at.z()));
      }
    }
    return cells;
  }

  /// The request's dimension, whose height bounds the cells above and below a cell. The request
  /// passed validation, so the dimension is listed.
  private Info.Dimension dimension() {
    if (dimension == null) {
      dimension =
          game.dimensions().stream()
              .filter(each -> each.id().equals(request.dimension()))
              .findFirst()
              .orElseThrow(
                  () -> new IllegalStateException("unlisted dimension " + request.dimension()));
    }
    return dimension;
  }

  /// The chunks of the neighbors that lie outside the unit's own chunks, ascending by cz and then
  /// by cx. A neighbor above or below a cell lies in the cell's own chunk, which is retained
  /// already, so only a neighbor beside a cell can lie beyond.
  Set<ChunkPos> chunksBeyond(List<Neighbor> found, Set<ChunkPos> unitChunks) {
    var beyond = new LinkedHashSet<ChunkPos>();
    for (Neighbor next : found) {
      ChunkPos chunk = Chunks.of(next.neighbor());
      if (!unitChunks.contains(chunk)) {
        beyond.add(chunk);
      }
    }
    var ordered = new ArrayList<>(beyond);
    ordered.sort(Chunks.BY_Z_THEN_X);
    return new LinkedHashSet<>(ordered);
  }

  /// Notes each neighbor that would lose its support. The chunks of the neighbor and of its cell
  /// MUST be retained.
  void note(List<Neighbor> found) {
    for (Neighbor next : found) {
      if (losesSupport(next)) {
        unkeptCount++;
        unkept.add(next.neighbor());
        if (unkept.size() > MAX_PLACES) {
          unkept.pollLast();
        }
      }
    }
  }

  /// Whether a neighbor depends on its changed cell and the cell does not keep it: not with the air
  /// the cell holds first, when it does, or not with what it holds once written.
  private boolean losesSupport(Neighbor next) {
    return (next.clearedFirst()
            && game.losesSupport(request.dimension(), next.neighbor(), next.cell(), CellChange.AIR))
        || game.losesSupport(request.dimension(), next.neighbor(), next.cell(), next.after());
  }

  /// Ends the check once every unit was checked, letting go of the cells the request names.
  void end() {
    requested = Set.of();
  }

  /// The failure that lists the neighbors that would lose their support, or empty when none would.
  Optional<Failure> failure() {
    if (unkeptCount == 0) {
      return Optional.empty();
    }
    var places = new ArrayList<Place>();
    for (Position neighbor : unkept) {
      places.add(new Place.AtCell(neighbor));
    }
    return Optional.of(
        new Failure(
            FailureCode.SUPPORT_REMOVED,
            "A block beside, above or below a cell the transaction changes would lose its support.",
            places,
            unkeptCount - places.size()));
  }
}
