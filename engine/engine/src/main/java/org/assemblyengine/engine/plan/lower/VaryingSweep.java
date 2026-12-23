package org.assemblyengine.engine.plan.lower;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.SortedSet;
import java.util.TreeSet;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.plan.lower.CellGeometry.SlotPoint;
import org.assemblyengine.engine.plan.lower.CellGeometry.SlotPoints;
import org.assemblyengine.engine.space.Boxes;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.lowering.Brace;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.Part;
import org.assemblyengine.extension.api.lowering.Section;
import org.assemblyengine.extension.api.lowering.Slot;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Path;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.extension.api.space.Side;
import org.assemblyengine.extension.api.space.lines.Band;
import org.assemblyengine.extension.api.space.lines.LineCell;

/// Lays a sweep whose profile varies along its path, whose sections run more than one cell high,
/// whose slots follow its sections or that holds braces: the causes that refuse it, the cells of
/// each section station by station with the joins of a section that moves, the lines of its braces,
/// and the points of a slot that follows a section.
///
/// Its stations, and each station's cells on the lines of its sections, are walked in order as they
/// are needed, so nothing is held for each station, whatever the length of the path.
final class VaryingSweep {
  private final Form.Sweep sweep;
  private final Path path;
  private final long count;
  private final StationProfile profile;

  /// How a sweep's path and profile came out.
  sealed interface Laying {
    /// The sweep is refused with these causes of `AE3003`.
    record Refused(SortedSet<Cause> causes) implements Laying {}

    /// A cell of the sweep's segmented path lies at a coordinate a `long` cannot hold, or its path
    /// has more cells than a list holds, so it reaches outside any bounds.
    record Beyond() implements Laying {}

    /// The sweep can be laid.
    record Laid(VaryingSweep sweep) implements Laying {}
  }

  /// Where a contribution comes in the order that settles two parts no rank orders, the later one
  /// winning: the sections, by index at the station, then by station, a station's stretch before
  /// its join, then the braces in the order of their list, each by its instances. Joints are
  /// ordered so among themselves alone, since a joint takes no cell that another contribution
  /// reaches.
  ///
  /// @param kind whether a section or a brace gives the cell
  /// @param index the section's index at its station, or the brace's in the list
  /// @param station the station of the section or of the brace's instance
  /// @param step whether the cell is of a station's stretch or a brace's line, or of a join or
  ///   joint
  record Rank(Kind kind, long index, long station, Step step) {
    static final Comparator<Rank> ORDER =
        Comparator.comparing(Rank::kind)
            .thenComparingLong(Rank::index)
            .thenComparingLong(Rank::station)
            .thenComparing(Rank::step);
  }

  /// What gives a cell, sections before braces.
  enum Kind {
    SECTION,
    BRACE
  }

  /// Which cells of a section or a brace a cell is of: those laid along the line, then a join's,
  /// then the holes beside the station that the section fills.
  enum Step {
    ALONG,
    JOIN,
    FILL
  }

  /// Where the holes beside a station are looked for: the group of holes of the band of a run that
  /// holds a column, none when the column is no hole or its group is not one to fill.
  interface Holes {
    /// The group of holes of the band of a run that holds a column.
    Optional<Band.Group> at(HoleFill.Run run, long x, long z);
  }

  /// Which end of the path a section's end cell is at.
  enum End {
    /// The first station's, whose seams lie back along the first leg.
    FIRST,
    /// The last station's, whose seams lie on along the last leg.
    LAST
  }

  /// Takes what a sweep contributes, and answers whether to go on.
  interface Contributions {
    /// A part for each cell of a column: the cell moved up by each height from a bottom to a top.
    boolean column(Position cell, long bottom, long top, Part part, Rank rank);

    /// A part for each cell of a column that also reaches a y a `long` cannot hold, so that a cell
    /// of it lies at no coordinate: the cell moved up by each height from a bottom to a top, which
    /// are cut to the y a `long` holds, the bottom above the top when no cell lies at one.
    boolean past(Position cell, long bottom, long top, Part part, Rank rank);

