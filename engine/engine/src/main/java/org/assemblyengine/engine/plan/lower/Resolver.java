package org.assemblyengine.engine.plan.lower;

import static org.assemblyengine.engine.plan.lower.CellGeometry.AIR;
import static org.assemblyengine.world.Coordinates.BOTTOM_UP;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.SortedMap;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Function;
import java.util.function.Predicate;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.plan.compose.Lowered.Carrying;
import org.assemblyengine.engine.plan.compose.Lowered.GuardedFill;
import org.assemblyengine.engine.plan.compose.Lowered.SetCell;
import org.assemblyengine.engine.plan.compose.Lowered.Standing;
import org.assemblyengine.engine.plan.compose.PlanCell;
import org.assemblyengine.engine.plan.lower.CellGeometry.SlotPoint;
import org.assemblyengine.engine.plan.lower.CellGeometry.SlotPoints;
import org.assemblyengine.engine.plan.lower.FormResolver.Contribution;
import org.assemblyengine.extension.api.Role;
import org.assemblyengine.extension.api.Scope;
import org.assemblyengine.extension.api.SpatialClass;
import org.assemblyengine.extension.api.lowering.Anchor;
import org.assemblyengine.extension.api.lowering.Firmness;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.Part;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Position;

/// Resolves the elements of a site: the forms of an element, or the stamps of a part element at its
/// slot's points, under the roles the element owns.
final class Resolver {
  private final LoweringContext context;
  private final Elements elements;
  private final FormResolver forms;

  /// A resolver of the elements of a site.
  Resolver(LoweringContext context, Elements elements) {
    this.context = context;
    this.elements = elements;
    this.forms = new FormResolver(context.forms());
  }

  /// Resolves the element using its owned roles. For an element with an `owns` block and a
  /// cause-free result, a second pass includes every role so ordinary facets can read geometry
  /// filtered out of placement. Only the cell map from that second pass is retained.
  ///
  /// @param given the forms its lowerer gave, which a part element has none of
  /// @param named the resolutions a named anchor may name, by element
  /// @param content the block a ground read takes for a cell, empty when it takes no content
  Resolution resolution(
      String name,
      List<Form> given,
      SortedMap<String, Resolution> named,
      Function<Position, Optional<String>> content) {
    Bound element = elements.bound(name);
    List<Form> laid = given;
    if (element.registration().isPartKind()) {
      Resolution host = named.get(element.host().orElseThrow());
      SlotPoints points = host == null ? null : host.slots().get(element.slot());
      if (points == null) {
        return unstamped(new TreeSet<>(List.of(Cause.UNKNOWN_SLOT)));
      }
      if (points.outside()) {
        return unstamped(new TreeSet<>());
      }
      laid = stamps(name, points);
    }

    Predicate<Role> owns = role -> context.site().owns(name, role.name().text());
    Formed owned = forms.formed(laid, named, content, owns);
    SortedMap<Position, SetCell> cells = cells(name, owned);
    boolean everyRole = !context.site().roles().containsKey(name) || !owned.causes().isEmpty();
    return new Resolution(
        owned.causes(),
        owned.marks(),
        owned.slots(),
        cells,
        owned.takes().stream()
            .map(take ->
                new Resolution.Take(
                    take.member(), element.takeTarget(take.member()), take.positions()))
            .toList(),
        everyRole ? cells : cells(name, forms.formed(laid, named, content, _ -> true)),
        owned.outside(),
        owned.reads(),
        owned.seams(),
        owned.seamOutside(),
        owned.guardedFill(),
        owned.carrying());
  }

  /// The part element's parts stamped at each host slot point using that point's facing.
  private List<Form> stamps(String name, SlotPoints points) {
    Map<Position, Part> parts =
        Objects.requireNonNull(
            elements.partsGiven().get(name), "a resolved part element has parts");
    var stamps = new ArrayList<Form>(points.points().size());
    for (SlotPoint point : points.points()) {
      stamps.add(new Form.Stamp(new Anchor.At(point.at()), point.turns(), parts));
    }
    return stamps;
  }

  /// A part element whose slot gives it no point to stamp at, for the causes, or with none because
  /// the slot lies outside the site.
  private static Resolution unstamped(SortedSet<Cause> causes) {
    SortedMap<Position, SetCell> none = Collections.unmodifiableSortedMap(new TreeMap<>(BOTTOM_UP));
    return new Resolution(
        Collections.unmodifiableSortedSet(causes),
        Collections.unmodifiableSortedMap(new TreeMap<>(CodePointOrder.INSTANCE)),
        Collections.unmodifiableSortedMap(new TreeMap<>(CodePointOrder.INSTANCE)),
        none,
        List.of(),
        none,
        causes.isEmpty(),
        List.of(),
        Collections.unmodifiableSortedSet(new TreeSet<>(BOTTOM_UP)),
        false,
        GuardedFill.NONE,
        Carrying.NONE);
  }

  private static SortedMap<Position, SetCell> cells(String element, Formed formed) {
    var cells = new TreeMap<Position, SetCell>(BOTTOM_UP);
    formed.cells().forEach((at, winner) -> cells.put(at, set(element, winner)));
    return Collections.unmodifiableSortedMap(cells);
  }

  /// Carries the winning part's block, properties and payload into planning. A clear and an `EARTH`
  /// part that sets air both have air standing and no owner.
  static SetCell set(String element, Contribution winner) {
    if (winner.part().isEmpty()) {
      return new SetCell(AIR, Map.of(), Optional.empty(), Standing.AIR, Optional.empty());
    }

    Part part = winner.part().get();
    BlockState content = part.content();
    Role role = part.role();
    boolean unowned = role.spatialClass() == SpatialClass.EARTH && content.block().equals(AIR);
    Optional<PlanCell.Owner> owner =
        unowned
            ? Optional.empty()
            : Optional.of(
                new PlanCell.Owner(
                    element,
                    new PlanCell.Role(
                        role.name().text(),
                        role.spatialClass().text(),
                        role.scope() == Scope.SCOPED,
                        role.runningWater())));

    return new SetCell(
        content.block(), content.properties(), owner, standing(part), part.payload());
  }

  /// The standing of a part, including unowned air of an `EARTH` part.
  static Standing standing(Part part) {
    return switch (part.role().spatialClass()) {
      case EARTH -> {
        if (part.content().block().equals(AIR)) {
          yield Standing.AIR;
        }
        yield part.firmness().orElseThrow() == Firmness.FIRM
            ? Standing.FIRM_EARTH
            : Standing.YIELDING_EARTH;
      }
      case ENVELOPE -> Standing.ENVELOPE;
      case BODY, SURFACE, OVERLAY, EDGE, FIXTURE -> Standing.STRUCTURE;
    };
  }
}
