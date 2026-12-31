package org.assemblyengine.engine.plan.cells;

import static org.assemblyengine.world.Coordinates.BOTTOM_UP;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.SortedMap;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Function;
import java.util.function.Supplier;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.EngineFault;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.editor.DesignCells;
import org.assemblyengine.engine.editor.DesignRecipe;
import org.assemblyengine.engine.language.OpenedWorld;
import org.assemblyengine.engine.language.Site;
import org.assemblyengine.engine.language.SiteCheck;
import org.assemblyengine.engine.plan.compose.Composition;
import org.assemblyengine.engine.plan.compose.Composition.Block;
import org.assemblyengine.engine.plan.compose.Composition.Outcome;
import org.assemblyengine.engine.plan.compose.Composition.Setter;
import org.assemblyengine.engine.plan.compose.ConfirmCell;
import org.assemblyengine.engine.plan.compose.ConflictCell;
import org.assemblyengine.engine.plan.compose.Lowered;
import org.assemblyengine.engine.plan.compose.PartPayloads;
import org.assemblyengine.engine.plan.compose.PlanCell;
import org.assemblyengine.engine.plan.compose.PlanCell.Air;
import org.assemblyengine.engine.plan.compose.WriteCell;
import org.assemblyengine.engine.plan.core.Conditions;
import org.assemblyengine.engine.plan.core.ContentEquality;
import org.assemblyengine.engine.plan.core.FamilyDeclarations;
import org.assemblyengine.engine.plan.core.Reports;
import org.assemblyengine.engine.plan.core.Rules;
import org.assemblyengine.engine.plan.core.WorldFaults;
import org.assemblyengine.engine.plan.element.Digests;
import org.assemblyengine.engine.plan.element.ElementBlock;
import org.assemblyengine.engine.plan.element.SettingRefusals;
import org.assemblyengine.engine.space.Boxes;
import org.assemblyengine.extension.api.report.Report;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Equality;
import org.assemblyengine.sync.protocol.Registry;
import org.assemblyengine.world.snapshot.SnapshotTiles;
import org.assemblyengine.world.snapshot.SnapshotView;

/// Plans a site's writes, confirms and conflicts against a stored snapshot and registry dump. A
/// `cells` element starts with the block's default state. For a two-cell block, its columns
/// alternate the default and partner states from the bottom up. Extension parts supply explicit
/// properties over registry defaults and may override declared fields in a block entity's default
/// payload.
///
/// [Composition] resolves only shared cells, using the sparse cells from lowering and the
/// intersections of `cells` boxes. Only setters with the highest standing can contend. If they
/// cannot share the cell, each gets `AE3004` and the plan records a conflict. Placement holds
/// elements with conflicts or `AE5001` causes out of the writes and confirms. The original
/// composition remains available for inspecting the design.
///
/// [CellPrediction] adjusts content for connections, posts and leaf distance before comparison. A
/// changed cell records the snapshot and planned content. Planned air is serialized as a `clear`. A
/// cell that matches under the block families' masks is already in place and appears in the plan
/// only as a `confirm` for an adopting `cells` element.
///
/// The `AE5007` warning means a non-adopting element sets no cells (`sets_no_cells`) or all its
/// cells are already in place (`nothing_written`). A kind that declares it sets no cells is exempt
/// from `sets_no_cells`.
public final class CellPlanner {
  /// The result of placing and checking a site's cells.
  ///
  /// @param cells proposed writes, from the bottom up
  /// @param confirms adopted cells already in place, from the bottom up
  /// @param conflicts cells whose highest-standing contenders conflict, from the bottom up
  /// @param findings diagnostics in [SiteCheck#orderedByMessage(List)] order
  /// @param reports report file bytes by plan path in code point order, empty when no contributor
  ///   ran
  /// @param floating the cells of each component the plan leaves newly floating, whatever its
  ///   finding, each from the bottom up and the components in the order of their lowest cells
  public record Planned(
      List<WriteCell> cells,
      List<ConfirmCell> confirms,
      List<ConflictCell> conflicts,
      List<Finding> findings,
      SortedMap<String, byte[]> reports,
      List<List<Position>> floating) {
    /// Copies the cells, the findings, the report files and the floating components.
    public Planned {
      cells = List.copyOf(cells);
      confirms = List.copyOf(confirms);
      conflicts = List.copyOf(conflicts);
      findings = List.copyOf(findings);
      floating = floating.stream().map(List::copyOf).toList();

      var copy = new TreeMap<String, byte[]>(CodePointOrder.INSTANCE);
      copy.putAll(reports);
      reports = Collections.unmodifiableSortedMap(copy);
    }
  }

  /// The result of one placement pass with a fixed set of held elements.
  ///
  /// @param cells the write cells of the elements that are not held
  /// @param confirms the confirm cells of the elements that are not held
  /// @param findings the lowering and planning findings for this round
  /// @param claiming elements whose proposed writes hit another scoped role's active claim
  /// @param writers source attribution parallel to `cells`, including unowned writes
  record Round(
      List<WriteCell> cells,
      List<ConfirmCell> confirms,
      List<Finding> findings,
      SortedSet<String> claiming,
      List<Writer> writers) {}

  /// The source element of a write and the location for its findings.
  public record Writer(String name, Place place) {}

  /// Component declarations evaluated after composition.
  ///
  /// @param conditions the terminal-seam and captured-support conditions
  /// @param rules the rules, which the plan runs after the conditions
  /// @param reports the report contributors, which the plan calls last
  public record Declared(Conditions conditions, Rules rules, Reports reports) {}

  /// The site to plan.
  ///
  /// @param site the compiled site
  /// @param lowered the settled results of the site's extension elements
  /// @param claimed proposed scoped writes for which the index holds a competing active claim. An
  ///   element that would write one of those cells gets `claimed`.
  public record SiteInput(Site site, List<Lowered> lowered, Set<Position> claimed) {
    /// Copies the lowered elements and the claimed cells.
    public SiteInput {
      lowered = List.copyOf(lowered);
      claimed = Set.copyOf(claimed);
    }

