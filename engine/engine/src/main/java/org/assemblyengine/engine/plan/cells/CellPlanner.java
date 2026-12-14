package org.assemblyengine.engine.plan.cells;

import static org.assemblyengine.world.Coordinates.BOTTOM_UP;

import java.util.ArrayList;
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
import org.assemblyengine.engine.core.DesignCells;
import org.assemblyengine.engine.core.DesignRecipe;
import org.assemblyengine.engine.core.EngineFault;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.language.Site;
import org.assemblyengine.engine.language.SiteCheck;
import org.assemblyengine.engine.plan.core.Composition;
import org.assemblyengine.engine.plan.core.Composition.Block;
import org.assemblyengine.engine.plan.core.Composition.Outcome;
import org.assemblyengine.engine.plan.core.Composition.Setter;
import org.assemblyengine.engine.plan.core.Conditions;
import org.assemblyengine.engine.plan.core.ConfirmCell;
import org.assemblyengine.engine.plan.core.ConflictCell;
import org.assemblyengine.engine.plan.core.ContentEquality;
import org.assemblyengine.engine.plan.core.Digests;
import org.assemblyengine.engine.plan.core.ElementBlock;
import org.assemblyengine.engine.plan.core.FamilyDeclarations;
import org.assemblyengine.engine.plan.core.Lowered;
import org.assemblyengine.engine.plan.core.PartPayloads;
import org.assemblyengine.engine.plan.core.PlanCell;
import org.assemblyengine.engine.plan.core.Reports;
import org.assemblyengine.engine.plan.core.Rules;
import org.assemblyengine.engine.plan.core.SettingRefusals;
import org.assemblyengine.engine.plan.core.WorldFaults;
import org.assemblyengine.engine.plan.core.WriteCell;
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

/// Works out the write, confirm and conflict cells of a site against a stored snapshot and a
/// registry dump.
///
/// A `cells` element sets each cell of its box to its block in its default state. A block two cells
/// tall, one whose default state has a partner, is set in its default state and its partner state
/// by turns, pairing each column's cells from the bottom up. A cell's planned content is the
/// content its source sets it to, with each property its block pack family's connection rules
/// predict from the cell's neighbors, the post its family's `post` holds as the post rule tells it,
/// and for a leaf that is not kept its distance ([CellPrediction] works these out). The plan has a
/// written cell for each cell the elements set that does not hold its planned content already, from
/// the content the snapshot gives it to its planned content, which the plan files hold as a `clear`
/// cell when that content is air. A cell holds its planned content already, and is in place, when
/// the two are equal under the masks of the block pack families, which ignore the properties and
/// payload tags the game owns: an element with `adopt = "in_place"` adopts it, and the plan has a
/// `confirm` cell for it, while for any other element the plan has no cell for it.
///
/// An element is planned only when it sets cells the snapshot gives content, to a listed block that
/// has a block entity exactly when its block pack family gives it a default payload, and leaves no
/// half of a block two cells tall alone. A block with a block entity is set with that payload. An
/// element that breaks one of those gets a finding of `AE5001` and no cells, since nothing fixes
/// the cells it would have: for a lone half, a box an odd number of cells tall or a block with no
/// partner state, or a write cell that leaves a half alone once the plan is written, such as the
/// clearing of one half of a door. An element whose box shares a cell with a protection gets that
/// finding and no cells too, whether or not it adopts. An element with none of those that owns a
/// scoped claim at a cell where the index holds the active claim of another scoped role gets
/// `claimed` and no cells. The other elements are still planned. Any of these findings blocks the
/// plan.
///
/// An element that does not adopt and has no finding of the kinds above gets a finding of `AE5007`
/// when it writes nothing: `nothing_written` when every cell it sets is in place, and
/// `sets_no_cells` when it sets none. An extension element of a kind declared data-only sets none
/// by design and gets no finding. That finding is a warning, so it does not block the plan, and the
/// element is planned like any other.
///
/// Once every element is planned, [CellFindings] finds what is wrong with the cells they write.
///
/// An extension element sets the cells its forms compose to, and is planned the same way under the
/// causes of `AE5001` that apply to it. It never adopts, and sets no block with a block entity,
/// whatever its family declares.
///
/// A cell that several elements set goes to its contenders, the elements of the highest standing
/// there, and the others lose it. Contenders that cannot share it conflict: each gets a finding of
/// `AE3004`, the plan has a `conflict` cell there, and no cell whose source or co-owner has a
/// finding is written. Only the cells two elements set are composed, found from the extension
/// elements' set cells and the shared boxes of `cells` elements, so the rest of a large box is
/// visited once, when it is planned.
public final class CellPlanner {
  /// What the elements of a site plan to.
  ///
  /// @param cells every cell the elements without a finding set that is not in place already, from
  ///   the bottom up
  /// @param confirms every cell in place that an element without a finding adopts, from the bottom
  ///   up
  /// @param conflicts every cell whose contenders conflict, from the bottom up
  /// @param findings what kept the other elements from being planned, by path, line, column, code,
  ///   cause and member name, and then by message
  /// @param reports the bytes of each report file the contributors wrote, by its path in the plan,
  ///   in code point order; empty when no contributor was called
  public record Planned(
      List<WriteCell> cells,
      List<ConfirmCell> confirms,
      List<ConflictCell> conflicts,
      List<Finding> findings,
      SortedMap<String, byte[]> reports) {
    /// Copies the cells, the findings and the report files.
    public Planned {
      cells = List.copyOf(cells);
      confirms = List.copyOf(confirms);
      conflicts = List.copyOf(conflicts);
      findings = List.copyOf(findings);

      var copy = new TreeMap<String, byte[]>(CodePointOrder.INSTANCE);
      copy.putAll(reports);
      reports = Collections.unmodifiableSortedMap(copy);
    }
  }

