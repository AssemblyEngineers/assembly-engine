package org.assemblyengine.engine.plan.lower;

import static org.assemblyengine.world.Coordinates.BOTTOM_UP;

import java.util.ArrayDeque;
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
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.language.Site;
import org.assemblyengine.engine.plan.compose.Composition;
import org.assemblyengine.engine.plan.compose.Lowered;
import org.assemblyengine.engine.plan.compose.Lowered.Carrying;
import org.assemblyengine.engine.plan.compose.Lowered.Composed;
import org.assemblyengine.engine.plan.compose.Lowered.SetCell;
import org.assemblyengine.engine.plan.compose.Lowered.Unresolved;
import org.assemblyengine.engine.plan.lower.Elements.Given;
import org.assemblyengine.engine.space.Boxes;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.read.Read.OfComposedFacet;
import org.assemblyengine.extension.api.read.Read.OfFacet;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.world.physics.GroundRead;
import org.assemblyengine.world.physics.GroundScan;
import org.jspecify.annotations.Nullable;

/// Settles lowered forms in dependency order. Named anchors and part hosts determine the order of
/// the first pass, which resolves candidates against the stored snapshot. The candidates expose
/// ground reads and the elements whose cells could change where those reads stop.
///
/// The second pass also orders elements by those ground dependencies and their declared reads. It
/// resolves against the cells of settled dependencies, then rejects elements whose ground reads or
/// composed facets are invalidated by other elements.
final class Settler {
  /// Cyclic elements and the schedule for the rest. The first ready name in code point order goes
  /// next.
  private record Schedule(SortedSet<String> cyclic, List<String> order) {
    private Schedule {
      cyclic = Collections.unmodifiableSortedSet(new TreeSet<>(cyclic));
      order = List.copyOf(order);
    }
  }

  /// The results of resolving against the stored snapshot.
  ///
  /// @param resolutions candidates with usable geometry, including those with an invalid terminal
  /// @param reads ground reads from every attempt, including scans that failed to find ground
  private record Candidates(
      SortedMap<String, Resolution> resolutions, SortedMap<String, List<GroundRead>> reads) {
    private Candidates {
      resolutions = Collections.unmodifiableSortedMap(new TreeMap<>(resolutions));
      reads = Collections.unmodifiableSortedMap(new TreeMap<>(reads));
    }
  }

  /// An element that sets a cell, and what it sets the cell to.
  private record CellSetter(String element, SetCell cell) {}

  /// Tracks usable resolutions separately from final lowering results. Invalid terminals keep their
  /// resolutions available to other elements during settlement.
  private static final class Settling {
    private final SortedMap<String, Lowered> lowered = new TreeMap<>(CodePointOrder.INSTANCE);
    private final SortedMap<String, Resolution> resolutions =
        new TreeMap<>(CodePointOrder.INSTANCE);
    private final List<String> order = new ArrayList<>();
    private final SortedSet<String> ownCause = new TreeSet<>(CodePointOrder.INSTANCE);

    /// What each element lowered to, by name.
    SortedMap<String, Lowered> lowered() {
      return lowered;
    }

    /// The resolutions of the elements that settled, by name.
    SortedMap<String, Resolution> resolutions() {
      return resolutions;
    }

    /// The elements that settled, each after its dependencies.
    List<String> order() {
      return order;
    }

    /// The elements with a cause of their own that a later dependency failure can supersede.
    SortedSet<String> ownCause() {
      return ownCause;
    }

    /// A settling with nothing lowered yet.
    static Settling empty() {
      return new Settling();
    }

    /// Records that the element got a cause of its own.
    void refuse(String name, Unresolved unresolved) {
      ownCause.add(name);
      lowered.put(name, unresolved);
    }
  }

  private final LoweringContext context;
  private final Elements elements;
  private final Resolver resolver;

  /// A settler of the elements a lowering has lowered so far.
  Settler(LoweringContext context, Elements elements, Resolver resolver) {
    this.context = context;
    this.elements = elements;
    this.resolver = resolver;
  }