    /// Starts with no competing claims for preliminary placement, before the index is read.
    public SiteInput(Site site, List<Lowered> lowered) {
      this(site, lowered, Set.of());
    }
  }

  /// The stored world the cells are planned against.
  ///
  /// @param snapshot the stored or tiled snapshot, which gives the content of the cells
  /// @param registry the registry dump
  public record Stored(SnapshotTiles snapshot, Registry registry) {}

  private final SiteInput input;
  private final Stored stored;
  private final FamilyDeclarations families;
  private final Conditions conditions;
  private final Registry registry;
  private final Map<String, String> payloads;
  private final PartPayloads partPayloads;
  private final Equality equality;
  private final SnapshotView view;

  /// The `cells` elements eligible to set cells because they own `core:base`.
  private final List<Site.Element> elements;

  /// Shared-cell outcomes, computed before placement checks can hold any setters.
  private final Composition composition;

  /// Setters that pass initial placement checks and can supply content for neighbor prediction.
  private final SettingElements setting;

  private final CellPrediction prediction;
  private final CellFindings cellFindings;
  private final SpanFindings spanFindings;

  /// Predict each setter's content from its own design, retaining even the setters that lost local
  /// composition. A placement round would discard these along with unchanged cells.
  static Map<Position, List<ClaimEvidence.Contribution>> claims(
      OpenedWorld view, ClaimDesign design, Set<Position> touched) throws ClaimDesign.Refusal {
    var planner =
        new CellPlanner(design.input(), design.stored(), design.families(), design.conditions());
    var causes = new TreeMap<String, List<Cause>>(CodePointOrder.INSTANCE);
    var places = new TreeMap<String, Place.Position>(CodePointOrder.INSTANCE);
    var composed = Lowered.composed(design.input().lowered());
    planner.findSettingElements(planner.elements, composed, causes, places);
    return new DesignClaims(
            view, planner.composition, planner.prediction, planner.conditions, touched)
        .collect(planner.elements, composed, causes);
  }

  /// A planner of one site's elements against what the snapshot and the registry dump give.
  private CellPlanner(
      SiteInput input, Stored stored, FamilyDeclarations families, Conditions conditions) {
    this.input = input;
    this.stored = stored;
    this.families = families;
    this.conditions = conditions;
    Site site = input.site();
    this.registry = stored.registry();
    this.payloads = families.payloads();
    this.equality = new Equality(families.masks());
    this.view = WorldFaults.view(stored.snapshot());
    this.elements = site.setting();
    this.partPayloads = new PartPayloads(registry, families.payloads(), families.designSets());
    this.composition =
        Composition.of(
            registry,
            families.payloads(),
            families.merges(),
            elements,
            Lowered.composed(input.lowered()),
            partPayloads);
    this.setting = new SettingElements(composition);
    this.prediction = new CellPrediction(registry, families, view, setting);
    this.cellFindings =
        new CellFindings(
            prediction,
            setting,
            conditions,
            Rules.NONE,
            new Digests(List.of(), Map.of()),
            new SettingRefusals());
    this.spanFindings = new SpanFindings(setting);
  }

  /// Plans the site's cells against the stored snapshot, then evaluates rules and reports.
  ///
  /// @param input the site, settled extension results and competing claims
  /// @param stored the stored snapshot and registry dump the cells are planned against
  /// @param families block pack family declarations used for composition, prediction and comparison
  /// @param declared conditions, rules and report contributors
  public static Planned plan(
      SiteInput input, Stored stored, FamilyDeclarations families, Declared declared) {
    return place(input, stored, families, declared.conditions())
        .evaluatePlan(declared.rules(), declared.reports());
  }

  /// The plan and a design view reconstructed on demand from the captured composition.
  ///
  /// @param planned the proposed writes, confirms, conflicts, findings and reports
  /// @param design the complete design view, including cells held out of the proposed writes
  /// @param view the captured world, retained for ordering the writes
  /// @param writerOf locates the element that produced a composed write, including unowned clears
  public record Designed(
      Planned planned,
      Supplier<DesignCells> design,
      SnapshotView view,
      Function<WriteCell, Writer> writerOf) {}

  /// Plans the cells as [#plan(SiteInput, Stored, FamilyDeclarations, Declared)] does and gives the
  /// design cells beside the plan.
  public static Designed planWithDesign(
      SiteInput input, Stored stored, FamilyDeclarations families, Declared declared) {
    return place(input, stored, families, declared.conditions())
        .evaluate(declared.rules(), declared.reports());
  }

  /// Places the cells and checks physical constraints and declared conditions before running any
  /// rule or report contributor. The resulting writes and confirms locate the index records to
  /// read, and the findings and design remain available if that read refuses.
  public static Placement place(
      SiteInput input, Stored stored, FamilyDeclarations families, Conditions conditions) {
    return new CellPlanner(input, stored, families, conditions).place();
  }

  /// The composed cells and held elements of one placement. Rules and report contributors see this
  /// placement's cells without changing them or which elements are held.
  public final class Placement {
    private final Round round;
    private final Set<String> held;
    private final Set<String> failed;
    private final Map<String, Place.Position> places;
    private final List<CellFindings.Afloat> afloat;
    private final Planned preliminary;
    // The cells [#withBuilt] was given, kept so that placing again judges by them too.
    private final Set<Position> built;

    /// Takes ownership of the completed round and its attribution for read-only evaluation.
    private Placement(
        Round round,
        Set<String> held,
        Set<String> failed,
        Map<String, Place.Position> places,
        List<CellFindings.Afloat> afloat,
        Planned preliminary,
        Set<Position> built) {
      this.round = round;
      this.held = held;
      this.failed = failed;
      this.places = places;
      this.afloat = afloat;
      this.preliminary = preliminary;
      this.built = built;
    }