    /// A part for each cell of a straight segment between two cells, turned by quarter turns.
    boolean segment(Position from, Position to, Part part, int turns, Rank rank);

    /// A part for each joint of a brace's line, turned by quarter turns, in the cells that nothing
    /// but joints reaches.
    boolean joints(Joints joints, Part part, int turns, Rank rank);

    /// A brace whose end lies at a coordinate a `long` cannot hold.
    boolean beyond();

    /// The cell a section sets at an end of the path, for the seams one step past it at each height
    /// from a bottom to a top, back along the first leg or on along the last.
    void end(Position cell, long bottom, long top, Part part, End end);
  }

  /// A sweep laid along a path of a number of stations.
  private VaryingSweep(Form.Sweep sweep, Path path, long count, StationProfile profile) {
    this.sweep = sweep;
    this.path = path;
    this.count = count;
    this.profile = profile;
  }

  /// Whether a sweep is laid here rather than as a fixed profile of sections one cell high: it has
  /// keys or braces, a slot that follows a section, or a section whose top is not its bottom.
  static boolean varies(Form.Sweep sweep) {
    return !sweep.keys().isEmpty()
        || !sweep.braces().isEmpty()
        || sweep.slots().stream().anyMatch(slot -> slot.follows().isPresent())
        || sweep.profile().stream().anyMatch(section -> section.toUp() != section.up());
  }

  /// The sweep of resolved corners, or the causes that refuse it: a section whose bottom is above
  /// its top, a slot or a brace end that names a section the sweep has none of, and a walked path
  /// that is unfit at 0 or at the offset of a section at one of its stations.
  static Laying lay(Form.Sweep sweep, List<Position> corners) {
    var causes = new TreeSet<Cause>();
    if (sections(sweep).anyMatch(section -> section.up() > section.toUp())) {
      causes.add(Cause.INVERTED_RUN);
    }
    if (unknown(sweep)) {
      causes.add(Cause.UNKNOWN_SECTION);
    }

    Path path;
    try {
      path = new Path(corners, sweep.radii(), sweep.laying());
    } catch (IllegalArgumentException unfit) {
      causes.add(Cause.UNFIT_PATH);
      return new Laying.Refused(causes);
    }

    if (!path.fitsAt(0)) {
      causes.add(Cause.UNFIT_PATH);
      return new Laying.Refused(causes);
    }

    long count;
    try {
      count = count(path);
    } catch (IllegalArgumentException tooLong) {
      return causes.isEmpty() ? new Laying.Beyond() : new Laying.Refused(causes);
    }

    var profile = new StationProfile(sweep, count);
    SortedSet<Long> acrosses = profile.acrosses(count, sections -> all(sections));
    // A run's band is laid from the offsets of its sections, so one past a band's bound refuses
    // the sweep whatever its laying.
    if (acrosses.stream().anyMatch(across -> HoleFill.past(across) || !path.fitsAt(across))) {
      causes.add(Cause.UNFIT_PATH);
    }

    return causes.isEmpty()
        ? new Laying.Laid(new VaryingSweep(sweep, path, count, profile))
        : new Laying.Refused(causes);
  }

  /// The number of stations of a path that can be laid at 0.
  ///
  /// @throws IllegalArgumentException when a cell of a segmented path does not fit a `long`, or a
  ///   segment has more cells than a list holds
  private static long count(Path path) {
    long count = 0;
    Iterator<LineCell> stations = StationWalk.cursor(path, 0);
    while (stations.hasNext()) {
      stations.next();
      count++;
    }
    return count;
  }

  /// The sections of the sweep's profile and of its keys.
  private static Stream<Section> sections(Form.Sweep sweep) {
    return Stream.concat(
        sweep.profile().stream(), sweep.keys().stream().flatMap(key -> key.sections().stream()));
  }

  /// Whether a slot follows, or a brace ends on, a name that no section of the sweep has.
  private static boolean unknown(Form.Sweep sweep) {
    var names = new TreeSet<String>();
    sections(sweep).forEach(section -> section.name().ifPresent(name -> names.add(name.text())));

    Stream<Name> named =
        Stream.concat(
            sweep.slots().stream().flatMap(slot -> slot.follows().stream()),
            sweep.braces().stream()
                .flatMap(brace -> Stream.of(brace.from().section(), brace.to().section())));
    return named.anyMatch(name -> !names.contains(name.text()));
  }

