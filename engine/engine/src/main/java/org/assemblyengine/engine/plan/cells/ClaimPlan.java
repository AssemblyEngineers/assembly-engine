package org.assemblyengine.engine.plan.cells;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.TreeSet;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.engine.index.IndexView;
import org.assemblyengine.engine.plan.cells.ClaimComposition.Comparison;
import org.assemblyengine.engine.plan.cells.ClaimDesign.Refusal;
import org.assemblyengine.engine.plan.cells.ClaimEvidence.PlanRow;
import org.assemblyengine.engine.plan.compose.PlanCell.Role;
import org.assemblyengine.engine.plan.core.WorldFaults;
import org.assemblyengine.extension.api.space.Position;

/// The checked, unstaged comparison of the locked footprint. The local placement is still
/// responsible for ordinary findings. These rows describe the proposed shared states.
public final class ClaimPlan {
  /// Keep a position even for a warning that refers to an unchanged or hidden claim.
  public record Finding(
      Position at, String element, String code, String message, boolean blocking) {}

  private final List<PlanRow> rows;
  private final List<String> selected;
  private final List<String> releases;
  private final Map<String, Role> roles;
  private final List<Finding> findings;

  /// Validate the complete proposed rows before exposing them to review.
  private ClaimPlan(
      String assembly,
      SortedMap<Position, Comparison> comparisons,
      List<String> selected,
      List<String> releases,
      Map<String, Role> roles,
      List<Finding> findings) {
    rows =
        ClaimFiles.checkPlan(assembly, comparisons.values().stream().map(Comparison::row).toList());
    this.selected = selected;
    this.releases = releases;
    this.roles = Map.copyOf(roles);
    this.findings =
        findings.stream()
            .sorted(
                Comparator.comparing(Finding::at)
                    .thenComparing(Finding::element, CodePointOrder.INSTANCE))
            .toList();
  }

  /// Include empty lookups, unchanged contenders and support reads in stage zero.
  public List<PlanRow> rows() {
    return rows;
  }

  /// Full names whose contributions this plan replaces.
  public List<String> selected() {
    return selected;
  }

  /// Full names whose elements have disappeared, including hidden and ownerless claims.
  public List<String> releases() {
    return releases;
  }

  /// Declarations referenced anywhere in the comparison.
  public Map<String, Role> roles() {
    return roles;
  }

  /// Findings ordered by position and full name.
  public List<Finding> findings() {
    return findings;
  }

  /// An unresolved conflict or unsupported dependent blocks the entire comparison.
  public boolean blocked() {
    return findings.stream().anyMatch(Finding::blocking);
  }

  /// Use the acting assembly's exact checked inputs, never a second design or snapshot read.
  public static ClaimPlan compare(
      ClaimCoverage.Projection projection, ClaimDesign design, IndexView index) throws Refusal {
    var acting = projection.acting();
    var assembly = acting.assembly();
    var present = new TreeSet<String>(CodePointOrder.INSTANCE);
    var site = design.input().site();
    site.elements().forEach(element -> present.add(acting.scope().qualify(element.name())));
    site.extensions().forEach(element -> present.add(acting.scope().qualify(element.name())));
    var selected = new TreeSet<>(present);
    for (var state : projection.applied().values()) {
      for (var claim : state.claims()) {
        var name = claim.setter().name();
        if (ClaimComposition.assembly(name).equals(assembly)) selected.add(name);
      }
      if (state.legacy().isPresent()) {
        var result = state.result();
        var name = result.owner().orElseThrow().element();
        if (ClaimComposition.assembly(name).equals(assembly)) {
          selected.add(name);
          selected.addAll(result.coOwners());
        }
      }
    }
    var composition =
        new ClaimComposition(acting.dimension(), acting.yields(), design.families().merges());
    var snapshot = WorldFaults.view(design.stored().snapshot());
    var comparisons = new TreeMap<Position, Comparison>();
    var findings = new ArrayList<Finding>();
    for (var at : projection.footprint()) {
      var content =
          snapshot
              .read(at)
              .orElseThrow(() ->
                  new Refusal(
                      "AE4407 Missing snapshot content in "
                          + acting.dimension()
                          + " at "
                          + at
                          + "."));
      var initial =
          new ClaimComposition.Initial(content, Optional.ofNullable(projection.applied().get(at)));
      var comparison =
          composition.compare(
              at, 0, assembly, selected, projection.rows().getOrDefault(at, List.of()), initial);
      comparisons.put(at, comparison);
      add(findings, at, comparison.issues());
    }
    var supports = new ClaimSupports(projection, design, comparisons);
    for (var comparison : comparisons.values()) {
      var at = comparison.row().at();
      if (!comparison.blocked()) {
        for (var issue : supports.check(composition, comparison.row())) {
          var message = "Planning " + assembly + ". " + issue.message();
          findings.add(new Finding(at, issue.element(), issue.code(), message, issue.blocking()));
        }
      }
    }
    var releases = selected.stream().filter(name -> !present.contains(name)).toList();
    return new ClaimPlan(
        assembly,
        comparisons,
        List.copyOf(selected),
        releases,
        roles(index, comparisons),
        findings);
  }

  /// Preserve the cell for sorting even when the message names several contenders.
  private static void add(
      List<Finding> findings, Position at, List<ClaimComposition.Issue> issues) {
    for (var issue : issues) {
      findings.add(
          new Finding(at, issue.element(), issue.code(), issue.message(), issue.blocking()));
    }
  }

  /// A role's identifier must mean the same thing to the current designs and the index, even when
  /// its only reference is a hidden contender.
  private static Map<String, Role> roles(IndexView index, Map<Position, Comparison> comparisons)
      throws Refusal {
    var roles = new TreeMap<String, Role>(CodePointOrder.INSTANCE);
    for (var comparison : comparisons.values()) {
      var row = comparison.row();
      var claims = new ArrayList<>(row.design());
      for (var side : List.of(row.before(), row.after())) {
        if (side.isEmpty()) continue;
        var state = side.orElseThrow();
        claims.addAll(state.claims());
        if (state.result().owner().isPresent()) {
          include(roles, index, state.result().owner().orElseThrow().role());
        }
      }
      for (var claim : claims) {
        if (claim.setter().owner().isPresent()) {
          include(roles, index, claim.setter().owner().orElseThrow().role());
        }
      }
    }
    return roles;
  }

  /// Reject incompatible declarations before a role can enter the plan table.
  private static void include(Map<String, Role> roles, IndexView index, Role role) throws Refusal {
    var name = role.name();
    var known = index.manifest().roles().get(name);
    var expected =
        known == null
            ? role
            : new Role(name, known.spatialClass(), known.scoped(), known.runningWater());
    if (!expected.equals(role)
        || !roles.getOrDefault(name, role).equals(role)
        || !ClaimFiles.validClass(role)) {
      throw new Refusal("AE4407 .ae-world/ownership/manifest.json inconsistent role " + name + ".");
    }
    roles.put(name, role);
  }
}