    /// The ordered cells and findings available before evaluating rules and reports. Until
    /// [#withBuilt] says which cells are the design's by the ownership index, a floating component
    /// is judged as though the index held none.
    public Planned preliminary() {
      return preliminary;
    }

    /// The cells of floating components that were held up before the plan and that no element
    /// writes or confirms: the ones whose owner only the ownership index can name.
    public Set<Position> floatingUnplanned() {
      var cells = new TreeSet<Position>(BOTTOM_UP);
      afloat.forEach(component -> cells.addAll(component.others()));
      return Collections.unmodifiableSet(cells);
    }

    /// Of the cells asked about, those that one of the elements named takes, whether the plan
    /// writes the cell, confirms it or leaves it in place: the element is not held out of the plan,
    /// and the cell is planned with its content or it co-owns the cell.
    public Set<Position> takenBy(Set<String> names, Collection<Position> asked) {
      var staying = new TreeSet<String>(CodePointOrder.INSTANCE);
      staying.addAll(names);
      staying.removeAll(held);
      List<Site.Element> boxes =
          elements.stream().filter(element -> staying.contains(element.name())).toList();
      List<Lowered.Composed> lowered =
          Lowered.composed(input.lowered()).stream()
              .filter(element -> staying.contains(element.element().name()))
              .toList();

      var taken = new TreeSet<Position>(BOTTOM_UP);
      for (Position at : asked) {
        boolean takes =
            switch (composition.shared().get(at)) {
              case null ->
                  boxes.stream().anyMatch(element -> Boxes.contains(element.box(), new Box(at, at)))
                      || lowered.stream().anyMatch(element -> element.cells().containsKey(at));
              // No cell whose source or co-owner is held is written or confirmed.
              case Outcome.Won won ->
                  !held.contains(won.source().name())
                      && won.coOwners().stream().noneMatch(held::contains)
                      && (staying.contains(won.source().name())
                          || won.coOwners().stream().anyMatch(staying::contains)
                          || staying.stream().anyMatch(name -> composition.alike(at, name)));
              case Outcome.Conflict _ -> false;
            };
        if (takes) {
          taken.add(at);
        }
      }
      return Collections.unmodifiableSet(taken);
    }

    /// Judges the floating components again, taking the cells given as the design's. A cell the
    /// plan writes for no element stays nobody's, since the write ends what the index recorded.
    public Placement withBuilt(Set<Position> built) {
      if (built.isEmpty()) {
        return this;
      }
      var kept = new TreeSet<Position>(BOTTOM_UP);
      kept.addAll(built);
      round.cells().forEach(cell -> kept.remove(cell.at()));

      var findings = new ArrayList<>(preliminary.findings());
      findings.removeIf(finding ->
          finding.code() == Code.PHYSICAL_COMPONENT
              || finding.code() == Code.PHYSICAL_FLOATING_BUILD);
      findings.addAll(CellFindings.floating(afloat, kept, places));
      var judged =
          new Planned(
              preliminary.cells(),
              preliminary.confirms(),
              preliminary.conflicts(),
              SiteCheck.orderedByMessage(findings),
              preliminary.reports(),
              preliminary.floating());

      return new Placement(round, held, failed, places, afloat, judged, Set.copyOf(built));
    }

    /// Places the cells again only if the index changes the claims this placement used, keeping the
    /// cells that are the design's.
    public Placement withClaims(Set<Position> claimed) {
      return input.claimed().equals(claimed)
          ? this
          : place(
                  new SiteInput(input.site(), input.lowered(), claimed),
                  stored,
                  families,
                  conditions)
              .withBuilt(built);
    }

    /// Captures the design without expanding its cells, including which elements are held.
    public DesignRecipe design() {
      return RecipeCapture.of(
          elements,
          Lowered.composed(input.lowered()),
          composition,
          setting.boxNames(),
          setting.extensionNames(),
          held,
          stored,
          families);
    }

    /// Evaluates rules and report contributors against this placement after ownership is known.
    public Designed evaluate(Rules rules, Reports reports) {
      Planned planned = evaluatePlan(rules, reports);
      // The writers are parallel to the writes in element order, before the bottom-up sort.
      List<WriteCell> writes = round.cells();
      List<Writer> writers = round.writers();
      return new Designed(planned, design(), view, write -> writerOf(writes, writers, write));
    }

    /// Shares setting refusals across rules and reports within one evaluation.
    private Planned evaluatePlan(Rules rules, Reports reports) {
      if (rules.registered().isEmpty() && reports.registered().isEmpty()) {
        return preliminary;
      }

      var refusals = new SettingRefusals();
      var findings = new ArrayList<>(preliminary.findings());
      if (!rules.registered().isEmpty()) {
        var ruleFindings =
            new CellFindings(
                prediction,
                setting,
                Conditions.NONE,
                rules,
                new Digests(input.site().extensions(), rules.data().files()),
                refusals);
        findings.addAll(ruleFindings.rules(input.lowered(), round, held, places));
      }

      // Both rules and contributors can refuse a required setting read. The first refusal wins.
      var broken = new TreeSet<String>(CodePointOrder.INSTANCE);
      SortedMap<String, byte[]> files = reports(this, reports, refusals, broken);
      refuseSettingElements(findings, places, refusals);
      for (String name : broken) {
        findings.add(
            new Finding.Named(
                Code.LOWERING,
                Cause.MALFORMED_REPORT,
                Objects.requireNonNull(places.get(name), () -> "the place of " + name),
                name));
      }
      var refused = new TreeSet<String>(CodePointOrder.INSTANCE);
      refused.addAll(refusals.all().keySet());
      refused.addAll(broken);
      judgeSpansAgain(findings, refused);
      return new Planned(
          preliminary.cells(),
          preliminary.confirms(),
          preliminary.conflicts(),
          SiteCheck.orderedByMessage(findings),
          files,
          preliminary.floating());
    }