  private static IntStream all(List<Section> sections) {
    return IntStream.range(0, sections.size());
  }

  /// The path of the sweep's resolved corners.
  Path path() {
    return path;
  }

  /// Keep the full path for stretch and join calculations at the last active station. Segmented
  /// lines also validate coordinate limits as they advance, even beyond the final section.
  private long sectionLimit() {
    return path.laying() == Path.Laying.WALKED ? profile.sectionLimit(count) : count;
  }

  /// Gives the cells of the sections: for each station and each section at it, the section's part
  /// to each cell of the station's stretch on the line of its offset, at each of its heights, and
  /// where the section moves to the next station, to the cells of its join. It also gives the cells
  /// each section sets at the ends of the path. It says whether it was never told to stop.
  ///
  /// @throws IllegalArgumentException when a cell of a segmented path's line does not fit a `long`
  boolean sectionCells(Contributions sink) {
    var walk = new StationWalk(path, profile.acrosses(count, sections -> all(sections)));
    long limit = sectionLimit();
    while (walk.index() + 1 < limit && walk.next()) {
      long station = walk.index();
      List<Section> here = profile.at(station);
      List<Section> next = walk.last() ? List.of() : profile.at(station + 1);

      for (int index = 0; index < here.size(); index++) {
        Section section = here.get(index);
        var rank = new Rank(Kind.SECTION, index, station, Step.ALONG);
        // The station's own cell is given before the line is searched for the rest of the
        // stretch, so a section whose cell is outside the bounds stops the sweep first.
        Position own = walk.cell(section.across()).at();
        if (!sink.column(own, section.up(), section.toUp(), section.part(), rank)) {
          return false;
        }

        List<Path.Cell> stretch = walk.stretch(section.across());
        for (Path.Cell cell : stretch.subList(1, stretch.size())) {
          if (!sink.column(cell.at(), section.up(), section.toUp(), section.part(), rank)) {
            return false;
          }
        }

        ends(sink, walk, section, stretch);
        if (!walk.last() && StationProfile.moves(here, next, index)) {
          Section after = next.get(index);
          Position to = walk.ahead(after.across()).at();
          if (!joined(sink, section, after, stretch.getLast().at(), to, rank)) {
            return false;
          }
        }
      }
    }

    return true;
  }

  /// Gives the cells a section sets at the first or the last station's end of the path.
  private static void ends(
      Contributions sink, StationWalk walk, Section section, List<Path.Cell> stretch) {
    if (walk.index() == 0) {
      sink.end(stretch.getFirst().at(), section.up(), section.toUp(), section.part(), End.FIRST);
    }
    if (walk.last()) {
      sink.end(stretch.getLast().at(), section.up(), section.toUp(), section.part(), End.LAST);
    }
  }

