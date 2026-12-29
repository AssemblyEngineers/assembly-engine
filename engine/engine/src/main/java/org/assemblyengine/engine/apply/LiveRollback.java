package org.assemblyengine.engine.apply;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.assemblyengine.engine.command.RollbackOutcome;
import org.assemblyengine.engine.command.RollbackOutcome.LeftCause;
import org.assemblyengine.engine.command.RollbackOutcome.LeftCell;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.plan.compose.PlanCell.Air;
import org.assemblyengine.engine.plan.core.ContentEquality;
import org.assemblyengine.engine.receipt.StoredReceipt;
import org.assemblyengine.engine.receipt.WaterWrites;
import org.assemblyengine.engine.sync.Servers;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.sync.protocol.Cell;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Equality;
import org.assemblyengine.sync.protocol.Mask;
import org.assemblyengine.sync.protocol.Position;
import org.assemblyengine.sync.protocol.TransactionRequest;
import org.assemblyengine.world.Coordinates;
import org.assemblyengine.world.snapshot.SnapshotView;

/// Decides which cells a rollback on a live server leaves as they are. People use a live world, so
/// a cell may no longer hold what the apply wrote, and the mod would fail the whole transaction for
/// it. This reads the cells of the apply's request first, so that the rollback sends only those
/// that still hold it. A unit is left whole, since its cells change together in one tick. Water
/// that ran into a marked air write and soil that turned into another still hold it, and are
/// expected as read; a sandbox reads only the cells where that can happen.
final class LiveRollback {
  private static final Comparator<LeftCell> ORDER =
      Comparator.comparingLong(LeftCell::y)
          .thenComparingLong(LeftCell::z)
          .thenComparingLong(LeftCell::x);

  private LiveRollback() {}

  /// The two possible selections from one read. The server's info comes after the read so its tick
  /// can set the expiry. Only a proven inverse can send the additional units.
  ///
  /// @param soilTurned whether a cell the exact selection sends holds turned soil, which a proven
  ///   inverse can't expect
  record Readback(
      List<LeftCell> left,
      Map<Position, Content> expectations,
      List<LeftCell> withWater,
      boolean soilTurned) {
    /// Selects whole units and keeps the earlier apply's exact writes on a proven inverse.
    Readback select(RollbackWater water) {
      return water == RollbackWater.AVAILABLE
          ? new Readback(withWater, Map.of(), withWater, false)
          : this;
    }
  }

  /// What the reads found: the cells that hold other content than the apply wrote, those whose soil
  /// turned, and whether a cell has no content the server can vouch for.
  private static final class Reads {
    private final Set<Position> changed = new LinkedHashSet<>();
    private final Set<Position> waterChanges = new LinkedHashSet<>();
    private final Set<Position> turned = new LinkedHashSet<>();
    private final Map<Position, Content> expectations = new LinkedHashMap<>();
    private boolean unknown;
  }

  /// The cells to leave, or the findings that refuse the rollback: those of an answer that cannot
  /// be used, or the refusal of a cell the server gives no content, which is never read as air.
  ///
  /// @param applied the apply receipt the rollback names
  /// @param request that receipt's request
  /// @param masks the masks the rollback's request sends
  /// @param places the cells the mod named in a `support_removed` failure of this run
  static Outcome<Readback> left(
      Servers.Server target,
      StoredReceipt applied,
      TransactionRequest request,
      Map<String, Mask> masks,
      Set<Position> places)
      throws EngineIoException {
    return read(
            target,
            applied,
            request,
            masks,
            cells(request),
            marked(request, applied.sentRequest().runningWater()))
        .map(reads -> {
          var left = leftUnits(request, reads.changed, places);
          boolean soilTurned = sends(left, reads.turned);
          admitWater(request, reads);
          var withWater =
              reads.waterChanges.isEmpty() ? left : leftUnits(request, reads.changed, places);
          return new Readback(left, reads.expectations, withWater, soilTurned);
        });
  }

  /// A sandbox needs only the marked cells and those the apply wrote soil in. Other cells keep the
  /// original expectation, and the server still checks the entire request.
  static Outcome<Readback> sandbox(
      Servers.Server target, StoredReceipt applied, TransactionRequest request)
      throws EngineIoException {
    var marked = marked(request, applied.sentRequest().runningWater());
    var selected =
        cells(request).stream()
            .filter(
                cell -> marked.contains(cell.at()) || ContentEquality.isTurningSoil(cell.write()))
            .toList();
    return read(target, applied, request, request.masks(), selected, marked)
        .map(reads ->
            new Readback(List.of(), reads.expectations, List.of(), !reads.turned.isEmpty()));
  }

  /// A proven inverse admits water wherever the apply wrote air or water. A unit that holds turned
  /// soil can't go with it, so water in such a unit stays a difference.
  private static void admitWater(TransactionRequest request, Reads reads) {
    for (List<Cell> unit : request.units()) {
      if (unit.stream().noneMatch(cell -> reads.turned.contains(cell.at()))) {
        for (Cell cell : unit) {
          if (reads.waterChanges.contains(cell.at())) {
            reads.changed.remove(cell.at());
          }
        }
      }
    }
  }

