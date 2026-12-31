package org.assemblyengine.engine.plan.lower;

import static org.assemblyengine.world.Coordinates.BOTTOM_UP;
import static org.assemblyengine.world.physics.GroundScan.ground;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.SortedMap;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.BinaryOperator;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.plan.compose.Lowered.Carrying;
import org.assemblyengine.engine.plan.compose.Lowered.Guard;
import org.assemblyengine.engine.plan.compose.Lowered.GuardedFill;
import org.assemblyengine.engine.plan.lower.CellGeometry.Seams;
import org.assemblyengine.engine.plan.lower.CellGeometry.SlotPoints;
import org.assemblyengine.engine.plan.lower.FormedCells.Membership;
import org.assemblyengine.engine.space.Boxes;
import org.assemblyengine.engine.space.CellTree;
import org.assemblyengine.extension.api.Role;
import org.assemblyengine.extension.api.SpatialClass;
import org.assemblyengine.extension.api.lowering.Anchor;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.Part;
import org.assemblyengine.extension.api.lowering.Section;
import org.assemblyengine.extension.api.lowering.Slot;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Path;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.extension.api.space.Side;
import org.assemblyengine.extension.api.space.lines.Band;
import org.assemblyengine.world.physics.FloatingComponents;
import org.assemblyengine.world.physics.GroundRead;
import org.assemblyengine.world.physics.GroundScan;

/// Resolves the anchors, marks and slots of a list of forms and records the winning contribution to
/// each cell and the seams inside the site. An out-of-bounds cell contribution is recorded
/// separately so the planner can withhold an element even when it has usable geometry during
/// settlement. A plan and a solver's own lowering both take their cells from here.
final class FormResolver {
  /// A part or clear at one cell, with the form index used to break ties.
  ///
  /// @param part the part as its form turns it, or none for a clear
  record Contribution(Optional<Part> part, int index) {}

  /// The highest-ranking contribution to a cell from one varying sweep.
  private record Won(Part part, VaryingSweep.Rank rank) {
    /// Compares spatial class and tag first, then the sweep's contribution order.
    boolean outranks(Won other) {
      int rank = CellGeometry.PART_RANK.compare(part, other.part());
      return rank > 0
          || (rank == 0 && VaryingSweep.Rank.ORDER.compare(this.rank, other.rank()) > 0);
    }

    boolean air() {
      return FloatingComponents.air(part.content().block());
    }
  }

  /// Any part beats a clear. Parts rank by spatial class, then by tag in code point order. The
  /// later form wins a tie.
  private static final Comparator<Contribution> RANK =
      Comparator.comparing((Contribution c) -> c.part().isPresent())
          // A clear has no class, and the rule above has ranked it already.
          .thenComparing(c -> c.part().map(p -> p.role().spatialClass()).orElse(SpatialClass.EARTH))
          .thenComparing(c -> c.part().map(Part::tag).orElse(""), CodePointOrder.INSTANCE)
          .thenComparingInt(Contribution::index);

  private static final BinaryOperator<Contribution> HIGHEST = BinaryOperator.maxBy(RANK);

  private final FormContext context;
  private final CellGeometry geometry;
  private final CurvedGeometry curved;

  /// A resolver of forms inside the context's bounds.
  FormResolver(FormContext context) {
    this.context = context;
    this.geometry = new CellGeometry(context.bounds());
    this.curved = new CurvedGeometry(context.bounds());
  }

  /// Resolves the forms, whose later entries win a tie for a cell.
  ///
  /// @param named the resolutions a named anchor may name, by element
  /// @param content the block a ground read takes for a cell, empty when it takes no content
  /// @param owned whether a role's parts contribute
  Formed formed(
      List<Form> forms,
      SortedMap<String, Resolution> named,
      Function<Position, Optional<String>> content,
      Predicate<Role> owned) {
    return new Pass(forms, named, content, owned).resolve();
  }