    /// An element a rule or a report refused has failed too, after its spans and carriers were
    /// judged, so the spans are judged again with it among the failed elements.
    private void judgeSpansAgain(List<Finding> findings, Set<String> refused) {
      if (refused.isEmpty()) {
        return;
      }

      var all = new TreeSet<>(failed);
      all.addAll(refused);
      findings.removeIf(finding ->
          finding.code() == Code.PHYSICAL_UNCARRIED_SPAN
              || finding.code() == Code.PHYSICAL_EMPTY_SPAN
              || finding.code() == Code.PHYSICAL_SHARED_STRETCH);
      findings.addAll(spanFindings.findings(input.lowered(), all, held, places));
    }
  }

  /// Places cells, holds elements with competing claims, then checks the surviving writes for
  /// orphaned halves before evaluating physical constraints and conditions.
  private Placement place() {
    List<Lowered> lowered = input.lowered();
    var causes = new TreeMap<String, List<Cause>>(CodePointOrder.INSTANCE);
    var places = new TreeMap<String, Place.Position>(CodePointOrder.INSTANCE);
    findSettingElements(elements, Lowered.composed(lowered), causes, places);
    Set<String> held = heldElements(causes);

    Round round = round(elements, lowered, causes, held);
    // Holding a claimant also removes writes it co-owns. Rebuild the round before checking pairs.
    if (!round.claiming().isEmpty()) {
      hold(round.claiming(), Cause.CLAIMED, causes, held);
      round = round(elements, lowered, causes, held);
    }
    // Judge all pairs against the same proposed writes so the order of setters cannot decide
    // which element gets `lone_half`.
    Set<String> alone = leavingAHalfAlone(round);
    if (!alone.isEmpty()) {
      hold(alone, Cause.LONE_HALF, causes, held);
      round = round(elements, lowered, causes, held);
    }

    var findings = new ArrayList<>(round.findings());
    List<CellFindings.Afloat> afloat = cellFindings.afloat(round);
    findings.addAll(CellFindings.floating(afloat, Set.of(), places));
    findings.addAll(cellFindings.physical(round, places));
    findings.addAll(cellFindings.conditions(elements, lowered, round, held, places));
    findings.addAll(conflictFindings(places));
    findings.addAll(new TakenCells(composition).findings(lowered, held, places));
    Set<String> failed = failed(lowered, causes);
    findings.addAll(spanFindings.findings(lowered, failed, held, places));
    findings.addAll(undescribedFindings(places));

    // The round keeps writes and writers in element order for attribution.
    var planned =
        new Planned(
            round.cells().stream().sorted(PlanCell.BOTTOM_UP).toList(),
            round.confirms().stream().sorted(PlanCell.BOTTOM_UP).toList(),
            conflictCells(),
            SiteCheck.orderedByMessage(findings),
            Collections.emptySortedMap(),
            afloat.stream().map(component -> List.copyOf(component.cells())).toList());

    return new Placement(round, held, failed, places, afloat, planned, Set.of());
  }

  /// The elements with a finding of `AE3003`, `AE3005`, `AE3510` or `AE5001`: those that lowered to
  /// nothing and those placement holds for a cause of their cells.
  private static Set<String> failed(List<Lowered> lowered, Map<String, List<Cause>> causes) {
    var failed = new TreeSet<String>(CodePointOrder.INSTANCE);
    for (Lowered element : lowered) {
      if (element instanceof Lowered.Unresolved) {
        failed.add(element.element().name());
      }
    }
    causes.forEach((name, found) -> {
      if (!found.isEmpty()) {
        failed.add(name);
      }
    });

    return failed;
  }

  /// Locates a refused write without indexing all writes on the successful planning path.
  private static Writer writerOf(List<WriteCell> writes, List<Writer> writers, WriteCell write) {
    int i = writes.indexOf(write);
    if (i < 0) {
      throw new EngineFault("write-has-source", "No source for composed write " + write.at());
    }
    return writers.get(i);
  }

  /// Maps a lowering cause to its finding. `AE3510` identifies the missing setting and group,
  /// `AE3005` covers invalid, stale or absent solved data, and `AE3003` preserves a lowerer's
  /// refusal message, what an element cannot read, or the dependency's propagation status when
  /// present.
  private static Finding unresolvedFinding(Cause cause, Lowered.Unresolved unresolved) {
    Site.Extension extension = unresolved.element();
    if (cause == Cause.MISSING_SETTING) {
      return new Finding.Named(Code.SETTING, cause, extension.place(), unresolved.reason());
    }
    if (cause == Cause.INVALID || cause == Cause.STALE || cause == Cause.ABSENT) {
      return new Finding.Named(Code.SOLVED_DATA, cause, extension.place(), extension.name());
    }
    if (cause == Cause.DEPENDENCY && unresolved.propagation() != Finding.Propagation.NONE) {
      return Finding.Named.dependency(
          extension.place(), extension.name(), unresolved.propagation());
    }

    if (cause == Cause.UNKNOWN_READ) {
      return Finding.Named.unknownRead(extension.place(), extension.name(), unresolved.reason());
    }

    return cause == Cause.REFUSED
        ? Finding.Named.refused(extension.place(), extension.name(), unresolved.reason())
        : new Finding.Named(Code.LOWERING, cause, extension.place(), extension.name());
  }

