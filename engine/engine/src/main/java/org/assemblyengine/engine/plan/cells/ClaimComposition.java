package org.assemblyengine.engine.plan.cells;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Function;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.language.AssemblyCommands;
import org.assemblyengine.engine.language.Yields;
import org.assemblyengine.engine.layout.ElementScope;
import org.assemblyengine.engine.plan.cells.ClaimEvidence.Contribution;
import org.assemblyengine.engine.plan.cells.ClaimEvidence.PlanRow;
import org.assemblyengine.engine.plan.cells.ClaimEvidence.Result;
import org.assemblyengine.engine.plan.cells.ClaimEvidence.State;
import org.assemblyengine.engine.plan.cells.ClaimEvidence.Yield;
import org.assemblyengine.engine.plan.compose.Composition;
import org.assemblyengine.engine.plan.compose.Composition.Outcome;
import org.assemblyengine.engine.plan.core.ContentEquality;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.sync.protocol.Content;

/// Compose one position in a single dimension, using only finished design claims and checked
/// applied evidence. The caller selects the affected names, including releases.
final class ClaimComposition {
  private static final Comparator<Contribution> BY_NAME =
      Comparator.comparing(claim -> claim.setter().name(), CodePointOrder.INSTANCE);
  private final String dimension;
  private final Map<String, Set<String>> rules;
  private final Map<String, List<String>> merges;

  /// The world opener has already checked the direct rules and their assembly identities.
  ClaimComposition(String dimension, List<Yields.Pair> rules, Map<String, List<String>> merges) {
    this.dimension = dimension;
    this.rules = new LinkedHashMap<>();
    for (var rule : rules) {
      this.rules.computeIfAbsent(rule.loser(), _ -> new LinkedHashSet<>()).add(rule.winner());
    }
    this.merges = Map.copyOf(merges);
  }

  /// A finding belongs to one position. A conflict names the entire ordered contender set.
  record Issue(String code, String element, String message) {
    boolean blocking() {
      return !code.equals("AE4402") && !code.equals("AE4405");
    }
  }

  /// A snapshot cell can be unclaimed even when the design contains several contenders.
  record Initial(Content snapshot, Optional<State> state) {}

  /// Validate the full selection once and keep it fixed across the complete footprint.
  record Selection(String assembly, Set<String> names) {
    /// Only names qualified by the acting assembly may be replaced.
    Selection {
      var scope = ElementScope.of(assembly);
      names = Set.copyOf(names);
      names.forEach(scope::requireFull);
    }
  }

  /// A changed owner or hidden contribution can require a history row without a block write.
  record Comparison(PlanRow row, List<Issue> issues, Content snapshot, List<String> contenders) {
    boolean blocked() {
      return issues.stream().anyMatch(Issue::blocking);
    }

    /// An unchanged position can supply only the captured content. A final release restores the
    /// original, even if its state has disappeared.
    Content built() {
      if (row.before().equals(row.after())) return snapshot;
      var restored = row.before().map(State::original).orElse(snapshot);
      return row.after().map(state -> state.result().content()).orElse(restored);
    }

    /// Compare the visible content with the checked snapshot, including restoration on release.
    boolean writes() {
      if (blocked()) return false;
      var result = built();
      return !result.equals(snapshot)
          && ContentEquality.gameChange(snapshot, result) == ContentEquality.GameChange.NONE;
    }
  }

  /// Keep the applied claims outside the requested scope. A missing design contribution for a
  /// selected name releases it. Only a newly claimed position takes its original from the snapshot.
  Comparison compare(
      Position at,
      int stage,
      String assembly,
      Set<String> selected,
      List<Contribution> finished,
      Initial initial) {
    return compare(at, stage, new Selection(assembly, selected), finished, initial);
  }

  /// Reuse the already checked scope for all positions of one plan.
  Comparison compare(
      Position at, int stage, Selection scope, List<Contribution> finished, Initial initial) {
    var before = initial.state();
    var selected = scope.names();
    var design = finished.stream().sorted(BY_NAME).toList();
    var built = replacements(selected, design, before.map(State::claims).orElse(List.of()));

    var issues = new LinkedHashSet<Issue>();
    var contenders = new TreeSet<String>(CodePointOrder.INSTANCE);
    var intended = compose(at, design, issues, contenders);
    var legacy = before.flatMap(State::legacy);
    boolean refresh =
        legacy.isPresent() && earlier(at, scope.assembly(), before.orElseThrow(), design, issues);
    // A support read alone cannot transfer ownership between other assemblies.
    boolean affected =
        refresh
            || built.stream().anyMatch(c -> selected.contains(c.setter().name()))
            || before.stream()
                .flatMap(state -> state.claims().stream())
                .anyMatch(c -> selected.contains(c.setter().name()));
    var visible = affected ? compose(at, built, issues, contenders) : Optional.<Result>empty();
    var after = before;
    if (affected && issues.stream().noneMatch(Issue::blocking)) {
      var original = before.map(State::original).orElse(initial.snapshot());
      var result = visible.orElseGet(() -> new Result(original, Optional.empty(), List.of()));
      var marker = before.flatMap(State::refresh);
      after =
          built.isEmpty() && marker.isEmpty() && !refresh
              ? Optional.empty()
              : Optional.of(new State(original, built, result, Optional.empty(), marker));
    }
    var row = new PlanRow(at, stage, design, intended, relevant(design, built), before, after);
    var ordered =
        issues.stream()
            .sorted(Comparator.comparing(Issue::element, CodePointOrder.INSTANCE))
            .toList();
    return new Comparison(row, ordered, initial.snapshot(), List.copyOf(contenders));
  }

