package org.assemblyengine.engine.plan.lower;

import static org.assemblyengine.world.Coordinates.BOTTOM_UP;

import java.util.ArrayDeque;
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
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.language.Site;
import org.assemblyengine.engine.plan.core.Composition;
import org.assemblyengine.engine.plan.core.Lowered;
import org.assemblyengine.engine.plan.core.Lowered.Composed;
import org.assemblyengine.engine.plan.core.Lowered.SetCell;
import org.assemblyengine.engine.plan.core.Lowered.Unresolved;
import org.assemblyengine.engine.plan.lower.Elements.Given;
import org.assemblyengine.engine.space.Boxes;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.read.Read.OfComposedFacet;
import org.assemblyengine.extension.api.read.Read.OfFacet;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.world.physics.GroundRead;
import org.assemblyengine.world.physics.GroundScan;

/// Resolves the lowered elements of a site in dependency order into the cells each sets, and fails
/// the elements that cannot settle.
///
/// The steps run in this order, each reading what the ones before it made: the dependencies the
/// anchors give, the candidate resolutions that read the stored snapshot alone, the dependencies
/// that ground reads add, the resolution of each element in dependency order, and then the fixes
/// that fail an element for what another one did.
final class Settler {
  /// The elements of a graph of dependencies that are in a cycle, and the others in an order where
  /// each comes after every element they depend on, in code point order where that leaves a choice.
  private record Schedule(SortedSet<String> cyclic, List<String> order) {
    private Schedule {
      cyclic = Collections.unmodifiableSortedSet(new TreeSet<>(cyclic));
      order = List.copyOf(order);
    }
  }

  /// The candidate resolutions of the elements, made from the stored snapshot alone.
  ///
  /// @param resolutions the candidates that have no cause but an invalid terminal's, by element
  ///   name
  /// @param reads the ground reads of every candidate made, whether or not it has a cause
  private record Candidates(
      SortedMap<String, Resolution> resolutions, SortedMap<String, List<GroundRead>> reads) {
    private Candidates {
      resolutions = Collections.unmodifiableSortedMap(new TreeMap<>(resolutions));
      reads = Collections.unmodifiableSortedMap(new TreeMap<>(reads));
    }
  }

  /// An element that sets a cell, and what it sets the cell to.
  private record CellSetter(String element, SetCell cell) {}

  /// What resolving the elements in dependency order has made so far. The collections are mutable:
  /// `settleOne` fills them one element at a time.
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

    /// The elements that got a cause of their own after their dependencies settled.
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
    recheckComposed(settling.lowered(), dependencies, settling.order(), failed);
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

  /// The dependencies of each element through named anchors and hosts, an element's own name among
  /// them when its anchors name it. An element whose lowerer the engine did not call, or that it
  /// refused, names no anchor's element.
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

  /// Makes the candidate resolutions, which read the stored snapshot alone, in the order of the
  /// named dependencies. An element whose lowerer gave no forms, or that names an element with no
  /// candidate, has none.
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

  /// The dependencies of each element: the named ones, those through ground reads that another
  /// element's candidate cells change, and those through the elements it reads. An element with an
  /// unknown read has none through reads.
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

  /// Whether a candidate's composed content of a cell a read read changes what the read finds
  /// there: it is ground and the stored snapshot's is not, the reverse, or the stored snapshot
  /// gives the cell no content.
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

  /// Resolves one element against the elements that settled before it, or gives it the first cause
  /// that applies.
  private void settleOne(
      String name, SortedMap<String, SortedSet<String>> dependencies, Settling settling) {
    Site.Extension extension = elements.bound(name).extension();
    if (elements.unknownRead().contains(name)) {
      settling.lowered().put(name, new Unresolved(extension, Cause.UNKNOWN_READ));
      return;
    }

    // An element any of whose dependencies failed gets `dependency` and no other cause, even when
    // its lowerer refused it.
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
      // Only a refusal keeps what its lowerer said, and a read of a required setting what it
      // named: any other cause is the engine's own finding.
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

    // An invalid terminal is a finding the element gets afterward, so the element is settled: it
    // sets its cells for the elements that read them, and keeps no cell of its own.
    if (!resolution.causes().isEmpty()) {
      settling.refuse(name, new Unresolved(extension, resolution.causes()));
      return;
    }

    settling
        .lowered()
        .put(
            name,
            new Composed(
                extension,
                resolution.cells(),
                resolution.outside(),
                resolution.seams(),
                resolution.seamOutside(),
                resolution.guardedFill(),
                elements.bound(name).registration().isDataOnly()));
  }

  /// The element as it is left when its forms are withheld for the cause. Only a refusal keeps what
  /// its lowerer said, and a read of a required setting what it named: any other cause is the
  /// engine's own finding.
  private Unresolved unresolved(Site.Extension extension, Cause cause) {
    if (cause == Cause.REFUSED) {
      return Unresolved.refused(extension, elements.given(extension.name()).refusal());
    }

    return cause == Cause.MISSING_SETTING
        ? Unresolved.missingSetting(
            extension, elements.given(extension.name()).setting().orElseThrow())
        : new Unresolved(extension, cause);
  }