  /// Reports the first missing required setting at each refused element. The setting failure
  /// supersedes the element's unchanged and skipped-fill warnings.
  private static void refuseSettingElements(
      List<Finding> findings, Map<String, Place.Position> places, SettingRefusals refusals) {
    findings.removeIf(finding ->
        (finding.code() == Code.PLAN_UNCHANGED || finding.code() == Code.PLAN_FILL_SKIPPED)
            && finding instanceof Finding.Named named
            && refusals.of(named.name()).isPresent());

    refusals
        .all()
        .forEach((name, named) ->
            findings.add(
                new Finding.Named(
                    Code.SETTING,
                    Cause.MISSING_SETTING,
                    Objects.requireNonNull(places.get(name), () -> "the place of " + name),
                    named)));
  }

  /// Finds the causes of `AE5001` and the place of each element, and notes the elements that set
  /// cells. An element with no cause here sets cells, whose content a neighbor's prediction sees,
  /// whether or not they are in place.
  ///
  /// @param causes receives each element's causes of `AE5001`
  private void findSettingElements(
      List<Site.Element> elements,
      List<Lowered.Composed> composed,
      Map<String, List<Cause>> causes,
      Map<String, Place.Position> places) {
    for (Site.Element element : elements) {
      List<Cause> found = causes(element);
      causes.put(element.name(), found);
      places.put(element.name(), element.place());

      if (found.isEmpty()) {
        setting.add(element);
      }
    }

    for (Lowered.Composed element : composed) {
      String name = element.element().name();
      places.put(name, element.element().place());
      // Bounds take precedence over per-cell placement checks. Conflicts are reported separately.
      List<Cause> found = element.outside() ? List.of(Cause.OUTSIDE_BOUNDS) : causes(element);
      causes.put(name, found);

      if (found.isEmpty()) {
        setting.add(element);
      }
    }
  }

  /// The elements held out of the plan: those that conflict and those with a cause. No cell whose
  /// source or co-owner is held is written or confirmed.
  private Set<String> heldElements(Map<String, List<Cause>> causes) {
    var held = new TreeSet<String>(CodePointOrder.INSTANCE);
    held.addAll(composition.conflicting().keySet());
    causes.forEach((name, found) -> {
      if (!found.isEmpty()) {
        held.add(name);
      }
    });

    return held;
  }

  /// Holds each of the elements out of the plan for the cause, in place of any it had.
  private static void hold(
      Set<String> names, Cause cause, Map<String, List<Cause>> causes, Set<String> held) {
    for (String name : names) {
      causes.put(name, List.of(cause));
      held.add(name);
    }
  }

  /// A finding of `AE3004` for each contender of a conflict, placed at the contender.
  private List<Finding> conflictFindings(Map<String, Place.Position> places) {
    var findings = new ArrayList<Finding>();
    // Each contender is a `cells` element or a composed extension element, so each has a place.
    places.forEach((name, place) -> {
      for (Cause cause : composition.conflicting().getOrDefault(name, new TreeSet<>())) {
        findings.add(new Finding.Named(Code.CONFLICT, cause, place, name));
      }
    });

    return findings;
  }

  /// A finding of `AE5271` for each block that an element sets with a property that follows its
  /// neighbors, that no family describes and that the element does not give, once for each such
  /// block of the element.
  private List<Finding> undescribedFindings(Map<String, Place.Position> places) {
    var used = new TreeMap<String, SortedSet<String>>(CodePointOrder.INSTANCE);
    for (Site.Element element : elements) {
      if (leavesUndescribed(element.block(), element.properties())) {
        used.computeIfAbsent(element.name(), _ -> new TreeSet<>(CodePointOrder.INSTANCE))
            .add(element.block());
      }
    }
    for (Lowered.Composed element : Lowered.composed(input.lowered())) {
      for (Lowered.SetCell cell : element.cells().values()) {
        if (leavesUndescribed(cell.block(), cell.properties())) {
          used.computeIfAbsent(
                  element.element().name(), _ -> new TreeSet<>(CodePointOrder.INSTANCE))
              .add(cell.block());
        }
      }
    }

    var findings = new ArrayList<Finding>();
    used.forEach((name, blocks) -> {
      Place.Position place = Objects.requireNonNull(places.get(name), () -> "the place of " + name);
      blocks.forEach(block ->
          findings.add(
              new Finding.Named(Code.PLAN_UNDESCRIBED, Cause.UNDESCRIBED_STATE, place, block)));
    });
    return findings;
  }

  /// A block that the dump does not list, or a state it does not give, has the finding for that
  /// alone.
  private boolean leavesUndescribed(String block, Map<String, String> given) {
    Registry.Family listed = registry.blocks().get(block);
    return listed != null
        && Composition.valid(given, listed.states())
        && families.leavesUndescribed(block, listed, given.keySet());
  }

  /// A conflict cell for each cell whose contenders conflict, from the bottom up.
  private List<ConflictCell> conflictCells() {
    var conflicts = new ArrayList<ConflictCell>();
    composition
        .shared()
        .forEach((at, outcome) -> {
          if (outcome instanceof Outcome.Conflict(List<String> contenders)) {
            conflicts.add(new ConflictCell(at, contenders));
          }
        });

    return conflicts;
  }

