package org.assemblyengine.engine.plan.cells;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.TreeSet;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.index.IndexView;
import org.assemblyengine.engine.language.AssemblyCommands;
import org.assemblyengine.engine.language.OpenedWorld;
import org.assemblyengine.engine.plan.cells.ClaimComposition.Comparison;
import org.assemblyengine.engine.plan.cells.ClaimDesign.Refusal;
import org.assemblyengine.engine.plan.cells.ClaimEvidence.PlanRow;
import org.assemblyengine.engine.plan.compose.PlanCell;
import org.assemblyengine.engine.plan.compose.PlanCell.Role;
import org.assemblyengine.engine.plan.compose.WriteCell;
import org.assemblyengine.engine.plan.core.ContentEquality;
import org.assemblyengine.engine.plan.core.WorldFaults;
import org.assemblyengine.engine.plan.directory.Staging;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.sync.protocol.Registry;
import org.jspecify.annotations.Nullable;

/// The checked comparison of the locked footprint. The local placement is still responsible for
/// ordinary findings. These rows describe the proposed shared states.
public final class ClaimPlan {
  /// Keep a position even for a warning that refers to an unchanged or hidden claim.
  public record Finding(
      Position at, String element, String code, String message, boolean blocking) {}

  private final List<PlanRow> rows;
  private final @Nullable Staging staging;
  private final OpenedWorld acting;
  private final List<PlanCell> cells;
  private final List<String> selected;
  private final List<String> releases;
  private final Deletions deletions;
  private final Map<String, Role> roles;
  private final List<Finding> findings;

  /// Validate the complete proposed rows before exposing them to review.
  private ClaimPlan(
      OpenedWorld acting,
      SortedMap<Position, Comparison> comparisons,
      List<String> selected,
      List<String> releases,
      Map<String, Role> roles,
      List<Finding> findings) {
    this.acting = acting;
    staging = null;
    rows =
        ClaimFiles.checkPlan(
            acting.assembly(), comparisons.values().stream().map(Comparison::row).toList());
    cells = comparisons.values().stream().flatMap(c -> SharedCells.cell(c).stream()).toList();
    this.selected = selected;
    this.releases = releases;
    deletions = deletions(comparisons, releases);
    this.roles = Map.copyOf(roles);
    this.findings =
        findings.stream()
            .sorted(
                Comparator.comparing(Finding::at)
                    .thenComparing(Finding::element, CodePointOrder.INSTANCE))
            .toList();
  }

  /// Keep the original diagnostics and cells when projecting one comparison into stages.
  private ClaimPlan(ClaimPlan source, Staging split, List<PlanRow> rows) {
    acting = source.acting;
    staging = split;
    this.rows = ClaimFiles.checkPlan(acting.assembly(), rows);
    cells = source.cells;
    selected = source.selected;
    releases = source.releases;
    deletions = source.deletions;
    roles = source.roles;
    findings = source.findings;
  }

  /// The split is computed from the shared writes, including foreign winners and restores.
  public ClaimPlan staged(Staging split, List<List<WriteCell>> units, Registry registry)
      throws Refusal {
    try {
      return new ClaimPlan(
          this,
          split,
          ClaimStages.partition(
              acting.assembly(), rows, cells, units, split, registry, Integer.MAX_VALUE));
    } catch (IllegalArgumentException invalid) {
      throw new Refusal("AE4407 " + invalid.getMessage());
    }
  }

  /// The same boundaries govern the write order and the claim rows.
  public Optional<Staging> staging() {
    return Optional.ofNullable(staging);
  }

  /// Include empty lookups, unchanged contenders and support reads in the stages that need them.
  public List<PlanRow> rows() {
    return rows;
  }

  /// The captured identity and full names are already qualified under the world lock.
  public OpenedWorld acting() {
    return acting;
  }

  /// Only changes to the visible content or owner require a transaction cell.
  public List<PlanCell> cells() {
    return cells;
  }

  /// Keep the entire comparison, including empty reads, in the hashed plan.
  public byte[] bytes() {
    var identity = new ClaimFiles.Identity(acting.world(), acting.dimension(), acting.features());
    return ClaimFiles.writePlan(identity, acting.assembly(), roles, rows);
  }

  /// Full names whose contributions this plan replaces.
  public List<String> selected() {
    return selected;
  }

  /// Full names whose elements have disappeared, including hidden and ownerless claims.
  public List<String> releases() {
    return releases;
  }

  /// Count a position once per deleted visible element, before staging can repeat a read.
  public SortedMap<String, Integer> takeOuts() {
    return deletions.counts();
  }

  /// The local finding pass needs the checked result, including an equal original.
  public Set<Position> restored() {
    return deletions.restored();
  }

  /// Review counts cover block changes. The finding pass also needs equal originals.
  private record Deletions(SortedMap<String, Integer> counts, Set<Position> restored) {}

