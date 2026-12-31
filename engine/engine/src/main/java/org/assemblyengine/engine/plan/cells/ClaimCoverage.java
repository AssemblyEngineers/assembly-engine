package org.assemblyengine.engine.plan.cells;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.TreeSet;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.engine.command.DigestPrefix;
import org.assemblyengine.engine.index.IndexRecord;
import org.assemblyengine.engine.index.IndexView;
import org.assemblyengine.engine.language.Headers;
import org.assemblyengine.engine.language.OpenedWorld;
import org.assemblyengine.engine.layout.WorldFormat;
import org.assemblyengine.engine.plan.Planner;
import org.assemblyengine.engine.plan.cells.ClaimDesign.Refusal;
import org.assemblyengine.engine.plan.cells.ClaimEvidence.Contribution;
import org.assemblyengine.engine.plan.cells.ClaimEvidence.State;
import org.assemblyengine.engine.plan.core.WorldFaults;
import org.assemblyengine.engine.receipt.StoredReceipt;
import org.assemblyengine.engine.space.CellTree;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.world.Coordinates;
import org.jspecify.annotations.Nullable;

/// Close an affected footprint over finished designs and applied evidence under the world lock.
public final class ClaimCoverage {
  private final Map<Position, List<DesignClaims.Checked>> setters = new TreeMap<>();
  private final Map<Position, List<Position>> dependents = new TreeMap<>();
  private final Map<Position, State> applied = new TreeMap<>();
  private final Map<Position, List<IndexRecord>> earlier = new TreeMap<>();
  private final EarlierClaims dependencies;
  private final @Nullable CellPartners partners;
  private final SortedMap<String, ClaimDesign.Inputs> candidates =
      new TreeMap<>(CodePointOrder.INSTANCE);

  private ClaimCoverage(EarlierClaims dependencies, @Nullable CellPartners partners) {
    this.dependencies = dependencies;
    this.partners = partners;
  }

  /// Keep empty lookups and empty candidates for rechecking independently of the plan rows.
  public static final class Projection {
    private final OpenedWorld acting;
    private final List<Position> footprint;
    private final SortedMap<String, ClaimDesign.Inputs> candidates;
    private final SortedMap<Position, List<Contribution>> rows;
    private final SortedMap<Position, State> applied;
    private final SortedMap<Position, List<IndexRecord>> earlier;
    private final SortedMap<Position, List<DesignClaims.Checked>> setters;
    private final Map<Position, Set<Position>> supports = new TreeMap<>();

    /// Preserve evidence only at positions reached by the completed comparison.
    private Projection(
        OpenedWorld acting,
        Set<Position> seen,
        ClaimCoverage coverage,
        SortedMap<Position, List<Contribution>> rows) {
      this.acting = acting;
      footprint = List.copyOf(seen);
      candidates = Collections.unmodifiableSortedMap(coverage.candidates);
      this.rows = Collections.unmodifiableSortedMap(rows);
      applied = selected(seen, coverage.applied);
      earlier = selected(seen, coverage.earlier);
      setters = selected(seen, coverage.setters);
      for (var at : earlier.keySet()) {
        supports.put(at, Set.copyOf(coverage.dependencies.supports(at)));
      }
    }

    /// The footprint also records positions absent from the selected map.
    private static <T> SortedMap<Position, T> selected(Set<Position> seen, Map<Position, T> all) {
      var selected = new TreeMap<Position, T>();
      for (var at : seen) {
        if (all.containsKey(at)) selected.put(at, all.get(at));
      }
      return Collections.unmodifiableSortedMap(selected);
    }

    /// The same locked identity that determined the candidate dimension and assembly.
    OpenedWorld acting() {
      return acting;
    }

    /// The complete set of positions, including positions that supplied no claim.
    public List<Position> footprint() {
      return footprint;
    }

    /// Fingerprints of the acting assembly and each admitted foreign design.
    public SortedMap<String, ClaimDesign.Inputs> candidates() {
      return candidates;
    }

