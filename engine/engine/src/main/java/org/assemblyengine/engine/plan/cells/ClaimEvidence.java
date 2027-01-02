package org.assemblyengine.engine.plan.cells;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.engine.command.ResourceLocation;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.layout.ElementScope;
import org.assemblyengine.engine.plan.compose.Composition;
import org.assemblyengine.engine.plan.compose.Lowered.Standing;
import org.assemblyengine.engine.plan.compose.PlanCell;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Registry;

/// Evidence for one dimension. Keep the original, the complete contribution set and the visible
/// result separate so identical content can change hands without losing the earlier state.
public final class ClaimEvidence {
  private static final Pattern RECEIPT = Pattern.compile("r-[0-9]{12}");

  private ClaimEvidence() {}

  /// Each condition is independent, even when several refer to the same neighbor.
  public record SupportCondition(
      Registry.Direction side,
      boolean nonFree,
      List<String> blocks,
      boolean sturdy,
      boolean sameOwner) {
    /// A physical rule has no exemptions. A captured rule needs a block or face alternative.
    public SupportCondition {
      blocks = List.copyOf(blocks);
      if (nonFree ? !blocks.isEmpty() || sturdy || sameOwner : blocks.isEmpty() && !sturdy) {
        throw new IllegalArgumentException("Invalid support condition.");
      }
      String previous = "";
      for (var block : blocks) {
        if (!ResourceLocation.isValid(block)
            || CodePointOrder.INSTANCE.compare(previous, block) >= 0) {
          throw new IllegalArgumentException("Expected distinct support blocks in name order.");
        }
        previous = block;
      }
    }

    static SupportCondition physical(Registry.Direction side) {
      return new SupportCondition(side, true, List.of(), false, false);
    }
  }

  /// The setter retains the full name even for an ownerless clear. A missing source denotes a
  /// design contribution or a new contribution awaiting the apply's receipt.
  public record Contribution(
      Composition.Setter setter,
      List<Position> unit,
      List<Position> supports,
      Optional<String> source,
      Optional<Place.Position> place,
      List<SupportCondition> conditions) {
    /// Older records carry positions alone.
    public Contribution(
        Composition.Setter setter,
        List<Position> unit,
        List<Position> supports,
        Optional<String> source,
        Optional<Place.Position> place) {
      this(setter, unit, supports, source, place, List.of());
    }

    /// Reapplying an unchanged contribution cannot replace its source receipt.
    boolean sameContribution(Contribution other) {
      return setter.equals(other.setter)
          && unit.equals(other.unit)
          && supports.equals(other.supports)
          && conditions.equals(other.conditions)
          && place.equals(other.place);
    }

    /// Keep even hidden contributions in the original file order for later composition.
    public Contribution {
      fullName(setter.name());
      if (setter.owner().isPresent()) {
        if (!setter.owner().orElseThrow().element().equals(setter.name())) {
          throw new IllegalArgumentException("The owner differs from the contributor.");
        }
      } else if (setter.standing() != Standing.AIR
          || !setter.content().equals(new Content.Plain("minecraft:air", Map.of()))) {
        throw new IllegalArgumentException("Only a clear can have no owner.");
      }
      unit = positions(unit);
      if (unit.isEmpty()) throw new IllegalArgumentException("An element needs a group of cells.");
      supports = positions(supports);
      conditions = List.copyOf(conditions);
      if (!conditions.isEmpty()
          && (setter.owner().isEmpty()
              || supports.isEmpty()
              || conditions.stream().distinct().count() != conditions.size())) {
        throw new IllegalArgumentException("Invalid support conditions.");
      }
      checkOrder(conditions);
      if (source.isPresent() && !RECEIPT.matcher(source.orElseThrow()).matches()) {
        throw new IllegalArgumentException("Invalid applied change ID for the element.");
      }
    }

    /// Keep physical requirements before captured declarations in every representation.
    private static void checkOrder(List<SupportCondition> conditions) {
      boolean captured = false;
      for (var condition : conditions) {
        if (captured && condition.nonFree()) {
          throw new IllegalArgumentException("Physical support conditions must come first.");
        }
        if (!condition.nonFree()) captured = true;
      }
    }

    /// A condition cannot authorize a change at a different position or omit a dependency.
    void checkAt(Position at) {
      if (!unit.contains(at)) {
        throw new IllegalArgumentException("The element's group omits this cell.");
      }
      if (conditions.isEmpty()) return;
      var required =
          conditions.stream()
              .map(condition -> CellPrediction.step(at, condition.side()))
              .distinct()
              .sorted()
              .toList();
      if (!required.equals(supports)) {
        throw new IllegalArgumentException(
            "Support conditions differ from the required positions.");
      }
    }
  }

