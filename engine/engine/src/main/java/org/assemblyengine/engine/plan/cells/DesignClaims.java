package org.assemblyengine.engine.plan.cells;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeMap;
import java.util.TreeSet;
import org.assemblyengine.engine.command.ResourceLocation;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.language.OpenedWorld;
import org.assemblyengine.engine.language.Site;
import org.assemblyengine.engine.plan.cells.ClaimDesign.Refusal;
import org.assemblyengine.engine.plan.cells.ClaimEvidence.Contribution;
import org.assemblyengine.engine.plan.cells.ClaimEvidence.SupportCondition;
import org.assemblyengine.engine.plan.compose.Composition;
import org.assemblyengine.engine.plan.compose.Composition.Setter;
import org.assemblyengine.engine.plan.compose.Lowered;
import org.assemblyengine.engine.plan.compose.PlanCell;
import org.assemblyengine.engine.plan.core.Conditions;
import org.assemblyengine.engine.space.Boxes;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.sync.protocol.Registry;
import org.assemblyengine.world.physics.Physics;
import org.jspecify.annotations.Nullable;

/// Project finished setters by cell, including hidden contributions and dependents whose supports
/// are in the affected footprint.
final class DesignClaims {
  private final OpenedWorld view;
  private final Composition composition;
  private final CellPrediction prediction;
  private final Conditions conditions;
  private final Map<Position, List<Checked>> claims = new TreeMap<>();

  /// A placement refusal matters only when the footprint actually reaches the setter.
  record Checked(Contribution claim, List<Cause> causes) {
    Contribution relevant() throws Refusal {
      if (!causes.isEmpty())
        throw new Refusal("AE4407 " + claim.place().orElseThrow() + " " + causes);
      return claim;
    }
  }

  /// Use the same resolved content and physical declarations as the cell planner.
  DesignClaims(
      OpenedWorld view, Composition composition, CellPrediction prediction, Conditions conditions) {
    this.view = view;
    this.composition = composition;
    this.prediction = prediction;
    this.conditions = conditions;
  }

  /// Validate the complete candidate before treating an empty result as proof of absence.
  Map<Position, List<Checked>> collect(
      List<Site.Element> elements, List<Lowered.Composed> composed, Map<String, List<Cause>> causes)
      throws Refusal {
    for (var element : elements) {
      checkBounds(element.box(), element.place());
      var cells = Boxes.cells(element.box()).iterator();
      while (cells.hasNext()) {
        var at = cells.next();
        add(
            at,
            composition.setter(element, at),
            element.place(),
            null,
            Objects.requireNonNull(causes.get(element.name())));
      }
    }
    for (var element : composed) {
      var source = element.element();
      if (element.outside()) throw outside(source.place());
      // A guard skips uncaptured cells, so even an empty setter map can hide a dependent.
      if (element.guardedFill().unknown()) {
        throw new Refusal(
            "AE4407 "
                + source.place().path()
                + " "
                + view.scope().qualify(source.name())
                + " has unknown_content in a guarded fill. Capture the missing cells before planning again.");
      }
      for (var entry : element.cells().entrySet()) {
        var at = entry.getKey();
        checkBounds(new Box(at, at), source.place());
        add(
            at,
            composition.setter(source.name(), entry.getValue()),
            source.place(),
            element,
            Objects.requireNonNull(causes.get(source.name())));
      }
    }
    return claims;
  }

  /// A claim can matter through either half of a unit or through a support outside the bounds.
  private void add(
      Position at,
      Setter setter,
      Place.Position place,
      Lowered.@Nullable Composed extension,
      List<Cause> causes)
      throws Refusal {
    var content = prediction.planned(at, setter.content());
    var family = prediction.registry().blocks().get(content.block());
    if (family == null) throw new Refusal("AE4407 " + place + " unknown block " + content.block());
    var traits = family.traits();
    var unit = new TreeSet<Position>();
    unit.add(at);
    traits
        .partnerOf(content.properties())
        .ifPresent(side -> unit.add(CellPrediction.step(at, side)));
    for (var member : unit) checkBounds(new Box(member, member), place);
    var requirements = new ArrayList<SupportCondition>();
    traits
        .supportOf(content.properties())
        .ifPresent(side -> requirements.add(SupportCondition.physical(side)));
    var physics = prediction.physics().get(content.block());
    if (physics != null && physics.role() == Physics.Role.FALLS) {
      requirements.add(SupportCondition.physical(Registry.Direction.DOWN));
    }
    if (extension != null && setter.owner().isPresent()) {
      var role = setter.owner().orElseThrow().role().name();
      for (var condition : conditions.supports()) {
        if (extension.isOfKind(condition.component(), condition.kind())
            && role.equals(condition.role())) {
          requirements.add(captured(place, condition));
        }
      }
    }
    var supports =
        requirements.stream()
            .map(condition -> CellPrediction.step(at, condition.side()))
            .distinct()
            .sorted()
            .toList();
    var name = view.scope().qualify(setter.name());
    var owner = setter.owner().map(local -> new PlanCell.Owner(name, local.role()));
    var claim =
        new Contribution(
            new Setter(name, content, owner, setter.standing()),
            List.copyOf(unit),
            supports,
            Optional.empty(),
            Optional.of(place),
            requirements.stream().distinct().toList());
    claims.computeIfAbsent(at, _ -> new ArrayList<>()).add(new Checked(claim, causes));
  }

  /// Registration allows arbitrary Unicode block names. Shared evidence requires resource IDs.
  private static SupportCondition captured(Place.Position place, Conditions.Support condition)
      throws Refusal {
    for (var block : condition.blocks()) {
      if (!ResourceLocation.isValid(block)) {
        throw new Refusal(
            "AE4407 "
                + place
                + " support declaration of "
                + condition.component()
                + " "
                + condition.kind()
                + " for "
                + condition.role()
                + " has invalid block ID "
                + block
                + ".");
      }
    }
    return new SupportCondition(
        condition.side(), false, List.copyOf(condition.blocks()), condition.sturdy(), true);
  }

  private void checkBounds(Box box, Place.Position place) throws Refusal {
    if (!Boxes.contains(view.bounds(), box)) throw outside(place);
  }

  private Refusal outside(Place.Position place) {
    return new Refusal(
        "AE4407 " + place + " a block or its group lies outside " + view.assembly() + " bounds.");
  }
}