    SortedMap<Position, List<Contribution>> rows() {
      return rows;
    }

    /// Keep the exact conditions that produced the current design's support positions.
    List<DesignClaims.Checked> setters(Position at) {
      return setters.getOrDefault(at, List.of());
    }

    /// Earlier requests can prove a dependency without proving the precise condition.
    Set<Position> earlierSupports(Position at) {
      return supports.getOrDefault(at, Set.of());
    }

    SortedMap<Position, State> applied() {
      return applied;
    }

    SortedMap<Position, List<IndexRecord>> earlier() {
      return earlier;
    }
  }

  /// A candidate alone is allowed to trigger a design capture and lowering.
  @FunctionalInterface
  public interface Reader {
    /// Supply the checked inputs for this assembly, including the saved solution verdict.
    ClaimDesign read(OpenedWorld view) throws IOException;
  }

  /// Start each check from disk, including when the preceding check found no contributors.
  static SortedMap<Position, List<Contribution>> read(
      Path root, String acting, Set<Position> touched, DigestPrefix snapshot, DigestPrefix registry)
      throws IOException {
    return read(
        OpenedWorld.readAll(root),
        acting,
        touched,
        view -> Planner.readClaimDesign(view, snapshot, registry));
  }

  /// Read only candidates, then discard the headers and all unrelated design evidence.
  static SortedMap<Position, List<Contribution>> read(
      List<OpenedWorld> views, String acting, Set<Position> touched, Reader reader)
      throws IOException {
    var selected =
        views.stream()
            .filter(view -> view.assembly().equals(acting))
            .findFirst()
            .orElseThrow(() -> new Refusal("AE4407 Missing assembly " + acting + "."));
    if (!selected.features().contains(WorldFormat.SHARED_CLAIMS)) {
      throw new Refusal("AE4407 Expected shared_claims in .ae-world/format.json.");
    }
    return new ClaimCoverage(new EarlierClaims(), null)
        .close(selected, views, touched, reader)
        .rows();
  }

  /// Verify the complete claim history under the planner's world lock before selecting positions.
  public static Projection project(
      List<OpenedWorld> views,
      OpenedWorld acting,
      ClaimDesign design,
      IndexView index,
      List<StoredReceipt> receipts,
      Reader reader)
      throws IOException {
    var states = ClaimHistory.read(acting, index, receipts);
    return project(views, acting, design, index, receipts, states, reader);
  }

  /// Seed from every local setter, including hidden and unchanged placements, and previous claims.
  static Projection project(
      List<OpenedWorld> views,
      OpenedWorld acting,
      ClaimDesign design,
      IndexView index,
      List<StoredReceipt> receipts,
      Map<Position, State> states,
      Reader reader)
      throws IOException {
    if (!acting.features().contains(WorldFormat.SHARED_CLAIMS) || !views.contains(acting)) {
      throw new Refusal("AE4407 Expected the checked shared assembly.");
    }
    var scoped = index.in(acting.dimension());
    var live =
        scoped.chunks().values().stream()
            .flatMap(List::stream)
            .filter(IndexRecord::isLive)
            .toList();
    var incomplete =
        live.stream()
            .filter(record -> {
              var state = states.get(Coordinates.fromSync(record.position()));
              return state != null && state.legacy().isPresent();
            })
            .toList();
    var partners =
        new CellPartners(design.stored().registry(), WorldFaults.view(design.stored().snapshot()));
    var coverage =
        new ClaimCoverage(EarlierClaims.checked(acting, scoped, receipts, incomplete), partners);
    var local = CellPlanner.claims(acting, design);
    coverage.candidates.put(acting.assembly(), design.inputs());
    coverage.index(local);
    var touched = new TreeSet<>(local.keySet());
    coverage.previous(acting, scoped, live, states, touched);
    return coverage.close(acting, views, touched, reader);
  }