  /// Resolves every element of the site into what it lowered to.
  List<Lowered> resolved() {
    SortedMap<String, SortedSet<String>> named = namedDependencies();

    Candidates candidates = candidates(named);
    SortedMap<String, SortedSet<String>> dependencies = dependencies(named, candidates);

    Settling settling = settle(dependencies);
    SortedSet<String> failed = failUnseen(settling, dependencies);
    recheckComposed(settling, dependencies, failed);
    failDependentsOfFailed(settling, dependencies, failed);

    elements
        .solvedData()
        .forEach((name, cause) -> {
          Lowered existing = settling.lowered().get(name);
          if (existing instanceof Unresolved unresolved) {
            var causes = new TreeSet<>(unresolved.causes());
            causes.add(cause);
            settling
                .lowered()
                .put(
                    name,
                    new Unresolved(
                        unresolved.element(),
                        causes,
                        unresolved.reason(),
                        unresolved.propagation()));
          } else {
            settling.lowered().put(name, new Unresolved(elements.bound(name).extension(), cause));
          }
        });

    var readRefused = new TreeSet<String>(CodePointOrder.INSTANCE);
    elements
        .logs()
        .forEach((name, log) -> {
          if (log.refused()) readRefused.add(name);
        });
    PendingSolves.mark(settling.lowered(), dependencies, readRefused);
    return List.copyOf(settling.lowered().values());
  }

  /// Collects named anchors from accepted forms and host references from part elements. A reference
  /// to the element itself remains in the graph so it can be reported as a cycle.
  private SortedMap<String, SortedSet<String>> namedDependencies() {
    var named = new TreeMap<String, SortedSet<String>>(CodePointOrder.INSTANCE);
    elements
        .bound()
        .forEach((name, element) ->
            named.put(
                name,
                elements.named(
                    name,
                    Optional.ofNullable(elements.given().get(name))
                        .flatMap(Given::forms)
                        .orElse(List.of()))));

    return named;
  }

  /// Resolves candidates once their named dependencies have usable geometry. Even an unsuccessful
  /// attempt can identify dependencies, since another element may supply the ground the snapshot
  /// scan failed to find.
  private Candidates candidates(SortedMap<String, SortedSet<String>> named) {
    var resolutions = new TreeMap<String, Resolution>(CodePointOrder.INSTANCE);
    var reads = new TreeMap<String, List<GroundRead>>(CodePointOrder.INSTANCE);

    for (String name : schedule(named).order()) {
      Optional<List<Form>> forms =
          Optional.ofNullable(elements.given().get(name)).flatMap(Given::forms);
      if (forms.isEmpty() || !resolutions.keySet().containsAll(named.get(name))) {
        continue;
      }

      Resolution candidate = resolver.resolution(name, forms.get(), resolutions, context::stored);
      reads.put(name, candidate.reads());

      if (candidate.resolved()) {
        resolutions.put(name, candidate);
      }
    }

    return new Candidates(resolutions, reads);
  }

  /// Adds ground dependencies and declared publishers to the named dependencies. A ground scan
  /// depends on another element if its candidate would change the scan at any visited cell. An
  /// element with an unknown read contributes no publisher edges.
  private SortedMap<String, SortedSet<String>> dependencies(
      SortedMap<String, SortedSet<String>> named, Candidates candidates) {
    SortedMap<Position, List<CellSetter>> setters = settersByCell(candidates.resolutions());
    var dependencies = new TreeMap<String, SortedSet<String>>(CodePointOrder.INSTANCE);

    for (Map.Entry<String, SortedSet<String>> entry : named.entrySet()) {
      String name = entry.getKey();
      var all = new TreeSet<String>(CodePointOrder.INSTANCE);
      all.addAll(entry.getValue());

      for (GroundRead read : candidates.reads().getOrDefault(name, List.of())) {
        for (Position at : read.cells()) {
          for (CellSetter setter : setters.getOrDefault(at, List.of())) {
            if (!setter.element().equals(name) && changes(read, at, setter.cell())) {
              all.add(setter.element());
            }
          }
        }
      }

      Bound element = elements.bound(name);
      if (!elements.unknownRead().contains(name)) {
        element.reads().forEach(read -> all.addAll(element.publishers(read)));
      }

      dependencies.put(name, all);
    }

    return dependencies;
  }