  /// Gives the cells of the join of a section that moves from one station to the next: the inner
  /// columns of a walk in x and z from the last cell of its stretch to its cell at the next
  /// station, and the end whose highest cell is higher, a tie to the one whose lowest cell is
  /// lower, each at every y from the lowest cell either end sets to the highest. On a sloped path
  /// the two ends can lie at different y, and a join at the heights of the stations alone would
  /// leave a gap there.
  private static boolean joined(
      Contributions sink, Section here, Section next, Position from, Position to, Rank stretch) {
    // Each y is worked out exactly, since a cell's y plus a height can pass a `long`.
    BigInteger fromBottom = raised(from, here.up());
    BigInteger fromTop = raised(from, here.toUp());
    BigInteger toBottom = raised(to, next.up());
    BigInteger toTop = raised(to, next.toUp());
    int higher = toTop.compareTo(fromTop);
    boolean toHigher = higher > 0 || (higher == 0 && toBottom.compareTo(fromBottom) < 0);

    List<Position> walk = walk(from, to);
    var columns = new ArrayList<>(walk.subList(1, Math.max(1, walk.size() - 1)));
    columns.add(toHigher ? walk.getLast() : walk.getFirst());

    // A column is given at y 0 with the lowest and the highest y as its heights. A join with a cell
    // past the y a `long` holds has a cell at no coordinate, so it is given as such, with its
    // heights cut to the y a `long` holds, or none when no cell of it lies at one.
    BigInteger lowest = fromBottom.min(toBottom);
    BigInteger highest = fromTop.max(toTop);
    BigInteger least = BigInteger.valueOf(Long.MIN_VALUE);
    BigInteger greatest = BigInteger.valueOf(Long.MAX_VALUE);
    boolean past = lowest.compareTo(least) < 0 || highest.compareTo(greatest) > 0;
    boolean none = lowest.compareTo(greatest) > 0 || highest.compareTo(least) < 0;
    long bottom = none ? 0 : lowest.max(least).longValueExact();
    long top = none ? -1 : highest.min(greatest).longValueExact();

    var rank = new Rank(stretch.kind(), stretch.index(), stretch.station(), Step.JOIN);
    for (Position column : columns) {
      var at = new Position(column.x(), 0, column.z());
      boolean going =
          past
              ? sink.past(at, bottom, top, here.part(), rank)
              : sink.column(at, bottom, top, here.part(), rank);
      if (!going) {
        return false;
      }
    }
    return true;
  }

  /// The y of a cell moved a number of cells up.
  private static BigInteger raised(Position cell, long height) {
    return BigInteger.valueOf(cell.y()).add(BigInteger.valueOf(height));
  }

  /// The cells of a walk one face at a time from the center of one cell to the center of another:
  /// each step to the candidate whose center is nearer the line between them, a tie to the one on
  /// the walk's right. The cells between take the first cell's height, and the last is the other
  /// cell itself.
  static List<Position> walk(Position from, Position to) {
    long sx = Long.compare(to.x(), from.x());
    long sz = Long.compare(to.z(), from.z());
    BigInteger dx = BigInteger.valueOf(to.x()).subtract(BigInteger.valueOf(from.x()));
    BigInteger dz = BigInteger.valueOf(to.z()).subtract(BigInteger.valueOf(from.z()));

    var cells = new ArrayList<Position>(List.of(from));
    long x = from.x();
    long z = from.z();
    while (x != to.x() || z != to.z()) {
      boolean alongX;
      if (x == to.x() || z == to.z()) {
        alongX = z == to.z();
      } else {
        int nearer = apart(from, x + sx, z, dx, dz).compareTo(apart(from, x, z + sz, dx, dz));
        alongX = nearer != 0 ? nearer < 0 : sx * sz == -1;
      }

      x += alongX ? sx : 0;
      z += alongX ? 0 : sz;
      cells.add(x == to.x() && z == to.z() ? to : new Position(x, from.y(), z));
    }

    return cells;
  }

  /// How far a cell's center lies from the line through a walk's start, as a cross product.
  private static BigInteger apart(Position from, long x, long z, BigInteger dx, BigInteger dz) {
    BigInteger cx = BigInteger.valueOf(x).subtract(BigInteger.valueOf(from.x()));
    BigInteger cz = BigInteger.valueOf(z).subtract(BigInteger.valueOf(from.z()));
    return cx.multiply(dz).subtract(cz.multiply(dx)).abs();
  }

  /// Gives the holes the sections fill. At each station, the heights its sections set are taken in
  /// layers whose every height the same sections set; the offsets of those sections fall in runs of
  /// whole numbers in a row, and each group of holes of a run's band that shares a face with a cell
  /// of the station's stretch on one of the run's lines gives each section of the run the holes at
  /// its offset, at each height of the layer. It says whether it was never told to stop.
  ///
  /// @param holes where the groups beside a station are looked for
  /// @throws IllegalArgumentException when a cell of a segmented path's line does not fit a `long`
  boolean fillCells(Contributions sink, Holes holes) {
    var walk = new StationWalk(path, profile.acrosses(count, sections -> all(sections)));
    long limit = sectionLimit();
    while (walk.index() + 1 < limit && walk.next()) {
      List<Section> here = profile.at(walk.index());
      for (Layer layer : layers(here)) {
        for (HoleFill.Run run : HoleFill.runs(layer.acrosses(here))) {
          for (Band.Group group : beside(walk, run, holes)) {
            if (!filled(sink, here, layer, group, walk.index())) {
              return false;
            }
          }
        }
      }
    }

    return true;
  }