  /// Applied claims are indexed by position alone. A present header cannot exclude them.
  private void previous(
      OpenedWorld acting,
      IndexView index,
      List<IndexRecord> live,
      Map<Position, State> states,
      Set<Position> touched)
      throws Refusal {
    var prefix = acting.assembly() + ".";
    var names =
        index.manifest().elements().keySet().stream().filter(n -> n.startsWith(prefix)).toList();
    var ids = index.elementIds(names);
    for (var record : live) {
      var at = Coordinates.fromSync(record.position());
      earlier.computeIfAbsent(at, _ -> new ArrayList<>()).add(record);
      if (record.heldBy(ids)) touched.add(at);
    }
    earlier.replaceAll((_, records) -> List.copyOf(records));
    for (var entry : states.entrySet()) {
      var at = entry.getKey();
      var state = entry.getValue();
      state.checkRecorded(at);
      if (state.legacy().isPresent() && !earlier.containsKey(at)) {
        throw new Refusal("AE4407 Missing earlier ownership evidence at " + at + ".");
      }
      applied.put(at, state);
      for (var claim : state.claims()) {
        if (claim.setter().name().startsWith(prefix)) touched.add(at);
        indexSupports(at, claim);
      }
    }
  }

  /// Each new position may admit an assembly skipped in an earlier pass. Retain the complete
  /// candidate until the footprint closes so an earlier assembly can also supply contenders.
  private Projection close(
      OpenedWorld acting, List<OpenedWorld> views, Set<Position> touched, Reader reader)
      throws IOException {
    var local = header(acting);
    var rows = new TreeMap<Position, List<Contribution>>();
    var pending = new TreeSet<>(touched);
    var seen = new TreeSet<>(touched);
    var unchecked = new ArrayList<>(views);
    while (!pending.isEmpty()) {
      var cells = new CellTree(List.copyOf(pending));
      var candidates = unchecked.iterator();
      while (candidates.hasNext()) {
        var view = candidates.next();
        if (!ClaimCandidates.includes(local, header(view), cells)) continue;
        candidates.remove();
        var design = reader.read(view);
        this.candidates.put(view.assembly(), design.inputs());
        index(CellPlanner.claims(view, design));
      }
      var next = new TreeSet<Position>();
      for (var at : pending) {
        if (partners != null) partners.snapshotPartner(at).ifPresent(next::add);
        dependencies.extend(at, next);
        next.addAll(dependents.getOrDefault(at, List.of()));
        var state = applied.get(at);
        if (state != null) {
          if (partners != null) partners.partner(at, state.original()).ifPresent(next::add);
          for (var claim : state.claims()) extend(next, claim);
        }
        for (var setter : setters.getOrDefault(at, List.of())) {
          var claim = setter.relevant();
          rows.computeIfAbsent(at, _ -> new ArrayList<>()).add(claim);
          extend(next, claim);
        }
      }
      next.removeAll(seen);
      seen.addAll(next);
      pending = next;
    }
    rows.replaceAll((_, claims) ->
        claims.stream()
            .sorted(Comparator.comparing(claim -> claim.setter().name(), CodePointOrder.INSTANCE))
            .toList());
    return new Projection(acting, seen, this, rows);
  }

  private static void extend(Set<Position> next, Contribution claim) {
    next.addAll(claim.unit());
    next.addAll(claim.supports());
  }

  /// A support lookup first discovers the dependent position, then visits all of its setters.
  private void index(Map<Position, List<DesignClaims.Checked>> claims) {
    claims.forEach((at, contributions) -> {
      setters.computeIfAbsent(at, _ -> new ArrayList<>()).addAll(contributions);
      for (var checked : contributions) {
        indexSupports(at, checked.claim());
      }
    });
  }

  private void indexSupports(Position at, Contribution claim) {
    for (var support : claim.supports()) {
      dependents.computeIfAbsent(support, _ -> new ArrayList<>()).add(at);
    }
  }

  static Headers.Assembly header(OpenedWorld view) {
    return new Headers.Assembly(view.assembly(), view.dimension(), view.bounds());
  }
}