  /// The elements whose candidate sets each cell, in the order of the candidates' names.
  private static SortedMap<Position, List<CellSetter>> settersByCell(
      SortedMap<String, Resolution> candidates) {
    var setters = new TreeMap<Position, List<CellSetter>>(BOTTOM_UP);
    candidates.forEach((name, candidate) ->
        candidate
            .cells()
            .forEach((at, cell) ->
                setters
                    .computeIfAbsent(at, _ -> new ArrayList<>())
                    .add(new CellSetter(name, cell))));

    return setters;
  }

  /// A ground scan cares whether the block stops the scan. Any candidate at a cell with unknown
  /// snapshot content can affect the scan.
  private boolean changes(GroundRead read, Position at, SetCell candidate) {
    Optional<String> stored = context.stored(at);
    return stored
        .map(block ->
            GroundScan.ground(read.passes(), candidate.block())
                != GroundScan.ground(read.passes(), block))
        .orElse(true);
  }

  /// Resolves the elements in dependency order. An element in a cycle, with an unknown read, with a
  /// dependency that failed, or that cannot settle gets a cause and no cells.
  private Settling settle(SortedMap<String, SortedSet<String>> dependencies) {
    Schedule schedule = schedule(dependencies);
    Settling settling = Settling.empty();

    for (String name : schedule.cyclic()) {
      settling.lowered().put(name, new Unresolved(elements.bound(name).extension(), Cause.CYCLE));
    }

    for (String name : schedule.order()) {
      settleOne(name, dependencies, settling);
    }

    return settling;
  }

  /// For a scheduled element, an unknown read takes precedence over a failed prerequisite. Both
  /// precede solved-data checks, the lowerer's own refusal and form resolution.
  private void settleOne(
      String name, SortedMap<String, SortedSet<String>> dependencies, Settling settling) {
    Site.Extension extension = elements.bound(name).extension();
    if (elements.unknownRead().contains(name)) {
      settling.lowered().put(name, new Unresolved(extension, Cause.UNKNOWN_READ));
      return;
    }

    // A missing prerequisite explains why the element cannot settle even if its lowerer refused.
    if (!settling.resolutions().keySet().containsAll(dependencies.get(name))) {
      settling.lowered().put(name, Unresolved.dependency(extension));
      return;
    }

    Cause solved = elements.solvedData().get(name);
    if (solved != null) {
      settling.lowered().put(name, new Unresolved(extension, solved));
      return;
    }

    Optional<Cause> ownCause = unlowerableCause(name, settling.resolutions());
    if (ownCause.isPresent()) {
      settling.refuse(name, unresolved(extension, ownCause.get()));
      return;
    }

    Resolution resolution = resolve(name, dependencies, settling);
    if (!resolution.resolved()) {
      settling.refuse(name, new Unresolved(extension, resolution.causes()));
      return;
    }

    settling.resolutions().put(name, resolution);
    settling.order().add(name);

    // Keep the geometry for dependent resolutions and withhold the element's final cells.
    if (!resolution.causes().isEmpty()) {
      settling.refuse(name, new Unresolved(extension, resolution.causes()));
      return;
    }

    Carrying carrying = Carrying.of(elements.given(name).forms().orElseThrow());
    settling.lowered().put(name, composed(name, resolution, carrying));
  }

  /// What the element lowered to when it sets the cells of its resolution.
  private Composed composed(String name, Resolution resolution, Carrying carrying) {
    return new Composed(
        elements.given(name).extension(),
        resolution.cells(),
        resolution.outside(),
        resolution.seams(),
        resolution.seamOutside(),
        resolution.guardedFill(),
        elements.bound(name).registration().isDataOnly(),
        carrying);
  }

  /// Whether a span alone withholds the element's cells. That cause comes after every other, so a
  /// later check judges the element as though it had its cells.
  private static boolean refusedForASpan(@Nullable Lowered lowered) {
    return lowered instanceof Unresolved unresolved
        && unresolved.causes().contains(Cause.SPAN_OUTSIDE);
  }

  /// Preserves the lowerer's refusal message for `refused`, or the setting and group name for
  /// `missing_setting`.
  private Unresolved unresolved(Site.Extension extension, Cause cause) {
    if (cause == Cause.REFUSED) {
      return Unresolved.refused(extension, elements.given(extension.name()).refusal());
    }

    return cause == Cause.MISSING_SETTING
        ? Unresolved.missingSetting(
            extension, elements.given(extension.name()).setting().orElseThrow())
        : new Unresolved(extension, cause);
  }