  /// Only the applied visible result can establish a removal. A new design can also replace a
  /// block, but the review treats that as an ordinary write.
  private static Deletions deletions(
      SortedMap<Position, Comparison> comparisons, List<String> releases) {
    var counts = new TreeMap<String, Integer>(CodePointOrder.INSTANCE);
    var restored = new TreeSet<Position>();
    var deleted = new TreeSet<String>(CodePointOrder.INSTANCE);
    deleted.addAll(releases);
    for (var comparison : comparisons.values()) {
      var row = comparison.row();
      if (row.before().equals(row.after()) || row.before().isEmpty()) continue;
      var before = row.before().orElseThrow();
      var visible = before.result().content();
      if (!visible.equals(comparison.snapshot())
          && ContentEquality.gameChange(comparison.snapshot(), visible)
              == ContentEquality.GameChange.NONE) continue;
      boolean original = row.after().isEmpty() || row.after().orElseThrow().claims().isEmpty();
      boolean placement = row.after().filter(ClaimPlan::newPlacement).isPresent();
      for (var name : before.visibleSetters()) {
        if (!deleted.contains(name)) continue;
        if (original || comparison.writes()) restored.add(row.at());
        if (comparison.writes() && !placement) counts.merge(name, 1, Integer::sum);
      }
    }
    return new Deletions(Collections.unmodifiableSortedMap(counts), Set.copyOf(restored));
  }

  /// Only a newly placed winner or share makes the change an ordinary write.
  private static boolean newPlacement(ClaimEvidence.State state) {
    var visible = state.visibleSetters();
    return state.claims().stream()
        .anyMatch(claim -> claim.source().isEmpty() && visible.contains(claim.setter().name()));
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
    var scope = new ClaimComposition.Selection(assembly, selected);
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
          composition.compare(at, 0, scope, projection.rows().getOrDefault(at, List.of()), initial);
      comparisons.put(at, comparison);
      add(findings, at, comparison.issues(), assembly);
    }
    var supports = new ClaimSupports(projection, design, comparisons);
    var partners = new CellPartners(design.stored().registry(), snapshot);
    for (var comparison : comparisons.values()) {
      var at = comparison.row().at();
      if (!comparison.blocked()) {
        checkPartners(acting.dimension(), scope, comparison, comparisons, partners, findings);
        for (var issue : supports.check(composition, comparison.row())) {
          var message = "Planning " + assembly + ". " + issue.message();
          findings.add(new Finding(at, issue.element(), issue.code(), message, issue.blocking()));
        }
      }
    }
    var releases = selected.stream().filter(name -> !present.contains(name)).toList();
    return new ClaimPlan(
        acting, comparisons, List.copyOf(selected), releases, roles(index, comparisons), findings);
  }

  /// A change to either half must agree with the final built partner, including any restored
  /// original or foreign winner. Attribute a release to the local name that caused it.
  private static void checkPartners(
      String dimension,
      ClaimComposition.Selection scope,
      Comparison comparison,
      Map<Position, Comparison> comparisons,
      CellPartners partners,
      List<Finding> findings) {
    var row = comparison.row();
    if (row.before().equals(row.after())) return;
    var at = row.at();
    if (!partners.leavesHalf(
        at,
        comparison.snapshot(),
        comparison.built(),
        next ->
            Optional.ofNullable(comparisons.get(next))
                .filter(Comparison::writes)
                .map(Comparison::built))) {
      return;
    }
    var name =
        row.design().stream()
            .map(claim -> claim.setter().name())
            .filter(scope.names()::contains)
            .findFirst()
            .orElseGet(() -> releasedName(row, scope));
    findings.add(
        new Finding(
            at,
            name,
            Code.PLAN_CELLS.text(),
            "The cells of "
                + name
                + " cannot be planned in "
                + dimension
                + " at "
                + at
                + ". "
                + Cause.LONE_HALF.text()
                + ".",
            true));
  }

  /// A removed hidden claim or ownerless clear can also expose an incomplete pair.
  private static String releasedName(PlanRow row, ClaimComposition.Selection scope) {
    var before = row.before().orElseThrow();
    if (before.legacy().isPresent()) return before.result().owner().orElseThrow().element();
    return before.claims().stream()
        .map(claim -> claim.setter().name())
        .filter(scope.names()::contains)
        .findFirst()
        .orElseThrow();
  }

  /// Preserve the cell for sorting even when the message names several contenders.
  private static void add(
      List<Finding> findings, Position at, List<ClaimComposition.Issue> issues, String assembly) {
    for (var issue : issues) {
      var message =
          switch (issue.code()) {
            case "AE4401" -> issue.message() + " Run " + AssemblyCommands.plan(assembly) + ".";
            case "AE4402" ->
                issue.message() + " If the plan is ready, run " + AssemblyCommands.APPLY + ".";
            default -> issue.message();
          };
      findings.add(new Finding(at, issue.element(), issue.code(), message, issue.blocking()));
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
    checkRole(index, role);
    if (!roles.getOrDefault(role.name(), role).equals(role)) throw inconsistentRole(role.name());
    roles.put(role.name(), role);
  }

  /// An unrelated receipt can introduce a declaration even when it touches none of the plan rows.
  static void checkRole(IndexView index, Role role) throws Refusal {
    var name = role.name();
    var known = index.manifest().roles().get(name);
    var expected =
        known == null
            ? role
            : new Role(name, known.spatialClass(), known.scoped(), known.runningWater());
    if (!expected.equals(role) || !ClaimFiles.validClass(role)) throw inconsistentRole(name);
  }

  private static Refusal inconsistentRole(String name) {
    return new Refusal("AE4407 .ae-world/ownership/manifest.json inconsistent role " + name + ".");
  }
}