  /// A foreign read alone cannot refresh a gap. Only the earlier assembly can replace its entire
  /// contribution set, even when the new set is empty.
  private boolean earlier(
      Position at, String acting, State before, List<Contribution> design, Set<Issue> issues) {
    var owner = before.result().owner().orElseThrow().element();
    var older = assembly(owner);
    var consequence =
        " This writes no blocks when nothing changed. You lose undo for "
            + before.legacy().orElseThrow()
            + " and earlier changes touching this cell, even if you undo the repeat apply.";
    if (acting.equals(older)) {
      issues.add(
          new Issue(
              "AE4405",
              owner,
              "Applying "
                  + owner
                  + " again at "
                  + location(at)
                  + ". Check before confirming. "
                  + AssemblyCommands.planAndApply(older)
                  + consequence));
      return true;
    }
    if (design.stream().anyMatch(claim -> assembly(claim.setter().name()).equals(acting))) {
      issues.add(
          new Issue(
              "AE4404",
              owner,
              "The earlier apply of "
                  + owner
                  + " at "
                  + location(at)
                  + " recorded only the visible block. Apply "
                  + older
                  + " again before another assembly uses this cell. "
                  + AssemblyCommands.planAndApply(older)
                  + consequence));
    }
    return false;
  }

  /// Preserve the source receipt of an unchanged contribution, even when it is hidden.
  private static List<Contribution> replacements(
      Set<String> selected, List<Contribution> design, List<Contribution> before) {
    var previous = new LinkedHashMap<String, Contribution>();
    before.forEach(claim -> previous.put(claim.setter().name(), claim));
    var built = new ArrayList<Contribution>();
    for (var claim : previous.values()) {
      if (!selected.contains(claim.setter().name())) built.add(claim);
    }
    for (var claim : design) {
      String name = claim.setter().name();
      if (!selected.contains(name)) continue;
      var old = previous.get(name);
      if (old != null && old.sameContribution(claim)) {
        built.add(old);
      } else {
        built.add(claim);
      }
    }
    return built.stream().sorted(BY_NAME).toList();
  }

  /// Test the same requirement against a built cell and a possible replacement.
  interface SupportRule {
    /// Whether the given content at the required position supports this contribution.
    boolean accepts(Contribution dependent, Position support, Content content);
  }

  /// Check surviving dependents, including foreign ones left untouched by this plan. The physical
  /// rule tests the built view at the relevant step. Design winners only identify a possible
  /// remedy.
  List<Issue> missingSupports(
      PlanRow dependent,
      Function<Position, Content> built,
      SupportRule rule,
      Map<Position, Result> intended) {
    if (dependent.after().isEmpty()) return List.of();
    var state = dependent.after().orElseThrow();
    var result = state.result();
    var owners = new LinkedHashSet<>(result.coOwners());
    result.owner().ifPresent(owner -> owners.add(owner.element()));
    var issues = new ArrayList<Issue>();
    for (var claim : state.claims()) {
      String name = claim.setter().name();
      if (!owners.contains(name)) continue;
      for (Position support : claim.supports()) {
        if (rule.accepts(claim, support, built.apply(support))) continue;
        var target = assembly(name);
        var remedy = "Restore the support or remove " + name + " first.";
        var planned =
            Optional.ofNullable(intended.get(support))
                .filter(candidate -> rule.accepts(claim, support, candidate.content()))
                .flatMap(Result::owner);
        if (planned.isPresent()) {
          var supporting = planned.orElseThrow().element();
          target = assembly(supporting);
          remedy = "Apply " + target + " to build " + supporting + " first.";
        }
        if (claim.source().isPresent() && claim.conditions().isEmpty()) {
          target = assembly(name);
          remedy =
              "Apply "
                  + assembly(name)
                  + " again to record the support condition for "
                  + name
                  + " before changing the support, or remove "
                  + name
                  + " first.";
        }
        issues.add(
            new Issue(
                "AE4409",
                name,
                name
                    + " at "
                    + location(dependent.at())
                    + " requires support at "
                    + location(support)
                    + ". "
                    + remedy
                    + " "
                    + AssemblyCommands.planAndApply(target)));
      }
    }
    return List.copyOf(issues);
  }

