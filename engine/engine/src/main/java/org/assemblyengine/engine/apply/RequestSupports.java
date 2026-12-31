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
import org.assemblyengine.engine.plan.core.DirectSupport;
import org.assemblyengine.engine.plan.directory.PlanReading;
import org.assemblyengine.engine.registry.Family;
import org.assemblyengine.engine.sync.Servers;
import org.assemblyengine.sync.protocol.Cell;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Equality;
import org.assemblyengine.sync.protocol.Mask;
import org.assemblyengine.sync.protocol.Position;
import org.assemblyengine.world.Coordinates;
import org.assemblyengine.world.physics.Physics;
import org.assemblyengine.world.snapshot.SnapshotView;

/// Support positions outside a selected request's writes. The receipt records all of them for
/// rollback dependency checks. Apply rereads the subset written by earlier stages.
final class RequestSupports {
  private static final Comparator<Position> BOTTOM_UP =
      Comparator.comparingLong(Position::y)
          .thenComparingLong(Position::z)
          .thenComparingLong(Position::x);

  private final Set<String> falling;
  private final String directory;
  private final Map<Position, Content> earlierWrites = new LinkedHashMap<>();

  /// The content an earlier stage wrote at an external support position.
  private record ExpectedSupport(Position at, Content content) {}

  /// The caller has checked a contiguous prefix of matching `done` receipts on the target. Their
  /// matching plan units supply the expected support contents on resume.
  RequestSupports(
      List<Family> families, PlanReading.Accepted plan, OptionalInt start, String directory) {
    this.directory = directory;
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

  /// Combines the selected plan's registry supports with gravity dependencies from the site's block
  /// packs. A falling block adds the cell below it when that cell is outside the request.
  List<Position> external(PlanReading.Request request) {
    List<Position> declared = request.supports();
    if (falling.isEmpty()) {
      return declared;
    }

    var supports = new TreeSet<>(BOTTOM_UP);
    for (List<Cell> unit : request.cells().units()) {
      for (Cell cell : unit) {
        if (falling.contains(cell.write().block())) {
          supports.add(DirectSupport.below(cell.at()));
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

  /// Records a completed stage's writes for later support checks. Each write position occurs in
  /// only one stage.
  void landed(List<List<Cell>> units) {
    for (List<Cell> unit : units) {
      for (Cell cell : unit) {
        earlierWrites.put(cell.at(), cell.write());
      }
    }
  }

  /// Checks that earlier writes still support this request at the time of the read. Apply masks
  /// allow differences in content the game controls.
  List<Finding> checkEarlier(
      Servers.Server server,
      PlanReading.Request request,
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

    var place = new Place.WholeFile(directory);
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