  /// The cause an element whose dependencies all settled gets without its forms being resolved: it
  /// was refused, its lowerer's output broke the extension contract, it reads a facet that never
  /// settles, or it reads the composed facet of an element in phase 2. None when its forms can be
  /// resolved.
  private Optional<Cause> unlowerableCause(String name, SortedMap<String, Resolution> resolutions) {
    Given element = elements.given().get(name);
    if (element != null && element.forms().isEmpty()) {
      // A read through a member the design left out refuses the element with `dependency`, and the
      // read of a required setting the site wrote no block for with `missing_setting`; the first
      // of them stands, unless a facet it read before that comes out unsettled, which is the first
      // refusal.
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

  /// Resolves the forms of an element that settled everything it depends on, against the cells of
  /// the elements it depends on, the last resolved of them first.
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

  /// Whether a facet the element's lowerer was given differs from the cells its publisher's
  /// resolution sets under the read's role, or from their composed contents. An element whose
  /// lowerer read through a member the design left out is judged by the facets it read before that
  /// read alone.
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

  /// The block a read takes for a cell: that of the last resolved of the elements the read's
  /// element depends on that sets the cell, or else the stored snapshot's.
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

  /// Fails the settled elements that see ground another element changes. The elements resolved so
  /// far are the settled ones. One whose read reaches a cell that a `cells` element, or a settled
  /// element it does not depend on, changes gets `unseen_ground`, and one that depends on an
  /// element with a finding gets `dependency` and no other cause. A settled element with an invalid
  /// terminal's cause keeps it, and its cells count for the others. The order puts each after its
  /// dependencies.
  ///
  /// @return the elements that failed
  private SortedSet<String> failUnseen(
      Settling settling, SortedMap<String, SortedSet<String>> dependencies) {
    var failed = new TreeSet<String>(CodePointOrder.INSTANCE);

    for (String name : settling.order()) {
      Cause cause;
      if (dependsOnFailed(dependencies, name, failed)) {
        cause = Cause.DEPENDENCY;
      } else if (settling.lowered().get(name) instanceof Unresolved) {
        // A terminal's cause is the element's own and no other joins it, but its dependents fail
        // for it.
        failed.add(name);
        continue;
      } else if (unseen(name, through(name, dependencies), settling.resolutions())) {
        cause = Cause.UNSEEN_GROUND;
        // A dependency that fails afterward, in the composed recheck, replaces this cause.
        settling.ownCause().add(name);
      } else {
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

  /// Whether a read of the settled element's ground anchors reads a cell inside the bounds that a
  /// `cells` element, or another settled element the element does not depend on, sets to a block
  /// that is ground for the read where the read took one that is not, or the reverse. A settled
  /// element's read took ground at the last cell it read alone, since it stops at the first ground
  /// cell and got no cause.
  ///
  /// @param through the elements the element depends on, directly or through others
  /// @param settled the resolutions of the settled elements, by name
  private boolean unseen(
      String element, SortedSet<String> through, SortedMap<String, Resolution> settled) {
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
        for (Site.Element other : context.cellsElements()) {
          if (Boxes.contains(other.box(), cell)
              && GroundScan.ground(read.passes(), other.block()) != took) {
            return true;
          }
        }

        for (Map.Entry<String, Resolution> other : settled.entrySet()) {
          SetCell set = other.getValue().cells().get(at);
          if (set != null
              && !other.getKey().equals(element)
              && !through.contains(other.getKey())
              && GroundScan.ground(read.passes(), set.block()) != took) {
            return true;
          }
        }
      }
    }

    return false;
  }

  /// Fails each element whose lowerer was given a composed facet that differs from what the
  /// composition of every element that sets cells awards the publisher under the role, with
  /// `composed_unsettled`, and each element that depends on a failed one with `dependency`. Each
  /// pass fails every element whose facet differs from that pass's composition, whatever the names,
  /// and then an element that fails sets no cell, which can change what the composition awards, so
  /// the composition is made again until no facet differs; the composition the last pass makes is
  /// the cell planner's.
  ///
  /// @param lowered what each element lowered to, which this replaces for the elements it fails
  /// @param dependencies the dependencies of each element
  /// @param order the elements that resolved, each after its dependencies
  /// @param failed the elements that failed so far, to which this adds
  private void recheckComposed(
      SortedMap<String, Lowered> lowered,
      SortedMap<String, SortedSet<String>> dependencies,
      List<String> order,
      Set<String> failed) {
    boolean again = !elements.composedGiven().isEmpty();
    while (again) {
      Composition composition =
          Composition.of(
              context.registry(),
              context.payloads(),
              context.merges(),
              context.cellsElements(),
              Lowered.composed(List.copyOf(lowered.values())),
              context.partPayloads());

      var differing = new TreeSet<String>(CodePointOrder.INSTANCE);

      for (Map.Entry<String, Map<OfComposedFacet, List<SortedMap<Position, SetCell>>>> reader :
          elements.composedGiven().entrySet()) {
        if (lowered.get(reader.getKey()) instanceof Composed
            && differs(reader.getKey(), reader.getValue(), composition, lowered)) {
          differing.add(reader.getKey());
        }
      }

      for (String name : differing) {
        failed.add(name);
        lowered.put(
            name, new Unresolved(elements.bound(name).extension(), Cause.COMPOSED_UNSETTLED));
      }

      // An element that depends on a failed one gets `dependency`, though it differs too.
      for (String next : order) {
        if ((lowered.get(next) instanceof Composed || differing.contains(next))
            && dependsOnFailed(dependencies, next, failed)) {
          failed.add(next);
          lowered.put(next, Unresolved.dependency(elements.bound(next).extension()));
        }
      }

      again = !differing.isEmpty();
    }
  }

  /// Whether a composed facet a reader's lowerer was given differs from what the composition awards
  /// its publisher under the read's role. Every publisher of a reader that set cells did so too,
  /// since an element that depends on one that failed has failed.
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

  /// Gives `dependency` to each element that got a cause of its own before a dependency of it
  /// failed here.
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

    // Each element in no cycle waits on its dependencies that are in none, and one in a cycle is
    // never scheduled.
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