  /// Accumulates one resolution with a fixed role filter.
  private final class Pass {
    private final List<Form> forms;
    private final SortedMap<String, Resolution> named;
    private final Function<Position, Optional<String>> content;
    private final Predicate<Role> owned;
    private final SortedSet<Cause> causes = new TreeSet<>();
    private final SortedMap<String, Position> marks = new TreeMap<>(CodePointOrder.INSTANCE);
    private final SortedMap<String, SlotPoints> slots = new TreeMap<>(CodePointOrder.INSTANCE);
    private final SortedMap<Position, Contribution> highest = new TreeMap<>(BOTTOM_UP);
    private final List<GroundRead> reads = new ArrayList<>();
    private final SortedSet<Position> seams = new TreeSet<>(BOTTOM_UP);
    // The position of every anchor that resolved, which a terminal is judged against.
    private final Map<Anchor, Position> anchored = new LinkedHashMap<>();
    private boolean outside;
    private boolean seamOutside;
    private boolean unknownFill;
    private boolean skippedFill;
    private final List<Guard> guards = new ArrayList<>();
    // The cells of given positions that lie outside the site, and whether a sweep that leaves the
    // site gave the pass none of its cells. Only spans ask.
    private final SortedSet<Position> beyond = new TreeSet<>(BOTTOM_UP);
    private boolean unlisted;

    /// A resolution of the forms.
    ///
    /// @param named the resolutions a named anchor may name, by element
    /// @param content the block a ground read takes for a cell, empty when it takes no content
    /// @param owned whether the element owns a role, which a part's must be to contribute
    Pass(
        List<Form> forms,
        SortedMap<String, Resolution> named,
        Function<Position, Optional<String>> content,
        Predicate<Role> owned) {
      this.forms = forms;
      this.named = named;
      this.content = content;
      this.owned = owned;
    }

    /// Adds the contributions of the forms in their order.
    private void addAll() {
      for (int index = 0; index < forms.size(); index++) {
        add(forms.get(index), index);
      }
    }

    /// Resolves the forms in their order.
    Formed resolve() {
      addAll();

      // A terminal can be checked only against successfully resolved forms.
      if (causes.isEmpty()) {
        terminals();
      }
      // An element with a cause sets no cell, so nothing judges its spans or counts its carriers.
      Carrying carrying =
          causes.isEmpty() ? Carrying.of(forms, owned, emptySpans()) : Carrying.NONE;

      GuardedFill guardedFill =
          unknownFill || skippedFill
              ? new GuardedFill(unknownFill, skippedFill, guards)
              : GuardedFill.NONE;
      return new Formed(
          Collections.unmodifiableSortedSet(causes),
          Collections.unmodifiableSortedMap(marks),
          Collections.unmodifiableSortedMap(slots),
          Collections.unmodifiableSortedMap(highest),
          takes(),
          outside,
          Collections.unmodifiableList(reads),
          Collections.unmodifiableSortedSet(seams),
          seamOutside,
          guardedFill,
          carrying);
    }

    /// Read declarations from the original forms. Only the part that won a cell can take it. Keep
    /// even an empty declaration so a filtered role cannot hide an invalid member.
    private List<Formed.Take> takes() {
      var placed = new ArrayList<Formed.Take>();
      for (int index = 0; index < forms.size(); index++) {
        Form form = forms.get(index);
        if (form instanceof Form.Cells cells) {
          place(placed, index, cells.takes(), Optional::of);
        } else if (form instanceof Form.Stamp stamp) {
          Position origin = anchored.get(stamp.origin());
          place(
              placed,
              index,
              stamp.takes(),
              offset ->
                  origin == null
                      ? Optional.empty()
                      : CellGeometry.stamped(origin, offset, stamp.turns()));
        }
      }
      return List.copyOf(placed);
    }

    /// Translate each declaration separately and keep its winning cells in final position order.
    private void place(
        List<Formed.Take> placed,
        int index,
        List<Form.Take> takes,
        Function<Position, Optional<Position>> position) {
      for (Form.Take take : takes) {
        var positions = new TreeSet<Position>(BOTTOM_UP);
        for (Position offset : take.positions()) {
          position
              .apply(offset)
              .ifPresent(at -> {
                Contribution winner = highest.get(at);
                if (winner != null && winner.index() == index) {
                  positions.add(at);
                }
              });
        }
        placed.add(new Formed.Take(take.member(), List.copyOf(positions)));
      }
    }