  /// What one pass over the elements gave.
  ///
  /// @param cells the write cells of the elements that are not held
  /// @param confirms the confirm cells of the elements that are not held
  /// @param findings the lowering and planning findings for this round
  /// @param claiming the elements that are not held and write a scoped claim at a cell where the
  ///   ownership index holds the active claim of another scoped role
  /// @param writers the element that writes each of `cells`, in the same order
  record Round(
      List<WriteCell> cells,
      List<ConfirmCell> confirms,
      List<Finding> findings,
      SortedSet<String> claiming,
      List<Writer> writers) {}

  /// An element that writes cells, and the place a finding of it goes.
  public record Writer(String name, Place place) {}

  /// What the components declared that the plan evaluates once the elements are composed.
  ///
  /// @param conditions the terminal-seam and captured-support conditions
  /// @param rules the rules, which the plan runs after the conditions
  /// @param reports the report contributors, which the plan calls last
  public record Declared(Conditions conditions, Rules rules, Reports reports) {}

  /// The site to plan.
  ///
  /// @param site the compiled site
  /// @param lowered what the site's extension elements lowered to
  /// @param claimed the cells that are scoped claims and at which the ownership index holds a live
  ///   record of another scoped role; an element that would write one of them gets `claimed`
  public record SiteInput(Site site, List<Lowered> lowered, Set<Position> claimed) {
    /// Copies the lowered elements and the claimed cells.
    public SiteInput {
      lowered = List.copyOf(lowered);
      claimed = Set.copyOf(claimed);
    }

    /// A site whose claims the ownership index has not been read for: none is held.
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
  private final List<Box> protections;

  /// The `cells` elements of the site that take part: those that own `core:base`. A `cells` element
  /// that does not sets no cell.
  private final List<Site.Element> elements;

  /// How the cells that two or more elements set compose.
  private final Composition composition;

  /// The elements that set cells, which the planner adds to as it finds them.
  private final SettingElements setting;

  private final CellPrediction prediction;
  private final CellFindings cellFindings;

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
    this.protections = site.protections();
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
  }