  /// The composed content and visible ownership, including shares.
  public record Result(Content content, Optional<PlanCell.Owner> owner, List<String> coOwners) {
    /// A primary owner is never also a co-owner.
    public Result {
      coOwners = List.copyOf(coOwners);
      String previous = "";
      for (String name : coOwners) {
        fullName(name);
        if (CodePointOrder.INSTANCE.compare(previous, name) >= 0) {
          throw new IllegalArgumentException("Expected distinct co-owners in name order.");
        }
        previous = name;
      }
      if (owner.isPresent()) {
        String name = owner.orElseThrow().element();
        fullName(name);
        if (coOwners.contains(name)) throw new IllegalArgumentException("Repeated primary owner.");
      }
    }
  }

  /// Legacy marks incomplete earlier evidence. A refresh survives even when the last claim leaves.
  public record State(
      Content original,
      List<Contribution> claims,
      Result result,
      Optional<String> legacy,
      Optional<String> refresh) {
    /// An incomplete record cannot assert a hidden claim or a completed refresh.
    public State {
      claims = ordered(claims);
      if (legacy.isPresent() && result.owner().isEmpty()) {
        throw new IllegalArgumentException("Incomplete evidence needs its recorded owner.");
      }
      if (legacy.isPresent() && (!claims.isEmpty() || refresh.isPresent())) {
        throw new IllegalArgumentException(
            "An incomplete record cannot list elements or a repeat apply.");
      }
      if (legacy.isEmpty()
          && claims.isEmpty()
          && !result.equals(new Result(original, Optional.empty(), List.of()))) {
        throw new IllegalArgumentException("With no elements left, restore the original block.");
      }
    }

    /// Every contributor at this position includes it in the unit that must change together.
    void checkUnits(Position at) {
      claims.forEach(claim -> claim.checkAt(at));
    }

    /// A share needs its own supports even when the primary owner needs none.
    boolean visible(Contribution claim) {
      var name = claim.setter().name();
      return result.coOwners().contains(name)
          || result.owner().filter(owner -> owner.element().equals(name)).isPresent();
    }

    /// A clear has a winning setter but no owner. Only clears can win without an owner, and their
    /// standing resolves by name without file order, merges or yields.
    List<String> visibleSetters() {
      var names = new ArrayList<>(result.coOwners());
      result.owner().ifPresent(owner -> names.add(owner.element()));
      if (names.isEmpty() && !claims.isEmpty()) {
        var setters = claims.stream().map(Contribution::setter).toList();
        var won = (Composition.Outcome.Won) Composition.resolve(setters, Map.of(), Map.of());
        names.add(won.source().name());
      }
      return names;
    }

    /// History and initial plan states require a receipt for every contribution.
    void checkRecorded(Position at) {
      checkUnits(at);
      if (claims.isEmpty() && legacy.isEmpty() && refresh.isEmpty()) {
        throw new IllegalArgumentException("Expected null for a cell with no elements.");
      }
      if (claims.stream().anyMatch(claim -> claim.source().isEmpty())) {
        throw new IllegalArgumentException("A recorded element needs an applied change ID.");
      }
    }
  }

  /// A direct rule between two assemblies, ordered by loser then winner.
  public record Yield(String loser, String winner) {
    static final Comparator<Yield> ORDER =
        Comparator.comparing(Yield::loser, CodePointOrder.INSTANCE)
            .thenComparing(Yield::winner, CodePointOrder.INSTANCE);

    /// Each side names a different assembly.
    public Yield {
      ElementScope.of(loser);
      ElementScope.of(winner);
      if (loser.equals(winner)) throw new IllegalArgumentException("A rule needs two assemblies.");
    }
  }

  /// A proposed change and its recorded counterpart have the same visible transition.
  interface Transition {
    /// The cell whose content can change.
    Position at();

    /// The applied state, absent when the original is visible.
    Optional<State> before();

    /// The resulting state, absent when the original is restored.
    Optional<State> after();
  }