  /// Finds a cause that prevents form resolution after the prerequisites have settled.
  private Optional<Cause> unlowerableCause(String name, SortedMap<String, Resolution> resolutions) {
    Given element = elements.given().get(name);
    if (element != null && element.forms().isEmpty()) {
      // The first refused read gives missing_setting for a required setting or dependency for
      // an omitted optional member. An earlier facet read that changed during settlement takes
      // precedence.
      Cause withheld =
          element.setting().isPresent()
              ? Cause.MISSING_SETTING
              : elements.log(name).refused()
                  ? Cause.DEPENDENCY
                  : element.failureCause().orElse(Cause.REFUSED);
      return Optional.of(unsettled(name, resolutions) ? Cause.UNSETTLED_FACET : withheld);
    }

    // An element that reads the composed facet of an element in phase 2 is never lowered.
    if (element == null && chained(name)) {
      return Optional.of(Cause.COMPOSED_CHAIN);
    }

    // An element whose lowerer the engine never called waits on a facet that never settles.
    if (element == null || unsettled(name, resolutions)) {
      return Optional.of(Cause.UNSETTLED_FACET);
    }

    return Optional.empty();
  }

  /// Resolves forms with named anchors from settled geometry and ground from direct and transitive
  /// dependencies.
  private Resolution resolve(
      String name, SortedMap<String, SortedSet<String>> dependencies, Settling settling) {
    List<Form> forms = elements.given(name).forms().orElseThrow();

    SortedSet<String> through = through(name, dependencies);
    var latest = new ArrayList<Resolution>();

    for (String earlier : settling.order().reversed()) {
      if (through.contains(earlier)) {
        latest.add(settling.resolutions().get(earlier));
      }
    }

    return resolver.resolution(name, forms, settling.resolutions(), at -> settled(latest, at));
  }

  /// Whether the element reads the composed facet of an element that reads one too.
  private boolean chained(String name) {
    Bound element = elements.bound(name);
    return element.reads().stream()
        .anyMatch(read ->
            read instanceof OfComposedFacet
                && element.publishers(read).stream()
                    .anyMatch(publisher -> elements.bound(publisher).composes()));
  }

  /// Compares each candidate facet with the publisher's settled cells for that role. A change in
  /// content counts even when the positions match. After a read refusal, only facets actually read
  /// before the refusal count.
  ///
  /// @param resolutions the resolutions so far, which hold each element the element depends on
  private boolean unsettled(String name, SortedMap<String, Resolution> resolutions) {
    Bound element = elements.bound(name);
    for (Map.Entry<OfFacet, List<SortedMap<Position, SetCell>>> facet :
        elements.facetsGiven().getOrDefault(name, Map.of()).entrySet()) {
      List<String> publishers = element.publishers(facet.getKey());
      for (int index = 0; index < publishers.size(); index++) {
        if (!elements.log(name).counts(facet.getKey(), index)) {
          continue;
        }

        Resolution publisher =
            Objects.requireNonNull(
                resolutions.get(publishers.get(index)), "a publisher is resolved");
        SortedMap<Position, SetCell> settled =
            context.under(publisher.readCells(), facet.getKey().role().text());
        if (!settled.equals(facet.getValue().get(index))) {
          return true;
        }
      }
    }

    return false;
  }

  /// What each element depends on, directly or through others, worked out the first time something
  /// asks and kept for the rest of the plan, so an element no cell question reaches costs nothing.
  static final class Reach {
    private final SortedMap<String, SortedSet<String>> dependencies;
    private final Map<String, SortedSet<String>> closures = new TreeMap<>();
    private int built;

    Reach(SortedMap<String, SortedSet<String>> dependencies) {
      this.dependencies = dependencies;
    }

    /// Whether `element` depends on `other`, directly or through others.
    boolean dependsOn(String element, String other) {
      // A `cells` element is no extension element and depends on nothing.
      if (!dependencies.containsKey(element)) {
        return false;
      }

      return closures
          .computeIfAbsent(
              element,
              name -> {
                built++;
                return through(name, dependencies);
              })
          .contains(other);
    }

    /// How many closures were built, which a test of the cost of a plan counts.
    int built() {
      return built;
    }
  }