  /// Plans each element that is not held, and gives the findings of the ones that have any.
  private Round round(
      List<Site.Element> elements,
      List<Lowered> lowered,
      Map<String, List<Cause>> causes,
      Set<String> held) {
    var cells = new ArrayList<WriteCell>();
    var confirms = new ArrayList<ConfirmCell>();
    var findings = new ArrayList<Finding>();
    var claiming = new TreeSet<String>(CodePointOrder.INSTANCE);
    // The element that writes each write cell, by the cell's index in `cells`.
    var writers = new ArrayList<Writer>();

    for (Site.Element element : elements) {
      var found = new ArrayList<>(causes.get(element.name()));
      // The kernel's base role supplies its cells, conflicts at structure standing, or loses cells
      // to an element written after it in the same design file.
      if (!held.contains(element.name())) {
        int confirmed = confirms.size();
        boolean allInPlace = cellsOf(element, cells, confirms);
        // An element that adopts has a confirm cell for each cell it takes that is in place, so
        // only one that takes none can be left with nothing in the plan.
        if (allInPlace && (!element.adopts() || confirms.size() == confirmed)) {
          findings.add(nothingWritten(Cause.NOTHING_WRITTEN, element.place(), element.name()));
        }
      }

      for (Cause cause : found) {
        findings.add(new Finding.Named(Code.PLAN_CELLS, cause, element.place(), element.name()));
      }
      writtenBy(new Writer(element.name(), element.place()), cells.size(), writers);
    }

    for (Lowered element : lowered) {
      Site.Extension extension = element.element();
      switch (element) {
        // An element that cannot be lowered sets no cell.
        case Lowered.Unresolved unresolved -> {
          for (Cause cause : unresolved.causes()) {
            findings.add(unresolvedFinding(cause, unresolved));
          }
        }
        case Lowered.Composed set -> {
          if (set.guardedFill().skipped()) {
            findings.add(
                new Finding.Named(
                    Code.PLAN_FILL_SKIPPED,
                    Cause.BLOCK_NOT_LISTED,
                    extension.place(),
                    extension.name()));
          }

          var found = new ArrayList<>(causes.get(extension.name()));
          if (found.isEmpty()) {
            int written = cells.size();
            boolean inPlace = planExtension(set, held, cells);

            if (!held.contains(extension.name())
                && cells.subList(written, cells.size()).stream()
                    .anyMatch(cell -> input.claimed().contains(cell.at()))) {
              claiming.add(extension.name());
            }

            if (inPlace && (!set.cells().isEmpty() || !set.expectsNoCells())) {
              Cause cause = set.cells().isEmpty() ? Cause.SETS_NO_CELLS : Cause.NOTHING_WRITTEN;
              findings.add(nothingWritten(cause, extension.place(), extension.name()));
            }
          }

          for (Cause cause : found) {
            findings.add(
                new Finding.Named(Code.PLAN_CELLS, cause, extension.place(), extension.name()));
          }
        }
      }
      writtenBy(new Writer(extension.name(), extension.place()), cells.size(), writers);
    }

    findings.addAll(cellFindings.unsupported(cells, writers));
    findings.addAll(cellFindings.untoldPosts(cells, writers));

    return new Round(cells, confirms, findings, claiming, writers);
  }

  /// Records `writer` as the element of each write cell added since the last one recorded, up to
  /// `count` cells in all.
  private static void writtenBy(Writer writer, int count, List<Writer> writers) {
    while (writers.size() < count) {
      writers.add(writer);
    }
  }

  /// Validates a box as a unit so a failed precondition cannot leave it partially placed.
  private List<Cause> causes(Site.Element element) {
    var causes = new ArrayList<Cause>();
    Registry.Family family = registry.blocks().get(element.block());
    boolean payload = payloads.containsKey(element.block());

    if (family == null) {
      causes.add(Cause.UNLISTED_BLOCK);
    } else if (family.traits().blockEntity() && !payload) {
      causes.add(Cause.BLOCK_ENTITY);
    } else if (!family.traits().blockEntity() && payload) {
      causes.add(Cause.NO_BLOCK_ENTITY);
    }

    if (family != null && !Composition.valid(element.properties(), family.states())) {
      causes.add(Cause.INVALID_STATE);
    } else if (family != null
        && leavesALoneHalf(family, composition.block(element).state(), element.box())) {
      causes.add(Cause.LONE_HALF);
    }

    List<Box> protections = input.site().protectionsAgainst(element.name());
    if (protections.stream().anyMatch(protection -> Boxes.overlaps(protection, element.box()))) {
      causes.add(Cause.PROTECTED);
    }

    if (!view.knows(element.box())) {
      causes.add(Cause.UNKNOWN_CONTENT);
    }

    return causes;
  }

  /// Every cause of `AE5001` but `outside_bounds` that holds for the extension element, each once.
  private List<Cause> causes(Lowered.Composed element) {
    var causes = new TreeSet<Cause>();
    if (element.guardedFill().unknown()) {
      causes.add(Cause.UNKNOWN_CONTENT);
    }

    List<Box> protections = input.site().protectionsAgainst(element.element().name());
    for (Map.Entry<Position, Lowered.SetCell> set : element.cells().entrySet()) {
      Position at = set.getKey();
      var cell = new Box(at, at);

      if (!view.knows(cell)) {
        causes.add(Cause.UNKNOWN_CONTENT);
      }

      if (protections.stream().anyMatch(protection -> Boxes.contains(protection, cell))) {
        causes.add(Cause.PROTECTED);
      }

      causes.addAll(partPayloads.causes(set.getValue()));
    }

    return List.copyOf(causes);
  }

  /// Whether an element of a block in a box would leave a half of it alone: the block is two cells
  /// tall, and the box is an odd number of cells tall or the element's state has no partner state.
  private static boolean leavesALoneHalf(
      Registry.Family family, Map<String, String> state, Box box) {
    Optional<Registry.Direction> partner = family.traits().partnerOf(state);

    return partner
        .map(direction -> {
          boolean oddHeight = (box.max().y() - box.min().y() + 1) % 2 != 0;
          return oddHeight || Composition.partnerState(family, state, direction).isEmpty();
        })
        .orElse(false);
  }

