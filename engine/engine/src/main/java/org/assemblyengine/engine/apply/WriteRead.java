package org.assemblyengine.engine.apply;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.plan.core.ContentEquality;
import org.assemblyengine.engine.plan.directory.PlanReading;
import org.assemblyengine.engine.receipt.StoredReceipt;
import org.assemblyengine.engine.sync.Servers;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.sync.protocol.Cell;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Equality;
import org.assemblyengine.sync.protocol.FailureCode;
import org.assemblyengine.sync.protocol.Mask;
import org.assemblyengine.sync.protocol.Place.AtCell;
import org.assemblyengine.sync.protocol.Position;
import org.assemblyengine.sync.protocol.Progress;
import org.assemblyengine.world.Coordinates;
import org.assemblyengine.world.snapshot.SnapshotView;

/// Read only the planned preimages that can change by themselves. The server still checks the
/// submitted expectation twice. A failed transaction can only supply a position, so a diagnostic
/// read describes the world after settlement.
final class WriteRead {
  private static final String UNAVAILABLE = "The current block could not be read.";
  private static final String UNCOVERED =
      UNAVAILABLE + " The snapshot did not contain a readable block at that position.";

  private WriteRead() {}

  /// Only a settled transaction with complete restoration can recommend another apply.
  private enum Stage {
    PREPARATION,
    RESTORED,
    SKIPPED
  }

  /// Return only changed preimages, or refuse before the request is prepared.
  static Outcome<Map<Position, Content>> check(
      PlanReading.Request request, Servers.Server target, Map<String, Mask> masks, String directory)
      throws EngineIoException {
    var cells =
        request.cells().units().stream()
            .flatMap(List::stream)
            .filter(cell -> ContentEquality.canChange(cell.expect()))
            .toList();
    var changes = new LinkedHashMap<Position, Content>();
    var failures = new ArrayList<Finding>();
    var equality = new Equality(masks);
    var place = new Place.WholeFile(directory);
    var unusable =
        RegionReads.read(
            target,
            request.dimension(),
            cells,
            Cell::at,
            (region, view) -> {
              for (var cell : region) {
                var observed = content(view, cell.at());
                if (observed.isPresent()
                    && ContentEquality.gameChange(observed.orElseThrow(), cell.expect())
                        != ContentEquality.GameChange.NONE) {
                  changes.put(cell.at(), observed.orElseThrow());
                } else if (observed.isEmpty()
                    || !ContentEquality.matchesMasks(
                        equality, observed.orElseThrow(), cell.expect())) {
                  var description = observed.map(WriteRead::describe).orElse(UNCOVERED);
                  failures.add(mismatch(place, cell.at(), Stage.PREPARATION, description));
                }
              }
            });
    if (!unusable.isEmpty()) return new Outcome.Refused<>(unusable);
    if (!failures.isEmpty()) return new Outcome.Refused<>(failures);
    return new Outcome.Done<>(Map.copyOf(changes));
  }

  private static Optional<Content> content(SnapshotView view, Position position) {
    var at = Coordinates.fromSync(position);
    return view.knows(new Box(at, at)) ? view.contentAt(at) : Optional.empty();
  }

  /// Preserve the failure and any skipped-cell finding even if the diagnostic read fails.
  static List<Finding> settled(
      Servers.Server target, String dimension, StoredReceipt receipt, List<Finding> findings) {
    if (!(receipt.status() instanceof StoredReceipt.Status.Failed failed)
        || !(failed.result().progress() instanceof Progress.Failed end)
        || end.failure().code() != FailureCode.EXPECTATION_FAILED) {
      return findings;
    }
    var first =
        end.failure().places().stream()
            .filter(AtCell.class::isInstance)
            .map(AtCell.class::cast)
            .map(AtCell::cell)
            .findFirst();
    if (first.isEmpty()) return findings;
    var at = first.orElseThrow();
    var observed = current(target, dimension, at);
    var result = new ArrayList<>(findings);
    var failure = result.getFirst();
    var stage = end.skipped().isEmpty() ? Stage.RESTORED : Stage.SKIPPED;
    result.set(0, mismatch(failure.place(), at, stage, observed));
    return List.copyOf(result);
  }

  /// The failed receipt is durable. An unavailable diagnostic read must preserve that failure.
  private static String current(Servers.Server target, String dimension, Position at) {
    var found = new LinkedHashMap<Position, Content>();
    try {
      var failures =
          RegionReads.read(
              target,
              dimension,
              List.of(at),
              position -> position,
              (_, view) -> content(view, at).ifPresent(value -> found.put(at, value)));
      if (!failures.isEmpty()) {
        return UNAVAILABLE + " " + failures.getFirst().message();
      }
    } catch (EngineIoException unavailable) {
      return UNAVAILABLE + " " + unavailable.getMessage() + ".";
    }
    return Optional.ofNullable(found.get(at)).map(WriteRead::describe).orElse(UNCOVERED);
  }

  /// Name the current block, which may have changed since the mod reported the position.
  private static Finding mismatch(Place place, Position at, Stage stage, String observed) {
    String message =
        stage == Stage.PREPARATION ? "The block changed at " : "The transaction failed at ";
    message += position(at) + ". " + observed;
    if (stage == Stage.RESTORED) message += " Run the same apply again to read the world anew.";
    return new Finding.Plain(Code.APPLY_FAILED, Cause.EXPECTATION_FAILED, place, message);
  }

  /// The first observed mismatch supplements a confirmation or earlier support refusal.
  static String observation(Position at, Content found) {
    return "At " + position(at) + " the block is " + state(found) + ".";
  }

  private static String position(Position at) {
    return "[" + at.x() + ", " + at.y() + ", " + at.z() + "]";
  }

  private static String describe(Content observed) {
    return "The block there now is " + state(observed) + ".";
  }

  /// Resource IDs and property names and values are validated by the snapshot reader. Never include
  /// the block entity payload.
  private static String state(Content content) {
    if (content.properties().isEmpty()) return content.block();
    return content.block()
        + content.properties().entrySet().stream()
            .map(entry -> entry.getKey() + "=" + entry.getValue())
            .collect(Collectors.joining(",", "[", "]"));
  }
}
