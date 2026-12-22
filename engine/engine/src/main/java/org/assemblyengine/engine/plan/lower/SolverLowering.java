package org.assemblyengine.engine.plan.lower;

import static org.assemblyengine.world.Coordinates.BOTTOM_UP;

import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.SortedMap;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonBoolean;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.EngineFault;
import org.assemblyengine.engine.plan.compose.Composition;
import org.assemblyengine.engine.plan.compose.Lowered.SetCell;
import org.assemblyengine.engine.plan.compose.PartPayloads;
import org.assemblyengine.engine.plan.lower.CellGeometry.SlotPoints;
import org.assemblyengine.engine.registry.Registration;
import org.assemblyengine.engine.solve.FormLowering;
import org.assemblyengine.extension.api.lowering.Anchor;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.Part;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.extension.api.space.Side;
import org.assemblyengine.sync.protocol.Registry;

/// Lowers the forms a solver gives through the checks and the resolver a plan uses, so a solver's
/// own check reads the cells the plan will have and not a second account of them.
///
/// A plan also reads the world and other elements while it lowers. Neither is settled when a solver
/// runs, so a form that would need one is refused before anything is resolved.
///
/// @param registrations the kinds the captured components registered
/// @param payloads the `default_payload` of each block pack family that declares one, by block id
/// @param designSets the `design_set` of each block pack family that declares one, by block id
public record SolverLowering(
    Registry registry,
    List<Registration> registrations,
    Map<String, String> payloads,
    Map<String, List<List<String>>> designSets)
    implements FormLowering {
  @Override
  public Result lower(String component, String kind, Box bounds, List<Form> forms) {
    requireSelfContained(forms);
    Registration registration = registration(component, kind);
    var partPayloads = new PartPayloads(registry, payloads, designSets);
    // The solver may give only the forms it wants to check, so a feature can be missing.
    Optional<Cause> breach =
        LoweringChecks.breach(forms, registration.roles(), registration.features(), partPayloads)
            .filter(cause -> cause != Cause.MISSING_FEATURE);
    if (breach.isPresent()) {
      return new Result.Refused(List.of(breach.get()));
    }

    // Nor need they hold a cell of every span's box, so the spans, which set no cell, are left out.
    List<Form> judged = forms.stream().filter(form -> !(form instanceof Form.Span)).toList();
    Formed formed =
        new FormResolver(FormContext.withoutWorld(bounds, registry))
            .formed(judged, Collections.emptySortedMap(), _ -> Optional.empty(), _ -> true);
    if (!formed.causes().isEmpty()) {
      return new Result.Refused(List.copyOf(formed.causes()));
    }
    if (formed.outside()) {
      return new Result.Refused(List.of(Cause.OUTSIDE_BOUNDS));
    }

    var causes = new TreeSet<Cause>();
    var cells = new TreeMap<Position, Cell>(BOTTOM_UP);
    formed
        .cells()
        .forEach((at, winner) -> {
          SetCell cell = Resolver.set(kind, winner);
          causes.addAll(partPayloads.causes(cell));
          var state = new BlockState(cell.block(), Composition.properties(cell, registry));
          cells.put(at, new Cell(state, winner.part()));
        });
    return causes.isEmpty()
        ? new Result.Laid(cells, slots(formed.slots()))
        : new Result.Refused(List.copyOf(causes));
  }

  /// The registration of the target's kind, which the capture holds since the target is bound.
  private Registration registration(String component, String kind) {
    return registrations.stream()
        .filter(each -> each.component().equals(component) && each.name().equals(kind))
        .findFirst()
        .orElseThrow(() ->
            new EngineFault("solved-kind-is-registered", component + " registers no " + kind));
  }

  /// The slots with their turns as the sides a solver reads.
  private static SortedMap<String, Slot> slots(SortedMap<String, SlotPoints> resolved) {
    var slots = new TreeMap<String, Slot>(CodePointOrder.INSTANCE);
    resolved.forEach((name, slot) ->
        slots.put(
            name,
            new Slot(
                slot.outside(),
                slot.points().stream()
                    .map(point -> new Point(point.at(), facing(point.turns())))
                    .toList())));
    return slots;
  }

  /// The side quarter turns take east to.
  private static Side facing(int turns) {
    return switch (turns) {
      case 0 -> Side.EAST;
      case 1 -> Side.SOUTH;
      case 2 -> Side.WEST;
      case 3 -> Side.NORTH;
      default -> throw new EngineFault("slot-point-turns-below-four", turns + " turns");
    };
  }

  /// Refuses every form whose cells depend on the ground or on another element.
  private static void requireSelfContained(List<Form> forms) {
    for (int index = 0; index < forms.size(); index++) {
      Optional<String> read = read(forms.get(index));
      if (read.isPresent()) {
        throw new IllegalArgumentException(
            "Form " + index + " reads " + read.get() + ", which a solver's lowering does not see");
      }
    }
  }

  /// What a form reads besides itself, or none.
  private static Optional<String> read(Form form) {
    return switch (form) {
      case Form.Columns _, Form.Removal _, Form.GuardedSolid _ -> Optional.of("the stored world");
      case Form.Mark mark -> read(mark.at());
      case Form.Stamp stamp -> read(stamp.origin());
      case Form.Sweep sweep ->
          sweep.path().stream().map(SolverLowering::read).flatMap(Optional::stream).findFirst();
      case Form.Solid _,
          Form.Clear _,
          Form.Cells _,
          Form.Terminal _,
          Form.Feature _,
          Form.Span _,
          Form.Carrier _ ->
          Optional.empty();
    };
  }

  /// What an anchor reads besides its own position, or none.
  private static Optional<String> read(Anchor anchor) {
    return switch (anchor) {
      case Anchor.At _ -> Optional.empty();
      case Anchor.GroundBelow _ -> Optional.of("the stored world");
      case Anchor.Named _ -> Optional.of("another element");
    };
  }

  @Override
  public SortedSet<String> blocks(List<Form> forms) {
    var blocks = new TreeSet<String>(CodePointOrder.INSTANCE);
    for (Form form : forms) {
      parts(form).forEach(part -> blocks.add(part.content().block()));
      if (form instanceof Form.Clear) {
        blocks.add(CellGeometry.AIR);
      }
    }
    return blocks;
  }

  /// The parts a form gives, whether or not one of them wins a cell.
  private static Collection<Part> parts(Form form) {
    return switch (form) {
      case Form.Solid solid -> List.of(solid.part());
      case Form.GuardedSolid solid -> List.of(solid.part());
      case Form.Columns columns -> List.of(columns.part());
      case Form.Cells cells -> cells.parts().values();
      case Form.Stamp stamp -> stamp.parts().values();
      case Form.Sweep sweep -> LoweringChecks.parts(sweep);
      case Form.Clear _,
          Form.Removal _,
          Form.Mark _,
          Form.Terminal _,
          Form.Feature _,
          Form.Span _,
          Form.Carrier _ ->
          List.of();
    };
  }

  @Override
  public Optional<Fingerprint> fingerprint(String block) {
    return Optional.ofNullable(registry.blocks().get(block))
        .map(family -> Fingerprint.of(facts(block, family)));
  }

  /// Everything [#lower] reads of a listed block: its states, which turn and complete a part, and
  /// what decides whether it takes the part's payload.
  private JsonArray facts(String block, Registry.Family family) {
    var properties = new LinkedHashMap<String, JsonValue>();
    family.states().properties().forEach((name, values) -> properties.put(name, texts(values)));
    var defaults = new LinkedHashMap<String, JsonValue>();
    family.states().defaults().forEach((name, value) -> defaults.put(name, new JsonString(value)));
    String payload = payloads.get(block);
    return new JsonArray(
        List.of(
            family.traits().blockEntity() ? JsonBoolean.TRUE : JsonBoolean.FALSE,
            new JsonObject(properties),
            new JsonObject(defaults),
            payload == null ? JsonNull.NULL : new JsonString(payload),
            new JsonArray(
                designSets.getOrDefault(block, List.of()).stream()
                    .<JsonValue>map(SolverLowering::texts)
                    .toList())));
  }

  private static JsonArray texts(List<String> values) {
    return new JsonArray(values.stream().<JsonValue>map(JsonString::new).toList());
  }
}