  /// Adds a write cell for each cell of the element that does not already hold its planned content,
  /// and a confirm cell for each that does when the element adopts. A cell that an element written
  /// after this one in the same design file takes is neither written nor confirmed here.
  ///
  /// @return whether every cell of the element is in place, a cell it loses being in place when the
  ///   winner's planned content is
  private boolean cellsOf(Site.Element element, List<WriteCell> cells, List<ConfirmCell> confirms) {
    if (!registry.blocks().containsKey(element.block())) {
      throw new EngineFault("listed-block-has-a-family", element.block() + " was checked listed");
    }

    Block block = composition.block(element);
    // A block two cells tall whose element got no `lone_half` has a partner state.
    if (block.partner().isPresent() && block.other().isEmpty()) {
      throw new EngineFault("two-cell-block-has-a-partner-state", element.block());
    }

    Box box = element.box();
    // A `cells` element owns each cell it sets, under the kernel's role.
    var owner = new PlanCell.Owner(element.name(), PlanCell.Role.BASE);

    boolean allInPlace = true;
    for (long y = box.min().y(); y <= box.max().y(); y++) {
      Content set = block.at(box.min().y(), y);
      for (long z = box.min().z(); z <= box.max().z(); z++) {
        for (long x = box.min().x(); x <= box.max().x(); x++) {
          var at = new Position(x, y, z);
          allInPlace &= cellOf(element, owner, at, set, cells, confirms);
        }
      }
    }

    return allInPlace;
  }

  /// Plans one cell of a `cells` element: written when the element takes it and it is not in place,
  /// confirmed when it is and the element adopts, and left to the element that takes it otherwise.
  ///
  /// @return whether the cell is in place, as the winner's planned content when another takes it
  private boolean cellOf(
      Site.Element element,
      PlanCell.Owner owner,
      Position at,
      Content set,
      List<WriteCell> cells,
      List<ConfirmCell> confirms) {
    Content from = prediction.known(at);
    Outcome outcome = composition.shared().get(at);
    if (outcome instanceof Outcome.Won won && !won.source().name().equals(element.name())) {
      return inPlace(
          from,
          prediction.planned(at, won.source().content()),
          won.source().owner().map(PlanCell.Owner::air).orElse(Air.EXACT));
    }
    if (outcome instanceof Outcome.Conflict) {
      // An element that conflicts is held, so it is never planned here.
      throw new EngineFault("planned-cells-element-has-no-conflict", element.name());
    }

    Content to = prediction.planned(at, set);
    if (!inPlace(from, to, owner.air())) {
      cells.add(new WriteCell(at, from, to, Optional.of(owner), List.of()));
      return false;
    }
    if (element.adopts()) {
      confirms.add(new ConfirmCell(at, from, owner));
    }
    return true;
  }

  /// Writes a changed cell only for its composed source, and only when the source and all co-owners
  /// are eligible. For the unchanged warning, a lost cell is compared against the winner's
  /// predicted content. A conflict prevents the element from counting as in place.
  ///
  /// @return whether every cell is in place, including when the element sets no cells
  private boolean planExtension(Lowered.Composed element, Set<String> held, List<WriteCell> cells) {
    String name = element.element().name();
    boolean allInPlace = true;

    for (Map.Entry<Position, Lowered.SetCell> set : element.cells().entrySet()) {
      Position at = set.getKey();
      Setter source;
      List<String> coOwners;

      switch (composition.shared().get(at)) {
        case null -> {
          source = composition.setter(name, set.getValue());
          coOwners = List.of();
        }
        case Outcome.Won won -> {
          source = won.source();
          coOwners = won.coOwners();
        }
        case Outcome.Conflict _ -> {
          allInPlace = false;
          continue;
        }
      }

      Content from = prediction.known(at);
      Content to = prediction.planned(at, source.content());

      if (inPlace(from, to, source.owner().map(PlanCell.Owner::air).orElse(Air.EXACT))) {
        continue;
      }

      allInPlace = false;
      if (source.name().equals(name)
          && !held.contains(name)
          && coOwners.stream().noneMatch(held::contains)) {
        cells.add(new WriteCell(at, from, to, source.owner(), coOwners));
      }
    }

    return allInPlace;
  }

  /// Uses the same comparison as apply and check. Family masks allow reciprocal block transitions
  /// and omit the properties and payload fields managed by the game.
  private boolean inPlace(Content from, Content to, Air air) {
    return ContentEquality.holds(equality, from, to, air);
  }

  /// A finding of `AE5007`, which does not block the plan.
  private static Finding nothingWritten(Cause cause, Place place, String name) {
    return new Finding.Named(Code.PLAN_UNCHANGED, cause, place, name);
  }

  /// The name of each element, among those the round planned, one of whose write cells leaves a
  /// half of a block two cells tall alone in the plan of all of their cells.
  private Set<String> leavingAHalfAlone(Round round) {
    var written = new TreeMap<Position, WriteCell>(BOTTOM_UP);
    for (WriteCell cell : round.cells()) {
      written.put(cell.at(), cell);
    }

    var alone = new TreeSet<String>(CodePointOrder.INSTANCE);
    for (int i = 0; i < round.cells().size(); i++) {
      if (leavesAHalfAlone(round.cells().get(i), written)) {
        alone.add(round.writers().get(i).name());
      }
    }

    return alone;
  }

  /// Checks the partner of any half the write places, then checks whether it strands an unchanged
  /// snapshot half. For example, clearing one half of a door leaves the other half without a
  /// partner when the plan leaves that cell untouched.
  private boolean leavesAHalfAlone(WriteCell cell, Map<Position, WriteCell> written) {
    Optional<Registry.Direction> sets = partnerOf(cell.to());
    if (sets.isPresent()) {
      Position next = CellPrediction.step(cell.at(), sets.get());
      WriteCell there = written.get(next);
      Optional<Content> holds =
          there != null ? Optional.of(there.to()) : prediction.snapshotContent(next);

      if (holds.filter(other -> isOtherHalf(cell.to(), sets.get(), other)).isEmpty()) {
        return true;
      }
    }

    Optional<Registry.Direction> took = partnerOf(cell.from());
    if (took.isEmpty() || written.containsKey(CellPrediction.step(cell.at(), took.get()))) {
      return false;
    }

    Registry.Direction toward = took.get();
    // A snapshot neighbor can be stranded only if it was the matching half before the write.
    return prediction
        .snapshotContent(CellPrediction.step(cell.at(), toward))
        .filter(stays -> isOtherHalf(cell.from(), toward, stays))
        .filter(stays -> !isOtherHalf(stays, CellPrediction.opposite(toward), cell.to()))
        .isPresent();
  }