  /// The elements an element depends on, directly or through others.
  private static SortedSet<String> through(
      String element, SortedMap<String, SortedSet<String>> dependencies) {
    var reached = new TreeSet<String>(CodePointOrder.INSTANCE);
    var next = new ArrayDeque<String>(dependencies.get(element));

    while (!next.isEmpty()) {
      String name = next.removeFirst();
      if (reached.add(name)) {
        next.addAll(dependencies.get(name));
      }
    }

    return reached;
  }

  /// The most recently resolved dependency that sets the cell supplies the ground scan's block. The
  /// snapshot supplies it when no dependency sets the cell.
  ///
  /// @param latest the resolutions of the elements the read's element depends on, directly or
  ///   through others, the last resolved first
  private Optional<String> settled(List<Resolution> latest, Position at) {
    for (Resolution resolution : latest) {
      SetCell cell = resolution.cells().get(at);
      if (cell != null) {
        return Optional.of(cell.block());
      }
    }

    return context.stored(at);
  }

  /// Rejects a settled element with `unseen_ground` when a setter outside its dependencies changes
  /// where its ground scan would stop. Traversing in settlement order lets a dependency's failure
  /// take precedence. A terminal failure takes precedence over `unseen_ground`, and the terminal's
  /// element still contributes geometry to these checks. `unseen_ground` takes precedence over a
  /// span's failure.
  ///
  /// @return the elements that failed
  private SortedSet<String> failUnseen(
      Settling settling, SortedMap<String, SortedSet<String>> dependencies) {
    var failed = new TreeSet<String>(CodePointOrder.INSTANCE);
    Composition composition = settledComposition(settling.resolutions());
    var reach = new Reach(dependencies);

    for (String name : settling.order()) {
      Lowered lowered = settling.lowered().get(name);
      Cause cause;
      if (dependsOnFailed(dependencies, name, failed)) {
        cause = Cause.DEPENDENCY;
      } else if (lowered instanceof Unresolved && !refusedForASpan(lowered)) {
        // Propagate the terminal failure to dependents before checking unseen ground.
        failed.add(name);
        continue;
      } else if (unseen(name, reach, settling.resolutions(), composition)) {
        cause = Cause.UNSEEN_GROUND;
        // A dependency that fails afterward, in the composed recheck, replaces this cause.
        settling.ownCause().add(name);
      } else {
        // A span's failure fails the element's dependents as any other does.
        if (refusedForASpan(lowered)) {
          failed.add(name);
        }
        continue;
      }

      failed.add(name);
      Site.Extension extension = elements.given(name).extension();
      settling
          .lowered()
          .put(
              name,
              cause == Cause.DEPENDENCY
                  ? Unresolved.dependency(extension)
                  : new Unresolved(extension, cause));
    }

    return failed;
  }

  /// Checks whether a `cells` element or an unrelated settled setter changes the classification of
  /// any visited cell inside the site. A successful scan passed every cell before the last, which
  /// supplied the ground. Placing ground on a passed cell or clearing the cell that supplied ground
  /// invalidates the anchor.
  ///
  /// @param reach what each element depends on
  /// @param settled the resolutions of the settled elements, by name
  private boolean unseen(
      String element, Reach reach, SortedMap<String, Resolution> settled, Composition composition) {
    Resolution resolution =
        Objects.requireNonNull(settled.get(element), "a settled element has its resolution");
    for (GroundRead read : resolution.reads()) {
      List<Position> cells = read.cells();
      for (int index = 0; index < cells.size(); index++) {
        Position at = cells.get(index);
        var cell = new Box(at, at);
        if (!Boxes.contains(context.bounds(), cell)) {
          continue;
        }

        boolean took = index == cells.size() - 1;
        for (String block : takingCell(element, reach, composition, at, settled)) {
          if (GroundScan.ground(read.passes(), block) != took) {
            return true;
          }
        }
      }
    }

    return false;
  }