  /// The heights from a bottom to a top, both included, that the sections of some indices at a
  /// station set, each of them and no other.
  private record Layer(long bottom, long top, List<Integer> indices) {
    /// The offsets of the layer's sections.
    SortedSet<Long> acrosses(List<Section> sections) {
      var acrosses = new TreeSet<Long>();
      indices.forEach(index -> acrosses.add(sections.get(index).across()));
      return acrosses;
    }
  }

  /// The layers of the heights some section at a station sets, from the lowest up: each runs from a
  /// height where a section starts or the one after where a section ends to the next such height.
  private static List<Layer> layers(List<Section> sections) {
    var cuts = new TreeSet<Long>();
    for (Section section : sections) {
      cuts.add(section.up());
      if (section.toUp() != Long.MAX_VALUE) {
        cuts.add(section.toUp() + 1);
      }
    }

    var layers = new ArrayList<Layer>();
    List<Long> heights = List.copyOf(cuts);
    for (int c = 0; c < heights.size(); c++) {
      long bottom = heights.get(c);
      long top = c + 1 < heights.size() ? heights.get(c + 1) - 1 : Long.MAX_VALUE;
      List<Integer> indices =
          all(sections)
              .filter(i -> sections.get(i).up() <= bottom && top <= sections.get(i).toUp())
              .boxed()
              .toList();
      if (!indices.isEmpty()) {
        layers.add(new Layer(bottom, top, indices));
      }
    }
    return layers;
  }

  /// The groups of holes of a run's band that share a face with a cell of the station's stretch on
  /// one of the run's lines, in the order they are met.
  private static Set<Band.Group> beside(StationWalk walk, HoleFill.Run run, Holes holes) {
    var groups = new LinkedHashSet<Band.Group>();
    for (long across = run.from(); across <= run.to(); across++) {
      for (Path.Cell cell : walk.stretch(across)) {
        Position at = cell.at();
        holes.at(run, at.x() + 1, at.z()).ifPresent(groups::add);
        holes.at(run, at.x() - 1, at.z()).ifPresent(groups::add);
        holes.at(run, at.x(), at.z() + 1).ifPresent(groups::add);
        holes.at(run, at.x(), at.z() - 1).ifPresent(groups::add);
      }
    }
    return groups;
  }

  /// Gives each section of a layer at a station the holes of a group at its offset, at each height
  /// of the layer, and says whether it was never told to stop.
  private static boolean filled(
      Contributions sink, List<Section> here, Layer layer, Band.Group group, long station) {
    for (int index : layer.indices()) {
      Section section = here.get(index);
      var rank = new Rank(Kind.SECTION, index, station, Step.FILL);
      for (Path.BandCell hole : group.holes()) {
        boolean going =
            hole.across() != section.across()
                || sink.column(hole.at(), layer.bottom(), layer.top(), section.part(), rank);
        if (!going) {
          return false;
        }
      }
    }
    return true;
  }

  /// Gives the lines of the braces, each instance the part of its slope band turned the way it
  /// climbs, in the order of the list and then of the instances' stations.
  ///
  /// @throws IllegalArgumentException when a cell of a segmented path's line does not fit a `long`
  boolean braceCells(Contributions sink) {
    for (int index = 0; index < sweep.braces().size(); index++) {
      if (!braceCells(sink, index)) {
        return false;
      }
    }
    return true;
  }

