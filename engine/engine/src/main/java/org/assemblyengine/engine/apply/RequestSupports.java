package org.assemblyengine.engine.apply;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.OptionalInt;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.plan.core.ContentEquality;
import org.assemblyengine.engine.plan.directory.PlanPaths;
import org.assemblyengine.engine.plan.directory.PlanReading;
import org.assemblyengine.engine.registry.Family;
import org.assemblyengine.engine.store.Servers;
import org.assemblyengine.sync.protocol.Cell;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Equality;
import org.assemblyengine.sync.protocol.Mask;
import org.assemblyengine.sync.protocol.Position;
import org.assemblyengine.world.Coordinates;
import org.assemblyengine.world.physics.Physics;
import org.assemblyengine.world.snapshot.SnapshotView;

/// The supports of each apply request. A later rollback uses all the external support positions,
/// while a stage can check the live contents of the ones already written by this plan.
final class RequestSupports {
  private static final Comparator<Position> BOTTOM_UP =
      Comparator.comparingLong(Position::y)
          .thenComparingLong(Position::z)
          .thenComparingLong(Position::x);

  private final Set<String> falling;
  private final Map<Position, Content> earlierWrites = new LinkedHashMap<>();

  /// The content an earlier stage wrote at an external support position.
  private record ExpectedSupport(Position at, Content content) {}

  /// Earlier stages have a contiguous prefix of matching, done receipts at this point. The verified
  /// plan's writes therefore give the expected contents without rereading the receipts.
  RequestSupports(List<Family> families, PlanReading.Accepted plan, OptionalInt start) {
    falling =
        families.stream()
            .filter(family ->
                family
                    .physics()
                    .filter(physics -> physics.role() == Physics.Role.FALLS)
                    .isPresent())
            .map(Family::block)
            .collect(Collectors.toCollection(LinkedHashSet::new));
    for (int stage = 0; stage < start.orElse(0); stage++) {
      landed(plan.stageUnits(stage));
    }
  }

  /// The plan supplies registry-trait supports. Gravity is declared independently by the site's
  /// verified block packs, so a falling block also depends on the position immediately below it.
  List<Position> external(PlanReading.Accepted request) {
    List<Position> declared = request.supports().whole();
    if (falling.isEmpty()) {
      return declared;
    }

    var supports = new TreeSet<>(BOTTOM_UP);
    for (List<Cell> unit : request.cells().units()) {
      for (Cell cell : unit) {
        if (falling.contains(cell.write().block())) {
          Position at = cell.at();
          supports.add(new Position(at.x(), at.y() - 1, at.z()));
        }
      }
    }
    if (supports.isEmpty()) {
      return declared;
    }

    request.cells().units().forEach(unit -> unit.forEach(cell -> supports.remove(cell.at())));
    supports.addAll(declared);
    return List.copyOf(supports);
  }

  /// Remembers the writes of a stage whose receipt is done. Each write position belongs to one
  /// stage, so another stage cannot replace its expected content.
  void landed(List<List<Cell>> units) {
    for (List<Cell> unit : units) {
      for (Cell cell : unit) {
        earlierWrites.put(cell.at(), cell.write());
      }
    }
  }

  /// A receipt proves what an earlier stage sent. The snapshot checks that the selected supports
  /// still match those writes under the apply masks at the time of the read.
  List<Finding> checkEarlier(
      Servers.Server server,
      PlanReading.Accepted request,
      List<Position> external,
      Map<String, Mask> masks)
      throws EngineIoException {
    if (earlierWrites.isEmpty() || external.isEmpty()) {
      return List.of();
    }

    var wanted = new ArrayList<ExpectedSupport>();
    for (Position at : external) {
      Content expected = earlierWrites.get(at);
      if (expected != null) {
        wanted.add(new ExpectedSupport(at, expected));
      }
    }
    if (wanted.isEmpty()) {
      return List.of();
    }

    var equality = new Equality(masks);
    var causes = EnumSet.noneOf(Cause.class);
    List<Finding> unusable =
        RegionReads.read(
            server,
            request.dimension(),
            wanted,
            ExpectedSupport::at,
            (supports, view) -> compare(supports, view, equality, causes));
    if (!unusable.isEmpty()) {
      return unusable;
    }

    var place = new Place.WholeFile(PlanPaths.directory(request.planId()));
    return causes.stream()
        .<Finding>map(cause -> new Finding.Named(Code.PLAN_APPLY, cause, place, request.planId()))
        .toList();
  }

  /// An unreadable position supplies no evidence that the support still holds what was written.
  private static void compare(
      List<ExpectedSupport> supports, SnapshotView view, Equality equality, EnumSet<Cause> causes) {
    for (ExpectedSupport support : supports) {
      var held = view.read(Coordinates.fromSync(support.at()));
      if (held.isEmpty()) {
        causes.add(Cause.STAGE_SUPPORT_UNKNOWN);
      } else if (!ContentEquality.equal(equality, held.get(), support.content())) {
        causes.add(Cause.STAGE_SUPPORT_CHANGED);
      }
    }
  }
}