    /// Applies the role filter before adding the form's contributions.
    private void add(Form given, int index) {
      Optional<Form> kept = kept(given);
      if (kept.isEmpty()) {
        return;
      }

      switch (kept.get()) {
        case Form.Solid solid ->
            box(solid.box(), new Contribution(Optional.of(solid.part()), index));
        case Form.GuardedSolid solid -> guardedSolid(solid, index);
        case Form.Clear clear -> box(clear.box(), new Contribution(Optional.empty(), index));
        case Form.Cells cells -> {
          // A map's own order is not fixed, so its parts are taken in position order.
          var parts = new TreeMap<Position, Part>(BOTTOM_UP);
          parts.putAll(cells.parts());
          parts.forEach((at, part) -> cell(at, new Contribution(Optional.of(part), index)));
        }
        case Form.Mark mark -> anchor(mark.at()).ifPresent(at -> marks.put(mark.name().text(), at));
        case Form.Stamp stamp -> stamp(stamp, index);
        case Form.Sweep sweep -> sweep(sweep, (Form.Sweep) given, index);
        case Form.Columns columns -> columns(columns, index);
        case Form.Removal removal -> removal(removal, index);
        // Features are published during lowering. Terminals and spans need the completed geometry,
        // and the planner reads spans and carriers from the forms.
        case Form.Feature _, Form.Terminal _, Form.Span _, Form.Carrier _ -> {}
      }
    }

    /// Tests terminal membership against the original forms. Skip a terminal if membership is
    /// unknown at its cell or its facing neighbor. For the first invalid terminal, an unset
    /// terminal cell gives `terminal_outside` and takes precedence over `terminal_inward`. A valid
    /// terminal produces a seam only when the pass retains the cell it stands on.
    private void terminals() {
      var formed = new FormedCells(forms, anchored, context);
      for (Form form : forms) {
        if (!(form instanceof Form.Terminal terminal)) {
          continue;
        }

        Optional<Position> neighbor = CellGeometry.beyond(terminal.at(), terminal.facing());
        Membership at = formed.membership(terminal.at());
        Membership beyond = neighbor.map(formed::membership).orElse(Membership.UNSET);
        if (at == Membership.INDETERMINATE || beyond == Membership.INDETERMINATE) {
          continue;
        }
        if (at == Membership.UNSET || beyond == Membership.SET) {
          causes.add(at == Membership.UNSET ? Cause.TERMINAL_OUTSIDE : Cause.TERMINAL_INWARD);
          return;
        }

        if (highest.containsKey(terminal.at())) {
          Optional<Position> seam =
              neighbor.filter(cell -> Boxes.contains(context.bounds(), new Box(cell, cell)));
          if (seam.isPresent()) {
            seams.add(seam.orElseThrow());
          } else {
            seamOutside = true;
          }
        }
      }
    }

    /// The labels of the spans with a box that holds no cell the forms can set, counted before the
    /// role filter. None are given for an element that sets a cell outside the site, which `AE5001`
    /// reports, or with a sweep whose cells are not known because it leaves the site. The cost
    /// follows the forms and their cells, never the volume of a span's box, which may reach to the
    /// ends of the coordinates.
    private SortedSet<String> emptySpans() {
      var labels = new TreeSet<String>(CodePointOrder.INSTANCE);
      if (outside) {
        return labels;
      }

      List<Box> stated = statedBoxes();
      var spans = new ArrayList<Form.Span>();
      for (Form form : forms) {
        if (form instanceof Form.Span span
            && stated.stream().noneMatch(box -> Boxes.overlaps(box, span.box()))) {
          spans.add(span);
        }
      }
      List<Form.Span> missed = missed(spans, highest.keySet());
      if (missed.isEmpty()) {
        return labels;
      }

      // A span over cells of dropped roles alone holds cells, so the forms are resolved again with
      // every role.
      var whole = new Pass(forms, named, content, _ -> true);
      whole.addAll();
      if (!whole.unlisted) {
        var cells = new ArrayList<>(whole.highest.keySet());
        cells.addAll(whole.beyond);
        missed(missed, cells).forEach(span -> labels.add(span.label()));
      }

      return labels;
    }

    /// The boxes of the forms that can set every cell of their box, whatever their role, wherever
    /// the bounds are and whatever stands there.
    private List<Box> statedBoxes() {
      var stated = new ArrayList<Box>();
      for (Form form : forms) {
        switch (form) {
          case Form.Solid solid -> stated.add(solid.box());
          case Form.GuardedSolid solid -> stated.add(solid.box());
          case Form.Clear clear -> stated.add(clear.box());
          case Form.Columns columns -> stated.add(columns.box());
          case Form.Removal removal -> stated.add(removal.box());
          case Form.Cells _,
              Form.Stamp _,
              Form.Sweep _,
              Form.Mark _,
              Form.Feature _,
              Form.Terminal _,
              Form.Span _,
              Form.Carrier _ -> {}
        }
      }

      return stated;
    }