  /// Plans the cells of a site against the stored world, with the families' declarations and what
  /// the components declared.
  ///
  /// @param input the site and the elements its extension elements lowered to
  /// @param stored the stored snapshot and registry dump the cells are planned against
  /// @param families what the block pack families declare
  /// @param declared what the components declared, which the plan evaluates once the elements are
  ///   composed
  public static Planned plan(
      SiteInput input, Stored stored, FamilyDeclarations families, Declared declared) {
    return place(input, stored, families, declared.conditions())
        .evaluatePlan(declared.rules(), declared.reports());
  }

  /// What a plan and its design cells are. The design cells are worked out when asked for, from
  /// captured composition and prediction data.
  ///
  /// @param planned what the elements plan to
  /// @param design the design cells of the plan, which the plan's cells do not change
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
    private final Map<String, Place.Position> places;
    private final Planned preliminary;

    /// Takes ownership of the completed round and its attribution for read-only evaluation.
    private Placement(
        Round round, Set<String> held, Map<String, Place.Position> places, Planned preliminary) {
      this.round = round;
      this.held = held;
      this.places = places;
      this.preliminary = preliminary;
    }

    /// The ordered cells and findings available before evaluating rules and reports.
    public Planned preliminary() {
      return preliminary;
    }

    /// Places the cells again only if the index changes the claims this placement used.
    public Placement withClaims(Set<Position> claimed) {
      return input.claimed().equals(claimed)
          ? this
          : place(
              new SiteInput(input.site(), input.lowered(), claimed), stored, families, conditions);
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
      SortedMap<String, byte[]> files = reports(this, reports, refusals);
      refuseSettingElements(findings, places, refusals);
      return new Planned(
          preliminary.cells(),
          preliminary.confirms(),
          preliminary.conflicts(),
          SiteCheck.orderedByMessage(findings),
          files);
    }
  }

  /// Plans each element, and gives the findings of the ones that have any.
  private Placement place() {
    List<Lowered> lowered = input.lowered();
    var causes = new TreeMap<String, List<Cause>>(CodePointOrder.INSTANCE);
    var places = new TreeMap<String, Place.Position>(CodePointOrder.INSTANCE);
    findSettingElements(elements, Lowered.composed(lowered), causes, places);
    Set<String> held = heldElements(causes);

    Round round = round(elements, lowered, causes, held);
    // An element with no other finding that owns a scoped claim at a cell where the index holds the
    // active claim of another scoped role gets `claimed` and no cell. It is then held, so no cell
    // whose source or co-owner it is is written either.
    if (!round.claiming().isEmpty()) {
      hold(round.claiming(), Cause.CLAIMED, causes, held);
      round = round(elements, lowered, causes, held);
    }
    // The cells of the elements still in the plan are judged together, none of them left out for
    // this cause first, so which element leaves a half alone does not depend on their order. Such
    // an element is held like any other with a finding.
    Set<String> alone = leavingAHalfAlone(round);
    if (!alone.isEmpty()) {
      hold(alone, Cause.LONE_HALF, causes, held);
      round = round(elements, lowered, causes, held);
    }

    var findings = new ArrayList<>(round.findings());
    findings.addAll(cellFindings.physical(round, places));
    findings.addAll(cellFindings.conditions(elements, lowered, round, held, places));
    findings.addAll(conflictFindings(places));

    // The round keeps writes and writers in element order for attribution.
    var planned =
        new Planned(
            round.cells().stream().sorted(PlanCell.BOTTOM_UP).toList(),
            round.confirms().stream().sorted(PlanCell.BOTTOM_UP).toList(),
            conflictCells(),
            SiteCheck.orderedByMessage(findings),
            Collections.emptySortedMap());

    return new Placement(round, held, places, planned);
  }

  /// Locates a refused write without indexing all writes on the successful planning path.
  private static Writer writerOf(List<WriteCell> writes, List<Writer> writers, WriteCell write) {
    int i = writes.indexOf(write);
    if (i < 0) {
      throw new EngineFault("write-has-source", "No source for composed write " + write.at());
    }
    return writers.get(i);
  }

  /// The finding of one cause an element that cannot be lowered has: `AE3510` for a read of a
  /// required setting, which names the setting and its group the element's reason holds, `AE3005`
  /// for solved data that is invalid, stale or absent, and `AE3003` for any other, with the
  /// lowerer's message for a refusal.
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

    return cause == Cause.REFUSED
        ? Finding.Named.refused(extension.place(), extension.name(), unresolved.reason())
        : new Finding.Named(Code.LOWERING, cause, extension.place(), extension.name());
  }

  /// Gives a finding of `AE3510` to each element a rule or a report contributor refused by a read
  /// of a required setting, placed at the element, and removes its unchanged and skipped-fill
  /// warnings. Neither warning describes the outcome of a refused element.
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
      // An element that reaches outside the bounds has no other cause.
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
      // A `cells` element sets a structure part in each cell of its box, so it never loses one: it
      // is the source of each, or contends in a conflict there and is held.
      if (!held.contains(element.name())) {
        int written = cells.size();
        cellsOf(element, cells, confirms);
        // An element that adopts has a cell in the plan for each cell it sets, so only one that
        // does not can be left with none.
        if (!element.adopts() && cells.size() == written) {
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

            if (inPlace && !set.dataOnly()) {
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

  /// Everything that keeps the element's cells from being planned.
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

    if (family != null && leavesALoneHalf(family, element.box())) {
      causes.add(Cause.LONE_HALF);
    }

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

    for (Map.Entry<Position, Lowered.SetCell> set : element.cells().entrySet()) {
      Position at = set.getKey();
      var cell = new Box(at, at);

      if (!view.knows(cell)) {
        causes.add(Cause.UNKNOWN_CONTENT);
      }

      if (protections.stream().anyMatch(protection -> Boxes.contains(protection, cell))) {
        causes.add(Cause.PROTECTED);
      }

      Registry.Family family = registry.blocks().get(set.getValue().block());
      if (family == null) {
        causes.add(Cause.UNLISTED_BLOCK);
        continue;
      }

      // A block that takes the part's payload text, or none, adds no cause; otherwise the first
      // cause that holds is the part's.
      if (partPayloads.plan(set.getValue()) instanceof PartPayloads.Plan.Refused refused) {
        causes.add(refused.cause());
      }

      if (!valid(set.getValue().properties(), family.states())) {
        causes.add(Cause.INVALID_STATE);
      }
    }

    return List.copyOf(causes);
  }

  /// Whether every property names one of the block's properties and holds one of its values.
  private static boolean valid(Map<String, String> properties, Registry.States states) {
    for (Map.Entry<String, String> property : properties.entrySet()) {
      List<String> values = states.properties().get(property.getKey());
      if (values == null || !values.contains(property.getValue())) {
        return false;
      }
    }

    return true;
  }

  /// Whether an element of a block in a box would leave a half of it alone: the block is two cells
  /// tall, and the box is an odd number of cells tall or the block has no partner state.
  private static boolean leavesALoneHalf(Registry.Family family, Box box) {
    Optional<Registry.Direction> partner = family.traits().partnerOf(family.states().defaults());

    return partner
        .map(direction -> {
          boolean oddHeight = (box.max().y() - box.min().y() + 1) % 2 != 0;
          return oddHeight || Composition.partnerState(family, direction).isEmpty();
        })
        .orElse(false);
  }

  /// Adds a write cell for each cell of the element that does not already hold its planned content,
  /// and a confirm cell for each that does when the element adopts.
  private void cellsOf(Site.Element element, List<WriteCell> cells, List<ConfirmCell> confirms) {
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

    for (long y = box.min().y(); y <= box.max().y(); y++) {
      Content set = block.at(box.min().y(), y);
      for (long z = box.min().z(); z <= box.max().z(); z++) {
        for (long x = box.min().x(); x <= box.max().x(); x++) {
          var at = new Position(x, y, z);
          Content from = prediction.known(at);
          Content to = prediction.planned(at, set);

          if (!inPlace(from, to)) {
            cells.add(new WriteCell(at, from, to, Optional.of(owner), List.of()));
          } else if (element.adopts()) {
            confirms.add(new ConfirmCell(at, from, owner));
          }
        }
      }
    }
  }

  /// Adds a write cell for each cell the extension element is the source of that does not already
  /// hold its planned content, unless the element or the cell's co-owner is held, and returns
  /// whether every cell the element sets is in place, which an element that sets none satisfies. A
  /// cell it loses is in place when it holds its source's planned content, and a conflict never is.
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

      if (inPlace(from, to)) {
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

  /// Whether a cell holding `from` already holds `to`: the two are equal once the properties and
  /// payload tags the game owns are left out, as the apply and the check compare them.
  private boolean inPlace(Content from, Content to) {
    return ContentEquality.equal(equality, from, to);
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

  /// Whether a write cell leaves a half alone: the half it sets has no other half in the cell next
  /// to it, or the half beside it that has its `from` as the other half is left without one.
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
    // The half beside the cell that stays, when it was the other half of the `from`; it has the
    // cell as its partner, in the direction opposite to `toward`.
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

  /// The report files of the contributors the components registered: the plan calls each
  /// contributor once for each lowered element of its kind that is not held out of the plan and
  /// owns or co-owns a cell the plan writes, elements in code point order of their names and then
  /// the element's contributors in code point order of their names, with those cells. A
  /// contributor's file holds the report of each element whose call returned, by the element's
  /// name. A call that ended, because it read a required setting the site wrote no block for, has
  /// no member, and a contributor called at least once has a file even when no member is in it. A
  /// contributor called for no element has no file. A contributor raises no finding of its own.
  ///
  /// @return the bytes of each file, by its path in the plan
  /// @throws RuntimeException what a contributor throws, unchanged
  /// @throws NullPointerException when a contributor returns null
  /// @throws IllegalArgumentException when a report holds a value canonical JSON forbids or nests
  ///   too deep, or a file is too large
  private SortedMap<String, byte[]> reports(
      Placement placement, Reports reports, SettingRefusals refusals) {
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

      var planned = new TreeMap<Position, BlockState>(BOTTOM_UP);
      for (WriteCell cell : placement.preliminary.cells()) {
        boolean owns = cell.owner().filter(owner -> owner.element().equals(name)).isPresent();
        if (owns || cell.coOwners().contains(name)) {
          planned.put(cell.at(), new BlockState(cell.to().block(), cell.to().properties()));
        }
      }

      // A planned facet with no cell has no bounds, so a contributor is not called for it.
      if (planned.isEmpty()) {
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
        contribution(contributor, given, planned, name, refusals)
            .ifPresent(report -> members.put(name, Reports.json(report)));
      }
    }

    written.forEach((path, members) -> files.put(path, Reports.file(path, members)));

    return files;
  }

  /// What a contributor reports of an element, or nothing when it read a required setting the site
  /// wrote no block for and let the exception of that read leave it. The read refused the element
  /// in `refusals`, so the call ends, the element has no report from it and the compile goes on.
  /// Any other exception ends the plan.
  private static Optional<Report> contribution(
      Reports.Registered contributor,
      ElementBlock given,
      SortedMap<Position, BlockState> planned,
      String name,
      SettingRefusals refusals) {
    refusals.begin();
    try {
      return Optional.of(
          Objects.requireNonNull(
              contributor.contributor().contribute(given, new PlannedFacet(planned)),
              () -> contributor.name() + " gave null for " + name));
    } catch (IllegalStateException thrown) {
      if (refusals.threw(thrown)) {
        return Optional.empty();
      }

      throw thrown;
    }
  }
}
