package org.assemblyengine.engine.plan.cells;

import java.io.IOException;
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
import org.assemblyengine.engine.index.IndexRecord;
import org.assemblyengine.engine.index.IndexView;
import org.assemblyengine.engine.language.Headers;
import org.assemblyengine.engine.language.OpenedWorld;
import org.assemblyengine.engine.layout.WorldFormat;
import org.assemblyengine.engine.plan.cells.ClaimDesign.Refusal;
import org.assemblyengine.engine.plan.cells.ClaimEvidence.Contribution;
import org.assemblyengine.engine.plan.cells.ClaimEvidence.State;
import org.assemblyengine.engine.plan.core.WorldFaults;
import org.assemblyengine.engine.receipt.ReceiptIdentity;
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
  private EarlierClaims dependencies = new EarlierClaims();
  private final @Nullable CellPartners partners;
  private final SortedMap<String, ClaimDesign.Inputs> candidates =
      new TreeMap<>(CodePointOrder.INSTANCE);

  private ClaimCoverage(@Nullable CellPartners partners) {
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

  /// Keep one checked inventory and cumulative selection through candidate reads and placement.
  public static final class Planning {
    private final OpenedWorld acting;
    private final PlanningHistory history;
    private PlanningHistory.@Nullable Checked full;

    private Planning(OpenedWorld acting) throws IOException {
      this.acting = acting;
      history = PlanningHistory.open(acting);
    }

    /// The checked index for all dimensions, including permanent role and element declarations.
    public IndexView index() {
      return history.inventory().index();
    }

    /// A snapshot can predate a rollback anywhere in the world.
    public List<? extends ReceiptIdentity> sequence() {
      return history.inventory().receipts();
    }

    /// Saved solutions can ask for the entire ownership history.
    public List<StoredReceipt> full() throws IOException {
      var checked = full;
      if (checked != null) return checked.receipts();
      var replay = history.full();
      full = replay;
      return replay.receipts();
    }

    private PlanningHistory.Checked select(Set<Position> positions) throws IOException {
      var checked = full;
      return checked == null ? history.select(positions) : checked;
    }

    /// Placement may ask about floating cells beyond the design setters.
    public List<StoredReceipt> placement(Set<Position> positions) throws IOException {
      return select(positions).receipts();
    }

    /// Expand the checked history as the local and candidate designs reach new positions.
    public Projection project(List<OpenedWorld> views, ClaimDesign design, Reader reader)
        throws IOException {
      var coverage = prepare(views, acting, design);
      var states = history.inventory().states().getOrDefault(acting.dimension(), Map.of());
      var scoped = index().in(acting.dimension());
      var touched = coverage.previous(acting, scoped, liveRecords(scoped), states);
      return coverage.close(acting, views, touched, reader, this);
    }
  }

  /// Only a locked shared compile can use the inventory for discovery before replay.
  public static Planning planning(OpenedWorld acting) throws IOException {
    return new Planning(acting);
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
      throw new Refusal(
          "AE4407 .ae-world/format.json does not enable multiple assemblies. Run ae world inspect.");
    }
    return new ClaimCoverage(null).close(selected, views, touched, reader, null).rows();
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
    var coverage = prepare(views, acting, design);
    var scoped = index.in(acting.dimension());
    var live = liveRecords(scoped);
    var touched = coverage.previous(acting, scoped, live, states);
    coverage.dependencies = EarlierClaims.checked(acting, scoped, receipts, live, states);
    coverage.applied.putAll(states);
    return coverage.close(acting, views, touched, reader, null);
  }

  /// Index local setters and their support lookups before considering any foreign designs.
  private static ClaimCoverage prepare(
      List<OpenedWorld> views, OpenedWorld acting, ClaimDesign design) throws Refusal {
    if (!acting.features().contains(WorldFormat.SHARED_CLAIMS) || !views.contains(acting)) {
      throw new Refusal("AE4407 Expected the checked assembly.");
    }
    var partners =
        new CellPartners(design.stored().registry(), WorldFaults.view(design.stored().snapshot()));
    var coverage = new ClaimCoverage(partners);
    coverage.candidates.put(acting.assembly(), design.inputs());
    coverage.index(CellPlanner.claims(acting, design));
    return coverage;
  }

  /// Only surviving numerical records can still supply earlier unit and support evidence.
  static List<IndexRecord> liveRecords(IndexView scoped) {
    return scoped.chunks().values().stream()
        .flatMap(List::stream)
        .filter(IndexRecord::isLive)
        .toList();
  }

  /// Applied claims are indexed by position alone. A present header cannot exclude them.
  private Set<Position> previous(
      OpenedWorld acting, IndexView index, List<IndexRecord> live, Map<Position, State> states)
      throws Refusal {
    var touched = new TreeSet<>(setters.keySet());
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
      for (var claim : state.claims()) {
        if (claim.setter().name().startsWith(prefix)) touched.add(at);
        indexSupports(at, claim);
      }
    }
    return touched;
  }

  /// Each new position may admit an assembly skipped in an earlier pass. Retain the complete
  /// candidate until the footprint closes so an earlier assembly can also supply contenders.
  private Projection close(
      OpenedWorld acting,
      List<OpenedWorld> views,
      Set<Position> touched,
      Reader reader,
      @Nullable Planning planning)
      throws IOException {
    var local = header(acting);
    var rows = new TreeMap<Position, List<Contribution>>();
    var pending = new TreeSet<>(touched);
    var seen = new TreeSet<>(touched);
    var unchecked = new ArrayList<>(views);
    if (planning != null && pending.isEmpty()) verify(planning, pending);
    while (!pending.isEmpty()) {
      if (planning != null) verify(planning, pending);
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
          if (partners != null) partners.originalDependencies(at, state.original(), next);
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

  /// The inventory supplies reverse support lookups. Only replayed states can supply the actual
  /// comparison, including any earlier units that a newly reached support brings into scope.
  private void verify(Planning planning, Set<Position> pending) throws IOException {
    var checked = planning.select(pending);
    if (applied.size() == checked.states().size()) return;
    applied.putAll(checked.states());
    var acting = planning.acting;
    var scoped = planning.index().in(acting.dimension());
    dependencies =
        EarlierClaims.checked(acting, scoped, checked.receipts(), liveRecords(scoped), applied);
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