  /// Gives the instances of the brace of an index: one at each station from its start, a multiple
  /// of its `every` on, whose station `step` away is on the path, when the sections its ends name
  /// are at both.
  private boolean braceCells(Contributions sink, int index) {
    Brace brace = sweep.braces().get(index);
    var from = new Places(brace.from().section());
    var to = new Places(brace.to().section());

    for (long station = brace.start(); station < count; station += brace.every()) {
      // The step is compared before it is added, since a step near the bounds of a `long` would
      // pass them.
      boolean inside = (brace.step() >= -station) && (brace.step() < count - station);
      if (inside && from.has(station) && to.has(station + brace.step())) {
        Optional<Position> start = from.moved(brace.from().across(), brace.from().up());
        Optional<Position> end = to.moved(brace.to().across(), brace.to().up());
        var rank = new Rank(Kind.BRACE, index, station, Step.ALONG);
        boolean both = start.isPresent() && end.isPresent();
        boolean going =
            both
                ? instance(
                    sink, brace, from.station(), start.orElseThrow(), end.orElseThrow(), rank)
                : sink.beyond();
        if (!going) {
          return false;
        }
      }

      if (count - station <= brace.every()) {
        break;
      }
    }

    return true;
  }

  /// Gives one instance of a brace: the part of its slope band, turned the way it climbs, and then
  /// its joints, if the brace gives any.
  private static boolean instance(
      Contributions sink, Brace brace, Path.Cell station, Position from, Position to, Rank rank) {
    BigInteger dx = BigInteger.valueOf(to.x()).subtract(BigInteger.valueOf(from.x()));
    BigInteger dy = BigInteger.valueOf(to.y()).subtract(BigInteger.valueOf(from.y()));
    BigInteger dz = BigInteger.valueOf(to.z()).subtract(BigInteger.valueOf(from.z()));
    BigInteger run = dx.abs().max(dz.abs());

    // The climb runs from the lower end to the higher one.
    BigInteger climbX = dx.multiply(BigInteger.valueOf(dy.signum()));
    BigInteger climbZ = dz.multiply(BigInteger.valueOf(dy.signum()));
    Side facing =
        dy.signum() == 0 || (climbX.signum() == 0 && climbZ.signum() == 0)
            ? station.facing()
            : facing(climbX, climbZ);
    int turns = CurvedGeometry.turns(facing);
    Optional<Part> joint = brace.joints().map(joints -> band(joints, dy.abs(), run));
    return sink.segment(from, to, band(brace.parts(), dy.abs(), run), turns, rank)
        && (joint.isEmpty()
            || sink.joints(
                Joints.of(from, to),
                joint.orElseThrow(),
                turns,
                new Rank(rank.kind(), rank.index(), rank.station(), Step.JOIN)));
  }

  /// The part of a brace's slope band, by the rise and the run between its ends.
  private static Part band(Brace.Parts parts, BigInteger rise, BigInteger run) {
    return switch (SlopeBand.of(rise, run)) {
      case FLAT -> parts.flat();
      case GENTLE -> parts.gentle();
      case DIAGONAL -> parts.diagonal();
      case STEEP -> parts.steep();
    };
  }

  /// The way a horizontal vector points: east or west when it runs at least as far in x as in z,
  /// else south or north.
  private static Side facing(BigInteger dx, BigInteger dz) {
    if (dx.abs().compareTo(dz.abs()) >= 0) {
      return dx.signum() >= 0 ? Side.EAST : Side.WEST;
    }
    return dz.signum() > 0 ? Side.SOUTH : Side.NORTH;
  }

  /// The points of a slot that follows a section: at each station whose index is a multiple of the
  /// slot's `every` and at which a section of that name is, the place of the first such section
  /// moved by the slot, facing the way the station faces. There are none when, at any station at
  /// which the section is, the place moved by the slot lies outside the bounds or at a coordinate a
  /// `long` cannot hold.
  ///
  /// @throws IllegalArgumentException when a cell of a segmented path's line does not fit a `long`
  SlotPoints points(Slot slot, Box bounds) {
    var places = new Places(slot.follows().orElseThrow());
    var points = new ArrayList<SlotPoint>();

    for (long station = 0; station < count; station++) {
      if (!places.has(station)) {
        continue;
      }

      Optional<Position> point =
          places
              .moved(slot.across(), slot.up())
              .filter(at -> Boxes.contains(bounds, new Box(at, at)));
      if (point.isEmpty()) {
        return new SlotPoints(true, List.of());
      }
      if (station % slot.every() == 0) {
        int turns = CurvedGeometry.turns(places.station().facing());
        points.add(new SlotPoint(point.orElseThrow(), turns));
      }
    }

    return new SlotPoints(false, points);
  }