  /// Whether one of the positions is of a cell that is not left.
  private static boolean sends(List<LeftCell> left, Set<Position> positions) {
    var unsent = new LinkedHashSet<>(positions);
    for (LeftCell cell : left) {
      unsent.remove(new Position(cell.x(), cell.y(), cell.z()));
    }
    return !unsent.isEmpty();
  }

  /// Both paths use the same reading for comparison and for the expectation sent to the server.
  private static Outcome<Reads> read(
      Servers.Server target,
      StoredReceipt applied,
      TransactionRequest request,
      Map<String, Mask> masks,
      List<Cell> cells,
      Set<Position> marked)
      throws EngineIoException {
    var equality = new Equality(masks);
    var reads = new Reads();
    List<Finding> unusable =
        RegionReads.read(
            target,
            request.dimension(),
            cells,
            Cell::at,
            (region, answer) -> compare(region, answer, equality, reads, marked));

    if (!unusable.isEmpty()) {
      return new Outcome.Refused<>(unusable);
    }
    if (reads.unknown) {
      var declined =
          new RollbackOutcome.Declined(applied.id(), RollbackOutcome.Reason.UNKNOWN_CONTENT);
      return new Outcome.Refused<>(declined.findings());
    }

    return new Outcome.Done<>(reads);
  }

  /// Region reads reorder the cells, so bind receipt ordinals to positions before grouping.
  private static Set<Position> marked(TransactionRequest request, WaterWrites writes) {
    if (writes.isEmpty()) return Set.of();
    var marked = new LinkedHashSet<Position>();
    int ordinal = 0;
    for (List<Cell> unit : request.units()) {
      for (Cell cell : unit) {
        if (writes.contains(ordinal++)) marked.add(cell.at());
      }
    }
    return marked;
  }

  /// Whether a place is beside, above or below a cell the request sends once the cells left are out
  /// of it.
  static boolean nameSentCell(
      TransactionRequest request, List<LeftCell> left, Set<Position> places) {
    var leftPositions = new LinkedHashSet<Position>();
    for (LeftCell cell : left) {
      leftPositions.add(new Position(cell.x(), cell.y(), cell.z()));
    }

    for (Cell cell : cells(request)) {
      if (!leftPositions.contains(cell.at()) && byPlace(cell.at(), places)) {
        return true;
      }
    }

    return false;
  }

  /// The cells of the request, in its order.
  private static List<Cell> cells(TransactionRequest request) {
    return request.units().stream().flatMap(List::stream).toList();
  }

  /// Marks each cell whose content in the answer is not equal to its `write` under the masks, and
  /// whether the answer gives one no content.
  private static void compare(
      List<Cell> cells, SnapshotView view, Equality equality, Reads reads, Set<Position> marked) {
    for (Cell cell : cells) {
      var at = Coordinates.fromSync(cell.at());
      Optional<Content> held = view.knows(new Box(at, at)) ? view.contentAt(at) : Optional.empty();
      if (held.isEmpty()) {
        reads.unknown = true;
      } else {
        Air air = marked.contains(cell.at()) ? Air.RUNNING_WATER : Air.EXACT;
        if (ContentEquality.holds(equality, held.get(), cell.write(), air)) {
          if (air == Air.RUNNING_WATER && ContentEquality.admitsWater(held.get(), cell.write())) {
            reads.expectations.put(cell.at(), held.get());
          }
        } else if (ContentEquality.admitsTurnedSoil(held.get(), cell.write())) {
          reads.turned.add(cell.at());
          reads.expectations.put(cell.at(), held.get());
        } else {
          reads.changed.add(cell.at());
          if (Cell.airOrRunningWater(cell.write()) && Cell.airOrRunningWater(held.get())) {
            reads.waterChanges.add(cell.at());
          }
        }
      }
    }
  }

  /// Each cell of the units that hold a changed cell or a cell by a place, with its cause, in
  /// ascending order of y, then z, then x.
  private static List<LeftCell> leftUnits(
      TransactionRequest request, Set<Position> changed, Set<Position> places) {
    var left = new ArrayList<LeftCell>();
    for (List<Cell> unit : request.units()) {
      boolean leave =
          unit.stream().anyMatch(c -> changed.contains(c.at()) || byPlace(c.at(), places));
      if (leave) {
        for (Cell cell : unit) {
          Position at = cell.at();
          left.add(new LeftCell(at.x(), at.y(), at.z(), cause(at, changed, places)));
        }
      }
    }

    left.sort(ORDER);
    return left;
  }

  /// Why a cell of a left unit stayed.
  private static LeftCause cause(Position at, Set<Position> changed, Set<Position> places) {
    if (changed.contains(at)) {
      return LeftCause.CHANGED;
    }

    return byPlace(at, places) ? LeftCause.SUPPORT : LeftCause.UNIT;
  }

  /// Whether the cell is beside, above or below one of the places.
  private static boolean byPlace(Position at, Set<Position> places) {
    for (Position place : places) {
      long distance =
          Math.abs(at.x() - place.x())
              + Math.abs(at.y() - place.y())
              + Math.abs(at.z() - place.z());
      if (distance == 1) {
        return true;
      }
    }

    return false;
  }
}