    /// The spans whose box holds none of the cells, which are distinct.
    private static List<Form.Span> missed(List<Form.Span> spans, Collection<Position> cells) {
      if (spans.isEmpty()) {
        return spans;
      }

      var tree = new CellTree(List.copyOf(cells));
      return spans.stream().filter(span -> !tree.any(span.box())).toList();
    }

    /// Records that a sweep leaves the site, or cannot be laid as far as it goes, and gives none of
    /// its cells.
    private void leaves() {
      outside = true;
      unlisted = true;
    }

    /// Drops contributions from unowned roles. Sweep paths and slots remain available for part
    /// elements.
    private Optional<Form> kept(Form form) {
      return switch (form) {
        case Form.Solid solid ->
            owned.test(solid.part().role()) ? Optional.of(form) : Optional.empty();
        case Form.GuardedSolid solid ->
            owned.test(solid.part().role()) ? Optional.of(form) : Optional.empty();
        case Form.Columns columns ->
            owned.test(columns.part().role()) ? Optional.of(form) : Optional.empty();
        case Form.Cells cells -> Optional.of(new Form.Cells(kept(cells.parts())));
        case Form.Stamp stamp ->
            Optional.of(new Form.Stamp(stamp.origin(), stamp.turns(), kept(stamp.parts())));
        case Form.Sweep sweep ->
            Optional.of(
                new Form.Sweep(
                    sweep.path(),
                    sweep.radii(),
                    sweep.laying(),
                    sweep.profile().stream()
                        .filter(section -> owned.test(section.part().role()))
                        .toList(),
                    sweep.slots(),
                    sweep.keys(),
                    sweep.braces()));
        case Form.Clear _,
            Form.Removal _,
            Form.Mark _,
            Form.Feature _,
            Form.Terminal _,
            Form.Span _,
            Form.Carrier _ ->
            Optional.of(form);
      };
    }

    /// The parts of a map under a role the element owns.
    private Map<Position, Part> kept(Map<Position, Part> parts) {
      var kept = new LinkedHashMap<Position, Part>();
      parts.forEach((at, part) -> {
        if (owned.test(part.role())) {
          kept.put(at, part);
        }
      });

      return kept;
    }

    /// The position an anchor resolves to, or none when the element gets a cause for it.
    private Optional<Position> anchor(Anchor anchor) {
      Optional<Position> position =
          switch (anchor) {
            case Anchor.At at -> Optional.of(at.position());
            case Anchor.Named mark -> {
              Resolution resolution = named.get(mark.element().text());
              Position at = resolution == null ? null : resolution.marks().get(mark.mark().text());
              if (at == null) {
                causes.add(Cause.UNKNOWN_ANCHOR);
              }
              yield Optional.ofNullable(at);
            }
            case Anchor.GroundBelow below ->
                anchor(below.from()).flatMap(start -> groundBelow(start, below.passes()));
          };

      position.ifPresent(at -> anchored.put(anchor, at));
      return position;
    }

    /// Keeps the scan even when it finds no ground so settlement can discover setters that would
    /// change its result.
    private Optional<Position> groundBelow(Position start, List<String> passes) {
      GroundScan scan = GroundScan.below(start, passes, context.minY(), content);
      reads.add(scan.read());

      return switch (scan) {
        case GroundScan.Found found -> Optional.of(found.ground());
        case GroundScan.Missing missing -> {
          causes.add(CellGeometry.cause(missing.reason()));
          yield Optional.empty();
        }
      };
    }

    /// Rotates each part's content and offset. An unrepresentable coordinate counts as outside the
    /// site.
    private void stamp(Form.Stamp stamp, int index) {
      var parts = new TreeMap<Position, Part>(BOTTOM_UP);
      stamp.parts().forEach((at, part) -> parts.put(at, turned(part, stamp.turns())));

      Optional<Position> origin = anchor(stamp.origin());
      if (origin.isEmpty()) {
        return;
      }

      parts.forEach((offset, part) -> {
        Optional<Position> at = CellGeometry.stamped(origin.get(), offset, stamp.turns());
        if (at.isPresent()) {
          cell(at.get(), new Contribution(Optional.of(part), index));
        } else {
          outside = true;
        }
      });
    }