  /// The direction from a content to the cell of its other half, if it is a half.
  private Optional<Registry.Direction> partnerOf(Content content) {
    Registry.Family family = registry.blocks().get(content.block());
    return family == null ? Optional.empty() : family.traits().partnerOf(content.properties());
  }

  /// Whether `other` is the other half of `half`, which has its partner in `direction`: a content
  /// of the same block whose partner lies in the opposite direction.
  private boolean isOtherHalf(Content half, Registry.Direction direction, Content other) {
    return other.block().equals(half.block())
        && partnerOf(other).filter(CellPrediction.opposite(direction)::equals).isPresent();
  }

  /// The two facets a contributor reads for one element.
  ///
  /// @param planned the cells the element owns or co-owns, each with what the plan writes there
  /// @param replaced the cells the plan writes for the element, its unowned air included, each with
  ///   what the snapshot holds there
  private record Reported(ReportFacet planned, ReportFacet replaced) {}

  /// Reads an element's facets from the writes of a round. A write no element owns belongs to the
  /// element that the parallel list of writers names.
  private static Reported reported(Round round, String name) {
    var planned = new TreeMap<Position, BlockState>(BOTTOM_UP);
    var replaced = new TreeMap<Position, BlockState>(BOTTOM_UP);

    for (int i = 0; i < round.cells().size(); i++) {
      WriteCell cell = round.cells().get(i);
      boolean owns =
          cell.owner().filter(owner -> owner.element().equals(name)).isPresent()
              || cell.coOwners().contains(name);
      boolean writesUnowned = cell.owner().isEmpty() && round.writers().get(i).name().equals(name);

      if (owns) {
        planned.put(cell.at(), new BlockState(cell.to().block(), cell.to().properties()));
      }
      if (owns || writesUnowned) {
        replaced.put(cell.at(), new BlockState(cell.from().block(), cell.from().properties()));
      }
    }

    return new Reported(new ReportFacet(planned), new ReportFacet(replaced));
  }

  /// Calls contributors for eligible elements with at least one owned or co-owned write. Calls are
  /// ordered by element name, then contributor name, in code point order. Each contributor that
  /// runs gets a file, even if every call ends with a missing-setting exception. A successful call
  /// adds a member keyed by the element's name, unless UTF-8 cannot write the report.
  ///
  /// @param broken takes the name of each element with a report that UTF-8 cannot write
  /// @return the bytes of each file, by its path in the plan
  /// @throws RuntimeException a contributor's exception, propagated unchanged unless it is the
  ///   missing-setting exception recorded for that call
  /// @throws NullPointerException when a contributor returns null
  /// @throws IllegalArgumentException when a report nests too deep, or a file is too large
  private SortedMap<String, byte[]> reports(
      Placement placement, Reports reports, SettingRefusals refusals, Set<String> broken) {
    var files = new TreeMap<String, byte[]>(CodePointOrder.INSTANCE);
    if (reports.registered().isEmpty()) {
      return files;
    }

    var elements = new TreeMap<String, Lowered.Composed>(CodePointOrder.INSTANCE);
    for (Lowered.Composed element : Lowered.composed(input.lowered())) {
      if (!placement.held.contains(element.element().name())) {
        elements.put(element.element().name(), element);
      }
    }

    var digests = new Digests(input.site().extensions(), reports.data().files());
    var written = new TreeMap<String, SortedMap<String, JsonValue>>(CodePointOrder.INSTANCE);
    for (Lowered.Composed element : elements.values()) {
      String name = element.element().name();
      var declared = new TreeMap<String, Reports.Registered>(CodePointOrder.INSTANCE);
      for (Reports.Registered contributor : reports.registered()) {
        if (element.isOfKind(contributor.component(), contributor.kind())) {
          declared.put(contributor.name(), contributor);
        }
      }

      if (declared.isEmpty()) {
        continue;
      }

      Reported cells = reported(placement.round, name);
      // A planned facet with no cell has no bounds, so a contributor is not called for it.
      if (cells.planned().isEmpty()) {
        continue;
      }

      for (Reports.Registered contributor : declared.values()) {
        var given =
            ElementBlock.ofRule(
                element.element(),
                contributor.members(),
                contributor.reads(),
                digests,
                reports.data(),
                reports.settings().reads(element.element(), refusals),
                contributor.presentation());
        // The file is written when the contributor was called at least once, even if every call
        // ended and the file holds no member.
        SortedMap<String, JsonValue> members =
            written.computeIfAbsent(
                contributor.path(), _ -> new TreeMap<>(CodePointOrder.INSTANCE));
        contribution(contributor, given, cells, name, refusals)
            .ifPresent(report -> {
              if (Reports.isWhole(report)) {
                members.put(name, Reports.json(report));
              } else {
                broken.add(name);
              }
            });
      }
    }

    written.forEach((path, members) -> files.put(path, Reports.file(path, members)));

    return files;
  }

  /// Omits the report when the exception that escapes is the one recorded by the refused setting
  /// read. A contributor that catches it can still return a report. The recorded refusal produces a
  /// finding either way.
  private static Optional<Report> contribution(
      Reports.Registered contributor,
      ElementBlock given,
      Reported cells,
      String name,
      SettingRefusals refusals) {
    refusals.begin();
    try {
      return Optional.of(
          Objects.requireNonNull(
              contributor.contributor().contribute(given, cells.planned(), cells.replaced()),
              () -> contributor.name() + " gave null for " + name));
    } catch (IllegalStateException thrown) {
      if (refusals.threw(thrown)) {
        return Optional.empty();
      }

      throw thrown;
    }
  }
}