  /// A design winner can differ from the built result. A conflict leaves the built state intact.
  public record PlanRow(
      Position at,
      int stage,
      List<Contribution> design,
      Optional<Result> intended,
      List<Yield> yields,
      Optional<State> before,
      Optional<State> after)
      implements Transition {
    /// Do not substitute applied claims for finished design contributions.
    public PlanRow {
      if (stage < 0) throw new IllegalArgumentException("Expected a nonnegative stage.");
      design = ordered(design);
      yields = List.copyOf(yields);
      for (int i = 1; i < yields.size(); i++) {
        if (Yield.ORDER.compare(yields.get(i - 1), yields.get(i)) >= 0) {
          throw new IllegalArgumentException("Expected distinct rules in assembly pair order.");
        }
      }
      for (var claim : design) {
        claim.checkAt(at);
        if (claim.source().isPresent()) {
          throw new IllegalArgumentException("Expected a design element at this cell.");
        }
      }
      if (stage > 0 && before.equals(after)) {
        // A later read can refer to a proposal, provided the plan proves the preceding change.
        before.ifPresent(state -> state.checkUnits(at));
      } else {
        before.ifPresent(state -> state.checkRecorded(at));
      }
      after.ifPresent(state -> state.checkUnits(at));
    }
  }

  /// Receipt and acceptance changes retain both sides for recovery and reversal.
  record HistoryRow(Position at, Optional<State> before, Optional<State> after)
      implements Transition {
    /// Each recorded claim must cover its own row.
    HistoryRow {
      before.ifPresent(state -> state.checkRecorded(at));
      after.ifPresent(state -> state.checkRecorded(at));
    }

    /// Preserve the recorded states and sources in the opposite direction.
    HistoryRow reversed() {
      return new HistoryRow(at, /* before= */ after, /* after= */ before);
    }

    /// A hidden change leaves the existing numerical span intact.
    boolean changesOwnership() {
      return !before.map(State::result).equals(after.map(State::result))
          && (before.flatMap(state -> state.result().owner()).isPresent()
              || after.flatMap(state -> state.result().owner()).isPresent());
    }

    /// An unchanged block and primary owner preserve the input of a previously visible claim. For a
    /// changed input, only recorded alternatives that can be proved from the row suffice.
    boolean supports(Position dependent, Contribution claim) {
      var original = before.or(() -> after).orElseThrow().original();
      var prior = before.map(state -> state.result().content()).orElse(original);
      var next = after.map(state -> state.result().content()).orElse(original);
      var priorOwner = before.flatMap(state -> state.result().owner()).map(PlanCell.Owner::element);
      var nextOwner = after.flatMap(state -> state.result().owner()).map(PlanCell.Owner::element);
      if (prior.equals(next) && priorOwner.equals(nextOwner)) return true;
      if (claim.conditions().isEmpty()) return false;
      for (var condition : claim.conditions()) {
        if (!CellPrediction.step(dependent, condition.side()).equals(at)) continue;
        if (condition.sameOwner() && nextOwner.equals(Optional.of(claim.setter().name()))) continue;
        if (!condition.blocks().contains(next.block())) return false;
      }
      return true;
    }
  }

  /// A companion row carries an existing state, including an empty refresh boundary.
  record ChunkRow(Position at, State state) {
    /// Match each claim to its unit even if it is hidden.
    ChunkRow {
      state.checkRecorded(at);
    }
  }

  private static void fullName(String element) {
    int dot = element.indexOf('.');
    if (dot < 0) throw new IllegalArgumentException("Expected a full element name.");
    ElementScope.of(element.substring(0, dot)).requireFull(element);
  }

  /// Keep names in canonical order and reject multiple contributions from one element.
  private static List<Contribution> ordered(List<Contribution> claims) {
    var copy = List.copyOf(claims);
    String previous = "";
    for (var claim : copy) {
      String name = claim.setter().name();
      if (CodePointOrder.INSTANCE.compare(previous, name) >= 0) {
        throw new IllegalArgumentException("Expected distinct elements in name order.");
      }
      previous = name;
    }
    return copy;
  }

  /// Preserve the order used by the cell files and reject repeated positions.
  private static List<Position> positions(List<Position> positions) {
    var copy = List.copyOf(positions);
    for (int i = 1; i < copy.size(); i++) {
      if (copy.get(i - 1).compareTo(copy.get(i)) >= 0) {
        throw new IllegalArgumentException("Expected distinct positions in y, z, x order.");
      }
    }
    return copy;
  }
}