    /// Rotates directional state. A nonzero turn records `undeclared_direction` if directional
    /// state cannot be rotated or the part has payload text.
    private Part turned(Part part, int turns) {
      BlockRotation.Turned rotated = BlockRotation.turned(part, turns, context.registry());
      if (rotated.undeclared()) {
        causes.add(Cause.UNDECLARED_DIRECTION);
      }

      return rotated.part();
    }

    /// Resolves the path before laying the sweep. Slot points can survive role filtering even when
    /// no sections remain.
    ///
    /// @param given the original sweep, used for path validation and hole filling
    private void sweep(Form.Sweep sweep, Form.Sweep given, int index) {
      var path = new ArrayList<Position>();

      for (Anchor anchor : sweep.path()) {
        anchor(anchor).ifPresent(path::add);
      }

      if (path.size() != sweep.path().size()) {
        return;
      }

      if (VaryingSweep.varies(given)) {
        variedSweep(given, path, index);
        return;
      }

      // Validate band offsets before choosing segmented or walked laying or using the filtered
      // profile.
      if (given.profile().stream().anyMatch(section -> HoleFill.past(section.across()))) {
        causes.add(Cause.UNFIT_PATH);
        return;
      }

      if (sweep.laying() == Path.Laying.WALKED) {
        walkedSweep(sweep, given.profile(), path, index);
        return;
      }

      for (Slot slot : sweep.slots()) {
        slots.put(slot.name().text(), geometry.slotPoints(path, slot));
      }

      List<Section> profile = sweep.profile();
      if (profile.isEmpty()) {
        return;
      }

      Optional<SortedMap<Position, Integer>> laid =
          geometry
              .laid(path, profile)
              .flatMap(lines ->
                  filled(
                      new Path(path, sweep.radii(), Path.Laying.SEGMENTED),
                      given.profile(),
                      profile,
                      lines));
      if (laid.isEmpty()) {
        leaves();
        return;
      }

      laid.get()
          .forEach((at, section) ->
              cell(at, new Contribution(Optional.of(profile.get(section).part()), index)));

      Seams found = geometry.seams(path, profile);
      seams.addAll(found.cells());
      seamOutside |= found.outside();
    }

    /// Merges hole fills with the fixed profile's lines using the same section ranking. An
    /// out-of-bounds hole prevents the sweep from emitting cells.
    ///
    /// @param given the original profile, whose runs define the holes
    /// @param profile the retained sections, indexed by the line and hole contributions
    private Optional<SortedMap<Position, Integer>> filled(
        Path path, List<Section> given, List<Section> profile, SortedMap<Position, Integer> lines) {
      Predicate<Section> kept = section -> owned.test(section.part().role());
      return HoleFill.fixed(path, given, kept, context.bounds())
          .map(holes -> {
            var cells = new TreeMap<Position, Integer>(lines);
            for (HoleFill.Filled hole : holes) {
              cells.merge(
                  hole.at(),
                  hole.section(),
                  (was, now) -> CellGeometry.outranks(profile, now, was) ? now : was);
            }
            return cells;
          });
    }

    /// Checks the original sweep's geometry before filtering unowned contributions. An
    /// out-of-bounds contribution from a retained part prevents the sweep from emitting cells.
    ///
    /// @param given the sweep as the lowerer returned it
    private void variedSweep(Form.Sweep given, List<Position> corners, int index) {
      switch (VaryingSweep.lay(given, corners)) {
        case VaryingSweep.Laying.Refused refused -> causes.addAll(refused.causes());
        case VaryingSweep.Laying.Beyond _ -> outside = true;
        case VaryingSweep.Laying.Laid laid -> variedCells(given, laid.sweep(), corners, index);
      }
    }

    /// Resolves slots independently and publishes the sweep's cells and seams only after all
    /// retained contributions fit.
    private void variedCells(
        Form.Sweep given, VaryingSweep sweep, List<Position> corners, int index) {
      for (Slot slot : given.slots()) {
        slots.put(slot.name().text(), points(given, sweep, corners, slot));
      }

      var taken = new Taken(corners);
      boolean inside;
      try {
        inside =
            sweep.sectionCells(taken)
                && sweep.braceCells(taken)
                && sweep.fillCells(taken, holes(sweep.path()));
      } catch (IllegalArgumentException tooFar) {
        // A path coordinate that overflows long is outside the site.
        inside = false;
      }

      if (!inside) {
        leaves();
        return;
      }

      taken
          .settled()
          .forEach((at, won) -> cell(at, new Contribution(Optional.of(won.part()), index)));
      seams.addAll(taken.seams);
      seamOutside |= taken.seamOutside;
    }

