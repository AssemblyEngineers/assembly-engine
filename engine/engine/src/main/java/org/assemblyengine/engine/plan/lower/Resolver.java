package org.assemblyengine.engine.plan.lower;

import static org.assemblyengine.engine.plan.lower.CellGeometry.AIR;
import static org.assemblyengine.world.Coordinates.BOTTOM_UP;
import static org.assemblyengine.world.physics.GroundScan.ground;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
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
import org.assemblyengine.engine.plan.core.Lowered.GuardedFill;
import org.assemblyengine.engine.plan.core.Lowered.SetCell;
import org.assemblyengine.engine.plan.core.Lowered.Standing;
import org.assemblyengine.engine.plan.core.PlanCell;
import org.assemblyengine.engine.plan.lower.CellGeometry.Seams;
import org.assemblyengine.engine.plan.lower.CellGeometry.SlotPoint;
import org.assemblyengine.engine.plan.lower.CellGeometry.SlotPoints;
import org.assemblyengine.engine.plan.lower.FormedCells.Membership;
import org.assemblyengine.engine.space.Boxes;
import org.assemblyengine.extension.api.Role;
import org.assemblyengine.extension.api.Scope;
import org.assemblyengine.extension.api.SpatialClass;
import org.assemblyengine.extension.api.lowering.Anchor;
import org.assemblyengine.extension.api.lowering.Firmness;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.Part;
import org.assemblyengine.extension.api.lowering.Section;
import org.assemblyengine.extension.api.lowering.Slot;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Path;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.extension.api.space.Side;
import org.assemblyengine.extension.api.space.lines.Band;
import org.assemblyengine.world.physics.GroundRead;
import org.assemblyengine.world.physics.GroundScan;

/// Resolves the forms a lowerer gave an element into the positions of its marks and slots, the
/// cells it sets inside the bounds, each cell the highest of the contributions that reach it, and
/// its seam cells. A terminal that stands outside the cells the forms set, or faces into them,
/// makes the resolution a cause of `AE3003`.
final class Resolver {
  /// What one form gives one cell: a part, or a clear when the part is empty, with the index of the
  /// form in the list the lowerer returned.
  private record Contribution(Optional<Part> part, int index) {}

  /// The part a sweep whose profile varies gives a cell so far, and where it came in the sweep.
  private record Won(Part part, VaryingSweep.Rank rank) {
    /// Whether this part ranks above another: higher by class and tag, or later when those rank
    /// neither.
    boolean outranks(Won other) {
      int rank = CellGeometry.PART_RANK.compare(part, other.part());
      return rank > 0
          || (rank == 0 && VaryingSweep.Rank.ORDER.compare(this.rank, other.rank()) > 0);
    }
  }

  /// Lowest first: a clear below a part, then by the class of a part's role, then by its tag in
  /// code point order, then by the form's index. No two contributions to one cell are equal, since
  /// a form contributes to a cell at most once.
  private static final Comparator<Contribution> RANK =
      Comparator.comparing((Contribution c) -> c.part().isPresent())
          // A clear has no class, and the rule above has ranked it already.
          .thenComparing(c -> c.part().map(p -> p.role().spatialClass()).orElse(SpatialClass.EARTH))
          .thenComparing(c -> c.part().map(Part::tag).orElse(""), CodePointOrder.INSTANCE)
          .thenComparingInt(Contribution::index);

  private static final BinaryOperator<Contribution> HIGHEST = BinaryOperator.maxBy(RANK);

  private final LoweringContext context;
  private final Elements elements;
  private final CellGeometry geometry;
  private final CurvedGeometry curved;

  /// A resolver of the elements of a site.
  Resolver(LoweringContext context, Elements elements) {
    this.context = context;
    this.elements = elements;
    this.geometry = new CellGeometry(context.bounds());
    this.curved = new CurvedGeometry(context.bounds());
  }

  /// One resolution of an element's forms, which sets the cells of the roles the element owns. An
  /// element with an `owns` block is resolved again as if it owned every role, for the read cells
  /// of a facet.
  ///
  /// @param named the resolutions a named anchor may name, by element
  /// @param content the block a ground read takes for a cell, empty when it takes no content
  Resolution resolution(
      String name,
      List<Form> forms,
      SortedMap<String, Resolution> named,
      Function<Position, Optional<String>> content) {
    Resolution owned =
        new Pass(forms, named, content, role -> context.site().owns(name, role.name().text()))
            .resolve(name);

    if (!context.site().roles().containsKey(name) || !owned.causes().isEmpty()) {
      return owned;
    }

    SortedMap<Position, SetCell> everything =
        new Pass(forms, named, content, _ -> true).resolve(name).cells();
    return new Resolution(
        owned.causes(),
        owned.marks(),
        owned.slots(),
        owned.cells(),
        everything,
        owned.outside(),
        owned.reads(),
        owned.seams(),
        owned.seamOutside(),
        owned.guardedFill());
  }