  /// Whether the sweep reaches a cell, wherever the bounds are: a section at one of its heights, a
  /// brace's line or one of its joints, or a hole a section fills.
  boolean reaches(Position target) {
    var finder = new Finder(target);
    try {
      boolean unfound =
          sectionCells(finder) && braceCells(finder) && fillCells(finder, around(target));
      return !unfound;
    } catch (IllegalArgumentException beyond) {
      return finder.found;
    }
  }

  /// The holes beside a station that can hold a cell: of each run's band, the group that holds the
  /// cell's column alone, found by reading the lines near it.
  private Holes around(Position target) {
    var bands = new LinkedHashMap<HoleFill.Run, Band>();
    return (run, x, z) ->
        bands
            .computeIfAbsent(run, r -> Band.near(path, r.from(), r.to(), new Box(target, target)))
            .holes(target.x(), target.z())
            .filter(group -> group.holds(x, z));
  }

  /// Looks for one cell among what the sweep contributes, and stops when it finds it.
  private static final class Finder implements Contributions {
    private final Position target;
    private boolean found;

    Finder(Position target) {
      this.target = target;
    }

    @Override
    public boolean column(Position cell, long bottom, long top, Part part, Rank rank) {
      long height = target.y() - cell.y();
      boolean wrapped = ((target.y() ^ cell.y()) & (target.y() ^ height)) < 0;
      found =
          cell.x() == target.x()
              && cell.z() == target.z()
              && !wrapped
              && height >= bottom
              && height <= top;
      return !found;
    }

    // The cells of the column that a `long` holds can still be the one looked for.
    @Override
    public boolean past(Position cell, long bottom, long top, Part part, Rank rank) {
      return column(cell, bottom, top, part, rank);
    }

    @Override
    public boolean segment(Position from, Position to, Part part, int turns, Rank rank) {
      found = CellGeometry.onSegment(from, to, target);
      return !found;
    }

    @Override
    public boolean joints(Joints joints, Part part, int turns, Rank rank) {
      found = joints.hold(target);
      return !found;
    }

    @Override
    public boolean beyond() {
      return true;
    }

    @Override
    public void end(Position cell, long bottom, long top, Part part, End end) {}
  }

  /// The places of the first section of a name, station by station: the station's cell on the line
  /// of the section's offset there, moved its top up.
  private final class Places {
    private final String name;
    private final StationWalk walk;
    // The sections at the current station, and the index of the first of the name, -1 for none.
    private List<Section> here = List.of();
    private int found = -1;

    Places(Name name) {
      this.name = name.text();
      this.walk = new StationWalk(path, profile.acrosses(count, this::first));
    }

    /// Moves to a station at or after the current one, and says whether a section of the name is
    /// there.
    boolean has(long station) {
      while (walk.index() < station) {
        walk.next();
      }
      here = profile.at(station);
      found = first(here).findFirst().orElse(-1);
      return found >= 0;
    }

    /// The station the places are at.
    Path.Cell station() {
      return walk.station();
    }

    /// The section's place at the station, which holds one, moved across toward the station's right
    /// and up, none when it lies at a coordinate a `long` cannot hold.
    Optional<Position> moved(long across, long up) {
      Section section = here.get(found);
      Position cell = walk.cell(section.across()).at();
      int[] right = CurvedGeometry.right(walk.station().facing());
      try {
        return Optional.of(
            new Position(
                Math.addExact(cell.x(), Math.multiplyExact(across, right[0])),
                Math.addExact(Math.addExact(cell.y(), section.toUp()), up),
                Math.addExact(cell.z(), Math.multiplyExact(across, right[1]))));
      } catch (ArithmeticException tooFar) {
        return Optional.empty();
      }
    }

    /// The index of the first section of the name, none when there is none.
    private IntStream first(List<Section> sections) {
      return IntStream.range(0, sections.size())
          .filter(
              index -> sections.get(index).name().filter(n -> n.text().equals(name)).isPresent())
          .limit(1);
    }
  }
}