    /// Reuses each run's band across stations and limits its hole search to the area near the site.
    private VaryingSweep.Holes holes(Path path) {
      var bands = new LinkedHashMap<HoleFill.Run, Band>();
      return (run, x, z) ->
          bands
              .computeIfAbsent(run, r -> Band.near(path, r.from(), r.to(), context.bounds()))
              .holes(x, z);
    }

    /// Locates a slot on its followed section, or on the path when the slot follows none.
    private SlotPoints points(
        Form.Sweep given, VaryingSweep sweep, List<Position> corners, Slot slot) {
      if (slot.follows().isEmpty()) {
        return given.laying() == Path.Laying.WALKED
            ? curved.slotPoints(new CurvedGeometry.Lines(sweep.path()), slot)
            : geometry.slotPoints(corners, slot);
      }

      try {
        return sweep.points(slot, context.bounds());
      } catch (IllegalArgumentException tooFar) {
        return new SlotPoints(true, List.of());
      }
    }

    /// A walked path that cannot carry the original profile gives `unfit_path` and contributes no
    /// cells.
    ///
    /// @param given the profile as the lowerer returned it
    private void walkedSweep(
        Form.Sweep sweep, List<Section> given, List<Position> path, int index) {
      switch (curved.lay(path, sweep.radii(), sweep.laying(), given)) {
        case CurvedGeometry.Laid.Unfit _ -> causes.add(Cause.UNFIT_PATH);
        case CurvedGeometry.Laid.Within within ->
            walkedCells(sweep, given, path, within.lines(), index);
      }
    }

    /// Finds the points of the slots of a walked sweep and gives the cells of its sections and the
    /// holes they fill.
    ///
    /// @param given the profile as the lowerer returned it
    private void walkedCells(
        Form.Sweep sweep,
        List<Section> given,
        List<Position> path,
        CurvedGeometry.Lines lines,
        int index) {
      List<Section> profile = sweep.profile();
      for (Slot slot : sweep.slots()) {
        slots.put(slot.name().text(), curved.slotPoints(lines, slot));
      }

      Optional<SortedMap<Position, Integer>> laid =
          curved
              .sections(lines, profile)
              .flatMap(cells -> filled(lines.path(), given, profile, cells));
      if (laid.isEmpty()) {
        leaves();
        return;
      }

      laid.get()
          .forEach((at, section) ->
              cell(at, new Contribution(Optional.of(profile.get(section).part()), index)));

      Seams found = curved.seams(path, lines, profile);
      seams.addAll(found.cells());
      seamOutside |= found.outside();
    }

    /// Collects retained contributions and seams before publishing the sweep's cells. An
    /// unrepresentable or out-of-bounds cell from a retained part stops collection. Seam bounds are
    /// tracked independently.
    private final class Taken implements VaryingSweep.Contributions {
      private final SortedMap<Position, Won> cells = new TreeMap<>(BOTTOM_UP);
      private final SortedMap<Position, Won> joints = new TreeMap<>(BOTTOM_UP);
      private final SortedSet<Position> seams = new TreeSet<>(BOTTOM_UP);
      private final long[] start;
      private final long[] end;
      private boolean seamOutside;

      Taken(List<Position> corners) {
        int last = corners.size() - 1;
        this.start = CellGeometry.facing(corners.get(0), corners.get(1));
        this.end = CellGeometry.facing(corners.get(last - 1), corners.get(last));
      }

      @Override
      public boolean column(
          Position cell, long bottom, long top, Part part, VaryingSweep.Rank rank) {
        if (!owned.test(part.role())) {
          return true;
        }

        Optional<long[]> heights = heights(cell, bottom, top);
        if (heights.isEmpty() || !within(new Position(cell.x(), heights.get()[0], cell.z()))) {
          return false;
        }

        // Stop before incrementing past Long.MAX_VALUE.
        for (long y = heights.get()[0]; y <= heights.get()[1]; y++) {
          take(new Position(cell.x(), y, cell.z()), part, rank);
          if (y == heights.get()[1]) {
            break;
          }
        }
        return true;
      }