  /// What the highest contribution sets a cell to, who owns it, and how strongly the element holds
  /// it. A clear sets air with no owner, and so does a part of the earth class that is air.
  private static SetCell set(String element, Contribution contribution) {
    if (contribution.part().isEmpty()) {
      return new SetCell(AIR, Map.of(), Optional.empty(), Standing.AIR, Optional.empty());
    }

    Part part = contribution.part().get();
    BlockState content = part.content();
    Role role = part.role();
    boolean unowned = role.spatialClass() == SpatialClass.EARTH && content.block().equals(AIR);
    Optional<PlanCell.Owner> owner =
        unowned
            ? Optional.empty()
            : Optional.of(
                new PlanCell.Owner(
                    element,
                    new PlanCell.Role(
                        role.name().text(),
                        role.spatialClass().text(),
                        role.scope() == Scope.SCOPED)));

    return new SetCell(
        content.block(), content.properties(), owner, standing(part), part.payload());
  }

  /// The standing of a part, including unowned air of an `EARTH` part.
  private static Standing standing(Part part) {
    return switch (part.role().spatialClass()) {
      case EARTH -> {
        if (part.content().block().equals(AIR)) {
          yield Standing.AIR;
        }
        yield part.firmness().orElseThrow() == Firmness.FIRM
            ? Standing.FIRM_EARTH
            : Standing.YIELDING_EARTH;
      }
      case ENVELOPE -> Standing.ENVELOPE;
      case BODY, SURFACE, OVERLAY, EDGE, FIXTURE -> Standing.STRUCTURE;
    };
  }

  /// One resolution of one element's forms: their anchors' positions, then their contributions to
  /// the cells inside the bounds, each cell's highest so far.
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

    /// Resolves the forms of the element of the name, and a part element's stamps after them.
    Resolution resolve(String element) {
      for (int index = 0; index < forms.size(); index++) {
        add(forms.get(index), index);
      }

      Bound resolved = elements.bound(element);
      if (resolved.registration().isPartKind()) {
        slotted(resolved, forms.size());
      }

      // Terminals are judged only once the other forms have resolved.
      if (causes.isEmpty()) {
        terminals();
      }

      var cells = new TreeMap<Position, SetCell>(BOTTOM_UP);
      highest.forEach((at, contribution) -> cells.put(at, set(element, contribution)));

      GuardedFill guardedFill =
          unknownFill || skippedFill ? new GuardedFill(unknownFill, skippedFill) : GuardedFill.NONE;
      return new Resolution(
          Collections.unmodifiableSortedSet(causes),
          Collections.unmodifiableSortedMap(marks),
          Collections.unmodifiableSortedMap(slots),
          Collections.unmodifiableSortedMap(cells),
          Collections.unmodifiableSortedMap(cells),
          outside,
          Collections.unmodifiableList(reads),
          Collections.unmodifiableSortedSet(seams),
          seamOutside,
          guardedFill);
    }

