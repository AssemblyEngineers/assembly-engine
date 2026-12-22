package org.assemblyengine.cli;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Optional;
import org.assemblyengine.authoring.api.Lowered;
import org.assemblyengine.authoring.api.LoweredCell;
import org.assemblyengine.authoring.api.LoweredSlot;
import org.assemblyengine.authoring.api.Lowering;
import org.assemblyengine.authoring.api.LoweringRefused;
import org.assemblyengine.authoring.api.SlotPoint;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.solve.CapturedWorld;
import org.assemblyengine.engine.solve.FormLowering.Result;
import org.assemblyengine.engine.solve.LoweredBlockObservations;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;

/// Answers a solver's lowerings in the authoring API's types, as those of the target's kind.
final class WorkerLowering {
  private final LoweredBlockObservations observations;
  private final String component;
  private final String kind;
  private final Box bounds;

  /// Lowers for one target of a solve.
  ///
  /// @param world the captured inputs, whose registry judges the blocks
  /// @param component the id of the component that registers the target's kind
  /// @param kind the name of the target's kind
  /// @param bounds the site's bounds
  WorkerLowering(CapturedWorld world, String component, String kind, Box bounds) {
    this.observations = new LoweredBlockObservations(world);
    this.component = component;
    this.kind = kind;
    this.bounds = bounds;
  }

  /// Lowers the forms, keeping what they read of the registry.
  Lowering lower(List<Form> forms) {
    return switch (observations.lower(component, kind, bounds, forms)) {
      case Result.Laid laid -> lowered(laid);
      case Result.Refused refused ->
          new LoweringRefused(refused.causes().stream().map(Cause::text).toList());
    };
  }

  /// Records a block that a kit of the solve turns, which its solver may never lower.
  void turned(String block) {
    observations.turned(block);
  }

  /// What the lowerings and the kits read, for the solved context.
  Optional<JsonValue> observation() {
    return observations.observation();
  }

  /// Keeps the engine's order of the cells and slots.
  private static Lowered lowered(Result.Laid laid) {
    var cells = new LinkedHashMap<Position, LoweredCell>();
    laid.cells().forEach((at, cell) -> cells.put(at, new LoweredCell(cell.state(), cell.part())));
    var slots = new LinkedHashMap<Name, LoweredSlot>();
    laid.slots()
        .forEach((name, slot) ->
            slots.put(
                new Name(name),
                new LoweredSlot(
                    slot.outside(),
                    slot.points().stream()
                        .map(point -> new SlotPoint(point.at(), point.facing()))
                        .toList())));
    return new Lowered(cells, slots);
  }
}