      // Only retained parts can make an unrepresentable column fail the sweep.
      @Override
      public boolean past(Position cell, long bottom, long top, Part part, VaryingSweep.Rank rank) {
        return !owned.test(part.role());
      }

      @Override
      public boolean segment(
          Position from, Position to, Part part, int turns, VaryingSweep.Rank rank) {
        if (!owned.test(part.role())) {
          return true;
        }

        if (!within(from) || !within(to)) {
          return false;
        }

        Part turnedPart = turned(part, turns);
        CellGeometry.segment(from, to).forEach(at -> take(at, turnedPart, rank));
        return true;
      }

      // The joints lie between the two ends, so they are inside the bounds when both ends are. A
      // line with an end outside can be far too long to list.
      @Override
      public boolean joints(Joints joints, Part part, int turns, VaryingSweep.Rank rank) {
        if (!owned.test(part.role()) || joints.none()) {
          return true;
        }

        if (!within(joints.low()) || !within(joints.high())) {
          return false;
        }

        Part turnedPart = turned(part, turns);
        joints.cells().forEach(at -> take(this.joints, at, turnedPart, rank));
        return true;
      }

      @Override
      public boolean beyond() {
        return false;
      }

      @Override
      public void end(Position cell, long bottom, long top, Part part, VaryingSweep.End which) {
        if (!owned.test(part.role())) {
          return;
        }

        long[] facing = which == VaryingSweep.End.FIRST ? start : end;
        long[] heights = heights(cell, bottom, top).orElse(new long[0]);
        Optional<Position> past =
            heights.length == 0
                ? Optional.empty()
                : CellGeometry.beyond(
                        new Position(cell.x(), heights[0], cell.z()), side(which, facing))
                    .filter(this::within);
        if (past.isEmpty()) {
          seamOutside = true;
          return;
        }

        Position seam = past.orElseThrow();
        // Stop before incrementing past Long.MAX_VALUE.
        for (long y = heights[0]; y <= heights[1]; y++) {
          seams.add(new Position(seam.x(), y, seam.z()));
          if (y == heights[1]) {
            break;
          }
        }
      }

      /// Computes the column's inclusive heights. If either endpoint overflows or falls outside the
      /// site's vertical bounds, the column cannot fit.
      private Optional<long[]> heights(Position cell, long bottom, long top) {
        try {
          long low = Math.addExact(cell.y(), bottom);
          long high = Math.addExact(cell.y(), top);
          Box bounds = context.bounds();
          boolean inside = low >= bounds.min().y() && high <= bounds.max().y();
          return inside ? Optional.of(new long[] {low, high}) : Optional.empty();
        } catch (ArithmeticException tooFar) {
          return Optional.empty();
        }
      }

      /// The side a step past an end goes: against the facing at the first, with it at the last.
      private static Side side(VaryingSweep.End which, long[] facing) {
        long way = which == VaryingSweep.End.FIRST ? -1 : 1;
        long x = way * facing[0];
        long z = way * facing[1];
        if (x != 0) {
          return x > 0 ? Side.EAST : Side.WEST;
        }
        return z > 0 ? Side.SOUTH : Side.NORTH;
      }

      private boolean within(Position cell) {
        return Boxes.contains(context.bounds(), new Box(cell, cell));
      }

      /// Takes a part for a cell unless the part there ranks higher.
      private void take(Position at, Part part, VaryingSweep.Rank rank) {
        take(cells, at, part, rank);
      }

      private static void take(
          SortedMap<Position, Won> taken, Position at, Part part, VaryingSweep.Rank rank) {
        taken.merge(at, new Won(part, rank), (was, now) -> now.outranks(was) ? now : was);
      }

      /// The part of each cell, once the sweep has given everything. A joint takes no cell that has
      /// a block already, so that it cannot replace the chord beside the foot of its line. Air
      /// would leave the line open there, so against air it ranks by its own part.
      private SortedMap<Position, Won> settled() {
        joints.forEach((at, joint) ->
            cells.merge(at, joint, (was, now) -> was.air() && now.outranks(was) ? now : was));
        return cells;
      }
    }