    /// Adds the contributions of the form of the index, after the drop of the parts under a role
    /// the element does not own.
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
        // A feature is a value, which sets no cell and publishes no mark, and a terminal is judged
        // and given its seam cell once every cell is known.
        case Form.Feature _, Form.Terminal _ -> {}
      }
    }

    /// Validates terminals against the pre-drop forms and emits seams only on retained cells.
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

    /// Drops the parts under roles the element does not own; a single-part form with such a role
    /// has nothing left.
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
        case Form.Clear _, Form.Removal _, Form.Mark _, Form.Feature _, Form.Terminal _ ->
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

    /// The first ground cell below a cell, read down its column, noting the read and the cause when
    /// there is none.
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

    /// Gives each part of a stamp, turned with its content.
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

    /// The part turned by quarter turns, noting the cause `undeclared_direction` when its block has
    /// a directional property that cannot be.
    private Part turned(Part part, int turns) {
      BlockRotation.Turned rotated = BlockRotation.turned(part, turns, context.registry());
      if (rotated.undeclared()) {
        causes.add(Cause.UNDECLARED_DIRECTION);
      }

      return rotated.part();
    }

    /// Gives a part element's parts as a stamp at each point of its slot, turned the way the point
    /// faces, the stamps' indices following the forms'.
    ///
    /// @param from the index of the first stamp
    private void slotted(Bound element, int from) {
      Resolution host = named.get(element.host().orElseThrow());
      SlotPoints points = host == null ? null : host.slots().get(element.slot());
      if (points == null) {
        causes.add(Cause.UNKNOWN_SLOT);
        return;
      }

      if (points.outside()) {
        outside = true;
        return;
      }

      Map<Position, Part> parts =
          kept(
              Objects.requireNonNull(
                  elements.partsGiven().get(element.extension().name()),
                  "a resolved part element has parts"));

      for (int index = 0; index < points.points().size(); index++) {
        SlotPoint point = points.points().get(index);
        stamp(new Form.Stamp(new Anchor.At(point.at()), point.turns(), parts), from + index);
      }
    }

    /// Finds the points of a sweep's slots and lays its profile along its path.
    ///
    /// @param given the sweep as the lowerer returned it, whose profile the sweep's may be a part
    ///   of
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

      // The band of a run of sections is laid from their offsets, so one past a band's bound
      // refuses the sweep whatever its laying.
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
        outside = true;
        return;
      }

      laid.get()
          .forEach((at, section) ->
              cell(at, new Contribution(Optional.of(profile.get(section).part()), index)));

      Seams found = geometry.seams(path, profile);
      seams.addAll(found.cells());
      seamOutside |= found.outside();
    }

    /// The cells of a fixed profile's lines with the holes its kept sections fill added, each cell
    /// the section that ranks highest there, none when a hole lies outside the bounds.
    ///
    /// @param given the profile as the lowerer returned it, whose runs the holes are found by
    /// @param profile the kept sections, whose indices the lines give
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

    /// Lays a sweep whose profile varies, whose sections run more than one cell high, whose slots
    /// follow its sections or that holds braces. Its causes and whether its path fits are judged on
    /// the sweep as the lowerer returned it, and a part under a role the element does not own sets
    /// no cell. A sweep with a contribution outside the bounds sets none.
    ///
    /// @param given the sweep as the lowerer returned it
    private void variedSweep(Form.Sweep given, List<Position> corners, int index) {
      switch (VaryingSweep.lay(given, corners)) {
        case VaryingSweep.Laying.Refused refused -> causes.addAll(refused.causes());
        case VaryingSweep.Laying.Beyond _ -> outside = true;
        case VaryingSweep.Laying.Laid laid -> variedCells(given, laid.sweep(), corners, index);
      }
    }

    /// Finds the points of the slots of a laid sweep whose profile varies and gives its cells.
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
        // A cell of a segmented path's line that a `long` cannot hold lies outside any bounds.
        inside = false;
      }

      if (!inside) {
        outside = true;
        return;
      }

      taken.cells.forEach((at, won) -> cell(at, new Contribution(Optional.of(won.part()), index)));
      seams.addAll(taken.seams);
      seamOutside |= taken.seamOutside;
    }

    /// The holes beside a station of a sweep whose every section cell lies inside the bounds: each
    /// run's band read near the bounds, once for the sweep.
    private VaryingSweep.Holes holes(Path path) {
      var bands = new LinkedHashMap<HoleFill.Run, Band>();
      return (run, x, z) ->
          bands
              .computeIfAbsent(run, r -> Band.near(path, r.from(), r.to(), context.bounds()))
              .holes(x, z);
    }

    /// The points of a slot of a sweep whose profile varies: those of a slot that follows a
    /// section, or those a path gives a slot that follows none.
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

    /// Lays a walked sweep along the cells of its path, a path that cannot be laid giving the cause
    /// `unfit_path` and no cell. Fitness is judged on the sweep's profile as the lowerer returned
    /// it, before the drop of the sections under a role the element does not own.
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
        outside = true;
        return;
      }

      laid.get()
          .forEach((at, section) ->
              cell(at, new Contribution(Optional.of(profile.get(section).part()), index)));

      Seams found = curved.seams(path, lines, profile);
      seams.addAll(found.cells());
      seamOutside |= found.outside();
    }

    /// What a sweep whose profile varies gives the cells inside the bounds, each cell the part that
    /// ranks highest by class and tag, a tie to the later contribution, and its seams. It stops at
    /// the first contribution outside the bounds. A part under a role the element does not own is
    /// passed over, and a brace's part is turned the way its instance climbs.
    private final class Taken implements VaryingSweep.Contributions {
      private final SortedMap<Position, Won> cells = new TreeMap<>(BOTTOM_UP);
      private final SortedSet<Position> seams = new TreeSet<>(BOTTOM_UP);
      private final long[] start;
      private final long[] end;
      private boolean seamOutside;

      /// What a sweep along resolved corners gives.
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

        // The loop ends at the top itself, which can be the greatest y a `long` holds.
        for (long y = heights.get()[0]; y <= heights.get()[1]; y++) {
          take(new Position(cell.x(), y, cell.z()), part, rank);
          if (y == heights.get()[1]) {
            break;
          }
        }
        return true;
      }

      // A part the element owns with a cell at no coordinate lies outside any bounds, so the sweep
      // stops; one under a role it does not own is passed over.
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
        // The loop ends at the top itself, which can be the greatest y a `long` holds.
        for (long y = heights[0]; y <= heights[1]; y++) {
          seams.add(new Position(seam.x(), y, seam.z()));
          if (y == heights[1]) {
            break;
          }
        }
      }

      /// The lowest and the highest cell of a column inside the bounds' heights, none when either
      /// lies outside them or at a height a `long` cannot hold.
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
        cells.merge(at, new Won(part, rank), (was, now) -> now.outranks(was) ? now : was);
      }
    }

    /// Fills each column of a box down to the ground.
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

    /// Fills one column of a box from its top down to the ground.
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

    /// Clears what the stored snapshot holds of some blocks in a box.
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

    /// Gives the contribution to every cell of the box inside the bounds.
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
      }
    }
  }
}