  /// The blocks a ground read has to agree with at a cell, by the name of the element that sets
  /// each: the one the composition gives the cell to, or each contender when they conflict. A cell
  /// only one element sets is that element's.
  ///
  /// The element that takes the cell is compared whether or not the reader depends on it: the read
  /// sees the dependency that resolved last, which need not be the one that takes the cell. Other
  /// setters are compared only when they are not the reader and it does not depend on them. A cell
  /// that an element depending on the reader takes keeps every setter: that element sets the cell
  /// only if the read stands, so its block cannot be what the read is checked against.
  ///
  /// @param element the reader
  /// @param reach what each element depends on, asked only for the elements a cell names
  /// @param composition the composition of the `cells` elements and the settled elements
  /// @param settled the resolutions of the settled elements, by name
  /// @return the blocks the read has to agree with at the cell
  private Collection<String> takingCell(
      String element,
      Reach reach,
      Composition composition,
      Position at,
      SortedMap<String, Resolution> settled) {
    var setting = new TreeMap<String, String>(CodePointOrder.INSTANCE);
    for (Site.Element cells : context.cellsElements()) {
      if (Boxes.contains(cells.box(), new Box(at, at))) {
        setting.put(cells.name(), cells.block());
      }
    }

    settled.forEach((name, resolution) -> {
      SetCell set = resolution.cells().get(at);
      if (set != null) {
        setting.put(name, set.block());
      }
    });

    switch (composition.shared().get(at)) {
      case null -> {}
      case Composition.Outcome.Won won -> {
        String winner = won.source().name();
        if (winner.equals(element)) {
          return List.of();
        }
        if (!reach.dependsOn(winner, element)) {
          return List.of(setting.get(winner));
        }
      }
      case Composition.Outcome.Conflict conflict ->
          setting.keySet().removeIf(name -> !conflict.contenders().contains(name));
    }

    setting.keySet().removeIf(name -> name.equals(element) || reach.dependsOn(element, name));
    return setting.values();
  }

  /// The composition of the `cells` elements and every settled element, which says which of the
  /// elements that set a cell takes it.
  private Composition settledComposition(SortedMap<String, Resolution> settled) {
    var composed = new ArrayList<Composed>();
    settled.forEach((name, resolution) -> composed.add(composed(name, resolution, Carrying.NONE)));
    return composition(composed);
  }

  /// The composition of the `cells` elements and the extension elements given.
  private Composition composition(List<Composed> composed) {
    return Composition.of(
        context.registry(),
        context.payloads(),
        context.merges(),
        context.cellsElements(),
        composed,
        context.partPayloads());
  }

  /// Checks the composed facets supplied to lowerers against the current composition. Each pass
  /// finds all mismatches before withholding any cells, so a reader gets `composed_unsettled` even
  /// if withholding another reader would restore its facet. A failed prerequisite takes precedence
  /// and gives the reader `dependency`.
  ///
  /// Repeat until there are no mismatches, since removing a reader's cells can change other facets.
  ///
  /// @param settling the current results, updated in place for elements refused in each pass
  /// @param dependencies the dependencies of each element
  /// @param failed the elements that failed so far, to which this adds
  private void recheckComposed(
      Settling settling, SortedMap<String, SortedSet<String>> dependencies, Set<String> failed) {
    SortedMap<String, Lowered> lowered = settling.lowered();
    boolean again = !elements.composedGiven().isEmpty();
    while (again) {
      Composition composition = composition(Lowered.composed(List.copyOf(lowered.values())));

      var differing = new TreeSet<String>(CodePointOrder.INSTANCE);

      for (Map.Entry<String, Map<OfComposedFacet, List<SortedMap<Position, SetCell>>>> reader :
          elements.composedGiven().entrySet()) {
        String name = reader.getKey();
        Lowered current = lowered.get(name);
        boolean differs =
            refusedForASpan(current)
                ? differsWithItsCells(name, reader.getValue(), settling)
                : current instanceof Composed
                    && differs(name, reader.getValue(), composition, lowered);
        if (differs) {
          differing.add(name);
        }
      }

      for (String name : differing) {
        failed.add(name);
        lowered.put(
            name, new Unresolved(elements.bound(name).extension(), Cause.COMPOSED_UNSETTLED));
      }

      // An element that depends on a failed one gets `dependency`, though it differs too.
      for (String next : settling.order()) {
        if ((lowered.get(next) instanceof Composed || differing.contains(next))
            && dependsOnFailed(dependencies, next, failed)) {
          failed.add(next);
          lowered.put(next, Unresolved.dependency(elements.bound(next).extension()));
        }
      }

      again = !differing.isEmpty();
    }
  }