    /// Requires the entire column box to fit before reading snapshot ground.
    private void columns(Form.Columns columns, int index) {
      Box box = columns.box();
      if (!Boxes.contains(context.bounds(), box)) {
        outside = true;
        return;
      }

      var contribution = new Contribution(Optional.of(columns.part()), index);
      // Each loop ends at its last value itself, which can be the edge of what a `long` holds.
      for (long z = box.min().z(); z <= box.max().z(); z++) {
        for (long x = box.min().x(); x <= box.max().x(); x++) {
          column(columns, contribution, x, z);
          if (x == box.max().x()) {
            break;
          }
        }
        if (z == box.max().z()) {
          break;
        }
      }
    }

    /// Fills one column down to the first ground cell, which stays in place. Missing snapshot
    /// content stops the column with `unknown_ground`.
    private void column(Form.Columns columns, Contribution contribution, long x, long z) {
      Box box = columns.box();
      for (long y = box.max().y(); y >= box.min().y(); y--) {
        var at = new Position(x, y, z);
        Optional<String> block = context.stored(at);
        if (block.isEmpty()) {
          causes.add(Cause.UNKNOWN_GROUND);
          break;
        }

        if (ground(columns.passes(), block.get())) {
          break;
        }

        highest.merge(at, contribution, HIGHEST);
        if (y == box.min().y()) {
          break;
        }
      }
    }

    /// Clears cells whose blocks match the removal list. It also contributes a clear for uncaptured
    /// cells so the planner can report unknown content.
    private void removal(Form.Removal removal, int index) {
      Box box = removal.box();
      if (!Boxes.contains(context.bounds(), box)) {
        outside = true;
        return;
      }

      var clear = new Contribution(Optional.empty(), index);
      eachCell(
          box.min(),
          box.max(),
          at -> {
            Optional<String> block = context.stored(at);
            if (block.filter(value -> !removal.blocks().contains(value)).isEmpty()) {
              highest.merge(at, clear, HIGHEST);
            }
          });
    }

    /// Ranks matching guarded fill cells and records misses without adding competing parts.
    private void guardedSolid(Form.GuardedSolid solid, int index) {
      Box box = solid.box();
      if (!Boxes.contains(context.bounds(), box)) {
        outside = true;
        return;
      }

      Part part = solid.part();
      guards.add(new Guard(box, part.content().block(), Resolver.standing(part)));
      var fill = new Contribution(Optional.of(solid.part()), index);
      eachCell(
          box.min(),
          box.max(),
          at -> {
            Optional<String> block = context.stored(at);
            if (block.isEmpty()) {
              unknownFill = true;
            } else if (solid.over().contains(block.get())) {
              highest.merge(at, fill, HIGHEST);
            } else {
              skippedFill = true;
            }
          });
    }

    /// Clips a solid or clear box to the site before enumerating cells. Even a box spanning the
    /// coordinate range visits only its intersection, and the outside flag still reaches planning.
    private void box(Box box, Contribution contribution) {
      Box bounds = context.bounds();
      if (!Boxes.contains(bounds, box)) {
        outside = true;
      }

      long minX = Math.max(box.min().x(), bounds.min().x());
      long lowY = Math.max(box.min().y(), bounds.min().y());
      long minZ = Math.max(box.min().z(), bounds.min().z());
      long maxX = Math.min(box.max().x(), bounds.max().x());
      long maxY = Math.min(box.max().y(), bounds.max().y());
      long maxZ = Math.min(box.max().z(), bounds.max().z());

      eachCell(
          new Position(minX, lowY, minZ),
          new Position(maxX, maxY, maxZ),
          at -> highest.merge(at, contribution, HIGHEST));
    }

    /// Gives each cell from one corner to another, both included, by y, then z, then x, and none
    /// when the first corner is past the second on an axis.
    private static void eachCell(Position min, Position max, Consumer<Position> action) {
      // Each loop ends at its last value itself, which can be the greatest a `long` holds.
      for (long y = min.y(); y <= max.y(); y++) {
        for (long z = min.z(); z <= max.z(); z++) {
          for (long x = min.x(); x <= max.x(); x++) {
            action.accept(new Position(x, y, z));
            if (x == max.x()) {
              break;
            }
          }
          if (z == max.z()) {
            break;
          }
        }
        if (y == max.y()) {
          break;
        }
      }
    }

    /// Gives the contribution to one cell, when it is inside the bounds.
    private void cell(Position at, Contribution contribution) {
      if (Boxes.contains(context.bounds(), new Box(at, at))) {
        highest.merge(at, contribution, HIGHEST);
      } else {
        outside = true;
        beyond.add(at);
      }
    }
  }
}