  /// Bind direct rules for the assemblies represented in either composition, including ties
  /// resolved by ordinary standing or content rules.
  private List<Yield> relevant(List<Contribution> design, List<Contribution> built) {
    var names = new LinkedHashSet<String>();
    for (var claim : design) names.add(assembly(claim.setter().name()));
    for (var claim : built) names.add(assembly(claim.setter().name()));
    var pairs = new ArrayList<Yield>();
    for (String loser : names) {
      var targets = rules.getOrDefault(loser, Set.of());
      for (String winner : names) {
        if (targets.contains(winner)) pairs.add(new Yield(loser, winner));
      }
    }
    pairs.sort(Yield.ORDER);
    return List.copyOf(pairs);
  }

  /// A yield only settles a conflict. Check every direct pair before dropping any contender.
  private Optional<Result> compose(
      Position at, List<Contribution> claims, Set<Issue> issues, Set<String> unresolved) {
    if (claims.isEmpty()) return Optional.empty();
    var places = new LinkedHashMap<String, Place.Position>();
    var setters = claims.stream().map(Contribution::setter).toList();
    for (var claim : claims)
      claim.place().ifPresent(place -> places.put(claim.setter().name(), place));
    var outcome = Composition.resolve(setters, places, merges);
    if (outcome instanceof Outcome.Won won) return Optional.of(result(won));
    var conflict = (Outcome.Conflict) outcome;
    var contenders = Set.copyOf(conflict.contenders());
    boolean local =
        localConflicts(
            at,
            setters.stream().filter(setter -> contenders.contains(setter.name())).toList(),
            places,
            issues);
    var losers = yielding(at, conflict, issues);
    if (local || losers.isEmpty()) {
      unresolved.addAll(contenders);
      return Optional.empty();
    }
    var surviving = setters.stream().filter(setter -> !losers.contains(setter.name())).toList();
    var resolved = Composition.resolve(surviving, places, merges);
    // Complete, acyclic pairs leave one assembly, already checked by localConflicts.
    var won = (Outcome.Won) resolved;
    for (String loser : losers) {
      issues.add(
          new Issue(
              "AE4402",
              loser,
              loser + " gives way to " + won.source().name() + " at " + location(at) + "."));
    }
    return Optional.of(result(won));
  }

  /// Keep all missing directions in one finding and leave every contender in place.
  private Set<String> yielding(Position at, Outcome.Conflict conflict, Set<Issue> issues) {
    var assemblies = new TreeSet<String>(CodePointOrder.INSTANCE);
    for (String name : conflict.contenders()) assemblies.add(assembly(name));
    if (assemblies.size() == 1) return Set.of();
    var names = List.copyOf(assemblies);
    var missing = new ArrayList<String>();
    var losing = new LinkedHashSet<String>();
    for (int i = 0; i < names.size(); i++) {
      String left = names.get(i);
      for (String right : names.subList(i + 1, names.size())) {
        if (rules.getOrDefault(left, Set.of()).contains(right)) losing.add(left);
        else if (rules.getOrDefault(right, Set.of()).contains(left)) losing.add(right);
        else missing.add(line(left, right) + " or " + line(right, left));
      }
    }
    if (!missing.isEmpty()) {
      issues.add(
          new Issue(
              "AE4401",
              conflict.contenders().getFirst(),
              "Conflict at "
                  + location(at)
                  + " between "
                  + String.join(", ", conflict.contenders())
                  + ". In world.ae add "
                  + String.join(". Add ", missing)
                  + "."));
      return Set.of();
    }
    var losers = new LinkedHashSet<String>();
    for (String name : conflict.contenders()) {
      if (losing.contains(assembly(name))) losers.add(name);
    }
    return losers;
  }

  /// Check each assembly's highest-standing contenders before applying yields. Lower standings have
  /// already lost the cell and cannot introduce a conflict.
  private boolean localConflicts(
      Position at,
      List<Composition.Setter> setters,
      Map<String, Place.Position> places,
      Set<Issue> issues) {
    var groups = new LinkedHashMap<String, List<Composition.Setter>>();
    for (var setter : setters) {
      groups.computeIfAbsent(assembly(setter.name()), _ -> new ArrayList<>()).add(setter);
    }
    boolean found = false;
    for (var group : groups.values()) {
      if (group.size() < 2) continue;
      if (Composition.resolve(group, places, merges) instanceof Outcome.Conflict conflict) {
        found = true;
        var standing =
            group.stream()
                .map(Composition.Setter::standing)
                .max(Comparator.naturalOrder())
                .orElseThrow();
        var cause = Composition.conflictCause(standing);
        for (String name : conflict.contenders()) {
          issues.add(
              new Issue(
                  "AE3004",
                  name,
                  "The element "
                      + name
                      + " and another element set one cell at "
                      + location(at)
                      + ", and they conflict: "
                      + cause.text()
                      + "."));
        }
      }
    }
    return found;
  }

  private static String line(String loser, String winner) {
    return "yields " + loser + " { to = [" + winner + "] }";
  }

  private static Result result(Outcome.Won won) {
    return new Result(won.source().content(), won.source().owner(), won.coOwners());
  }

  /// Every contribution already carries a checked full name.
  static String assembly(String name) {
    return name.substring(0, name.indexOf('.'));
  }

  private String location(Position at) {
    return dimension + " [" + at.x() + ", " + at.y() + ", " + at.z() + "]";
  }
}