  /// Whether the facets given to a reader whose cells a span withholds differ from what the
  /// composition awards with those cells in it, as it would without the span.
  private boolean differsWithItsCells(
      String reader,
      Map<OfComposedFacet, List<SortedMap<Position, SetCell>>> facets,
      Settling settling) {
    var lowered = new TreeMap<String, Lowered>(settling.lowered());
    Resolution resolution =
        Objects.requireNonNull(
            settling.resolutions().get(reader), "a span is judged of a resolution");
    lowered.put(reader, composed(reader, resolution, Carrying.NONE));

    return differs(
        reader, facets, composition(Lowered.composed(List.copyOf(lowered.values()))), lowered);
  }

  /// Compares the supplied facet with the cells the current composition awards to its publisher
  /// under the requested role. A missing publisher is handled by dependency propagation.
  ///
  /// @param reader the name of the reader
  /// @param facets the composed facets the reader's lowerer was given
  private boolean differs(
      String reader,
      Map<OfComposedFacet, List<SortedMap<Position, SetCell>>> facets,
      Composition composition,
      SortedMap<String, Lowered> lowered) {
    Bound element = elements.bound(reader);
    for (Map.Entry<OfComposedFacet, List<SortedMap<Position, SetCell>>> facet : facets.entrySet()) {
      List<String> publishers = element.publishers(facet.getKey());
      for (int index = 0; index < publishers.size(); index++) {
        if (lowered.get(publishers.get(index)) instanceof Composed set
            && !composition
                .awarded(set, facet.getKey().role().text())
                .equals(facet.getValue().get(index))) {
          return true;
        }
      }
    }

    return false;
  }

  /// Replaces a recorded element-specific cause when a direct prerequisite failed in a later check.
  private void failDependentsOfFailed(
      Settling settling,
      SortedMap<String, SortedSet<String>> dependencies,
      SortedSet<String> failed) {
    for (String name : settling.ownCause()) {
      if (dependsOnFailed(dependencies, name, failed)) {
        settling.lowered().put(name, Unresolved.dependency(elements.bound(name).extension()));
      }
    }
  }

  /// Whether the element depends directly on an element in `failed`.
  private static boolean dependsOnFailed(
      SortedMap<String, SortedSet<String>> dependencies, String name, Set<String> failed) {
    return Objects.requireNonNull(dependencies.get(name), "every element has its dependencies")
        .stream()
        .anyMatch(failed::contains);
  }

  /// The elements of the graph that are in a cycle, among them one that depends on itself, and the
  /// others in dependency order.
  private static Schedule schedule(SortedMap<String, SortedSet<String>> dependencies) {
    var cyclic = new TreeSet<String>(CodePointOrder.INSTANCE);

    for (String name : dependencies.keySet()) {
      if (through(name, dependencies).contains(name)) {
        cyclic.add(name);
      }
    }

    // Schedule dependents of cycles so settlement can report their failed prerequisites.
    var waiting = new TreeMap<String, SortedSet<String>>(CodePointOrder.INSTANCE);
    var dependents = new TreeMap<String, List<String>>(CodePointOrder.INSTANCE);
    var ready = new TreeSet<String>(CodePointOrder.INSTANCE);

    dependencies.forEach((name, names) -> {
      if (cyclic.contains(name)) {
        return;
      }

      var pending = new TreeSet<String>(CodePointOrder.INSTANCE);

      for (String dependency : names) {
        if (!cyclic.contains(dependency)) {
          pending.add(dependency);
          dependents.computeIfAbsent(dependency, _ -> new ArrayList<>()).add(name);
        }
      }

      waiting.put(name, pending);
      if (pending.isEmpty()) {
        ready.add(name);
      }
    });

    var order = new ArrayList<String>();
    while (!ready.isEmpty()) {
      String name = ready.pollFirst();
      order.add(name);
      for (String dependent : dependents.getOrDefault(name, List.of())) {
        SortedSet<String> pending =
            Objects.requireNonNull(waiting.get(dependent), "a dependent in no cycle waits");
        pending.remove(name);
        if (pending.isEmpty()) {
          ready.add(dependent);
        }
      }
    }

    return new Schedule(Collections.unmodifiableSortedSet(cyclic), order);
  }
}
