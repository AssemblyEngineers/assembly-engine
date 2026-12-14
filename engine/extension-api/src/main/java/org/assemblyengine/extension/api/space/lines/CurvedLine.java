package org.assemblyengine.extension.api.space.lines;

import java.math.BigInteger;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.function.LongPredicate;
import java.util.function.Predicate;
import org.assemblyengine.extension.api.space.Path;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.extension.api.space.Side;

/// The cells of a walked path: whether its arcs can be laid, the line it follows at an offset, and
/// the cells a walk along that line visits one face at a time, each with the corner it is of.
///
/// The line is worked out in binary64 and quantized once to fixed point, in units of 1/65536 of a
/// cell. Every choice of a cell after that is made on exact integers, so every machine makes the
/// same one.
public final class CurvedLine {
  /// The bound on a coordinate, a radius and an offset: 2 to the 25.
  private static final long WORLD = 1L << 25;

  /// The bound on a point where the legs of an offset line meet: 2 to the 28.
  private static final double MEET = 1L << 28;

  /// The bound on any point the line quantizes: 2 to the 29.
  private static final double POINT = 1L << 29;

  private static final double UNIT = 65536.0;
  private static final long UNIT_LONG = 65536;
  private static final long HALF = 32768;

  /// A point in fixed point.
  private record Point(long x, long z) {}

  /// A walk from one fixed-point point to another along a track.
  private record Walk(Point from, Point to, Track track) {}

  /// A piece of a line, which is walked in one or more parts.
  private sealed interface Piece {
    /// The walks that make up the piece, in order.
    List<Walk> walks();

    /// The corner the piece belongs to: the one its leg ends at, or the one its arc rounds.
    int corner();
  }

  /// A piece along a leg that faces a side, of the corner its leg ends at.
  private record Straight(Point from, Point to, Side facing, int corner) implements Piece {
    @Override
    public List<Walk> walks() {
      return List.of(new Walk(from, to, new LineTrack(from, to, facing)));
    }
  }

  /// An arc of a radius, in fixed point, around a center, turning right when `turn` is 1 and left
  /// when it is -1. It is walked in parts, split where it runs along an axis.
  private record Round(Point from, Point to, Point center, long radius, int turn, int corner)
      implements Piece {
    @Override
    public List<Walk> walks() {
      var track = new ArcTrack(center, radius, turn);
      var points = new ArrayList<Point>();
      points.add(from);
      points.addAll(inside());
      points.add(to);

      var walks = new ArrayList<Walk>();
      for (int i = 0; i + 1 < points.size(); i++) {
        walks.add(new Walk(points.get(i), points.get(i + 1), track));
      }

      return walks;
    }

    /// The points where the arc runs along an axis that lie strictly inside it, in the order the
    /// arc reaches them.
    private List<Point> inside() {
      var points =
          new ArrayList<>(
              List.of(
                  new Point(center.x() + radius, center.z()),
                  new Point(center.x(), center.z() + radius),
                  new Point(center.x() - radius, center.z()),
                  new Point(center.x(), center.z() - radius)));

      points.removeIf(point -> turn * side(from, point) <= 0 || turn * side(point, to) <= 0);
      points.sort((first, second) -> -turn * side(first, second));
      return points;
    }

    /// The sign of the cross product of two points taken from the center.
    private int side(Point first, Point second) {
      return crossSign(
          first.x() - center.x(),
          first.z() - center.z(),
          second.x() - center.x(),
          second.z() - center.z());
    }
  }

  /// How a walk picks the cell it steps to, and which way the cell it is at faces.
  private sealed interface Track {
    /// The side the cell at a coordinate faces.
    Side facing(long cellX, long cellZ);

    /// Whether the step goes along x, when the end lies `sx` along x and `sz` along z, neither 0.
    boolean alongX(long cellX, long cellZ, long sx, long sz);
  }

  /// The track of a straight piece, which steps to the cell nearer the line.
  private record LineTrack(Point from, Point to, Side facing) implements Track {
    @Override
    public Side facing(long cellX, long cellZ) {
      return facing;
    }

    @Override
    public boolean alongX(long cellX, long cellZ, long sx, long sz) {
      int nearer = apart(cellX + sx, cellZ).compareTo(apart(cellX, cellZ + sz));
      return nearer != 0 ? nearer < 0 : sx * sz != 1;
    }

    /// How far a cell's center is from the line, as a cross product.
    private BigInteger apart(long cellX, long cellZ) {
      var cx = BigInteger.valueOf(cellX * UNIT_LONG - from.x());
      var cz = BigInteger.valueOf(cellZ * UNIT_LONG - from.z());
      var gx = BigInteger.valueOf(to.x() - from.x());
      var gz = BigInteger.valueOf(to.z() - from.z());

      return cx.multiply(gz).subtract(cz.multiply(gx)).abs();
    }
  }

  /// The track of an arc, which steps to the cell the circle passes between.
  private record ArcTrack(Point center, long radius, int turn) implements Track {
    @Override
    public Side facing(long cellX, long cellZ) {
      long dx = cellX * UNIT_LONG - center.x();
      long dz = cellZ * UNIT_LONG - center.z();
      return face(turn * -dz, turn * dx);
    }

    @Override
    public boolean alongX(long cellX, long cellZ, long sx, long sz) {
      BigInteger viaX = apart(cellX + sx, cellZ);
      BigInteger viaZ = apart(cellX, cellZ + sz);
      boolean right = sx * sz != 1;
      if (viaX.equals(viaZ)) {
        return right;
      }

      BigInteger middle =
          squared((2 * cellX + sx) * HALF - center.x(), (2 * cellZ + sz) * HALF - center.z());
      int against = middle.compareTo(BigInteger.valueOf(radius).pow(2));
      if (against == 0) {
        return right;
      }

      // Inside the circle the step goes to the cell farther from the center, outside it to the
      // nearer one.
      return against < 0 ? viaX.compareTo(viaZ) > 0 : viaX.compareTo(viaZ) < 0;
    }

    /// The square of the distance from the center to a cell's center.
    private BigInteger apart(long cellX, long cellZ) {
      return squared(cellX * UNIT_LONG - center.x(), cellZ * UNIT_LONG - center.z());
    }
  }

  private final long y;
  private final long[] x;
  private final long[] z;
  private final long[] radius;
  private final double[] length;
  private final double[] ux;
  private final double[] uz;
  private final int[] turn;
  private final double[] tangent;

  /// The corners and radii, with room for what the checks work out.
  private CurvedLine(List<Position> corners, List<Long> radii) {
    int count = corners.size();
    this.y = corners.getFirst().y();
    this.x = new long[count];
    this.z = new long[count];
    this.radius = new long[count];
    this.length = new double[count - 1];
    this.ux = new double[count - 1];
    this.uz = new double[count - 1];
    this.turn = new int[count];
    this.tangent = new double[count];

    for (int i = 0; i < count; i++) {
      x[i] = corners.get(i).x();
      z[i] = corners.get(i).z();
      radius[i] = radii.get(i);
    }
  }

  /// Whether a walked path's corners and radii can be laid.
  ///
  /// @param corners the corners
  /// @param radii the radius of each corner
  /// @return whether the path can be laid at all
  public static boolean fits(List<Position> corners, List<Long> radii) {
    return of(corners, radii).isPresent();
  }

  /// The cells of a walked path that fits, at an offset. The line is walked once here, holding no
  /// cell it can hand on, to refuse a fold deeper than its bound, and again when the list is first
  /// read.
  ///
  /// @param corners the corners of a path that fits
  /// @param radii the radius of each corner
  /// @param across the offset to the right of the path
  /// @return the cells, unmodifiable
  /// @throws IllegalArgumentException when the path is unfit at the offset
  public static List<Path.Cell> cells(List<Position> corners, List<Long> radii, long across) {
    CurvedLine line = of(corners, radii).orElseThrow();
    if (line.unfitAt(across)) {
      throw new IllegalArgumentException("the path cannot be laid at an offset of " + across);
    }

    line.stepped(across, cell -> true);
    return new LazyCells(() -> line.walked(across));
  }

  /// The cells of a walked path that fits, at an offset, read one at a time, each with the corner
  /// it is of. They are the cells of [#cells(List, List, long)] in order, and what is held while
  /// they are read is what [#visit(List, List, long, Predicate)] holds.
  ///
  /// @param corners the corners of a path that fits
  /// @param radii the radius of each corner
  /// @param across the offset to the right of the path
  /// @return the cells in order
  /// @throws IllegalArgumentException when the path is unfit at the offset, which for a fold is
  ///   found where the line reaches it, by the read that reaches it
  public static Iterator<LineCell> cursor(List<Position> corners, List<Long> radii, long across) {
    CurvedLine line = of(corners, radii).orElseThrow();
    if (line.unfitAt(across)) {
      throw new IllegalArgumentException("the path cannot be laid at an offset of " + across);
    }

    return line.new Steps(line.stretches(across), Reading.UNDONE);
  }

  /// The line of a curved path, none when its arcs cannot be laid.
  private static Optional<CurvedLine> of(List<Position> corners, List<Long> radii) {
    var line = new CurvedLine(corners, radii);
    boolean fit =
        corners.stream().allMatch(corner -> corner.y() == line.y)
            && line.inWorld()
            && line.withLegs()
            && line.legsFit()
            && line.tangentsFit();

    return fit ? Optional.of(line) : Optional.empty();
  }

  /// Whether every coordinate and radius lies within the bound.
  private boolean inWorld() {
    for (int i = 0; i < x.length; i++) {
      if (outside(x[i]) || outside(z[i]) || radius[i] > WORLD) {
        return false;
      }
    }

    return true;
  }

  private static boolean outside(long value) {
    return value < -WORLD || value > WORLD;
  }

  /// Works out each leg's length and unit vector, and whether each has a direction.
  private boolean withLegs() {
    for (int i = 0; i + 1 < x.length; i++) {
      long dx = x[i + 1] - x[i];
      long dz = z[i + 1] - z[i];
      if (dx == 0 && dz == 0) {
        return false;
      }

      length[i] = StrictMath.sqrt((double) (dx * dx + dz * dz));
      ux[i] = dx / length[i];
      uz[i] = dz / length[i];
    }

    return true;
  }

  /// Works out each corner's turn and tangent length, and whether each can be worked out.
  private boolean legsFit() {
    for (int k = 1; k + 1 < x.length; k++) {
      long ax = x[k] - x[k - 1];
      long az = z[k] - z[k - 1];
      long bx = x[k + 1] - x[k];
      long bz = z[k + 1] - z[k];
      long cross = ax * bz - az * bx;
      long dot = ax * bx + az * bz;

      if (cross == 0 && dot < 0) {
        return false;
      }

      turn[k] = Long.signum(cross);
      if (turn[k] != 0 && radius[k] > 0 && !tangentFits(k, cross, dot)) {
        return false;
      }
    }

    return true;
  }

  /// Sets the tangent length of a corner that turns and has a radius, and says whether it is finite
  /// and no longer than either leg.
  private boolean tangentFits(int k, long cross, long dot) {
    double denominator = length[k - 1] * length[k] + (double) dot;
    if (!(denominator > 0)) {
      return false;
    }

    tangent[k] = ((double) radius[k] * (double) Math.abs(cross)) / denominator;
    return !(tangent[k] > length[k - 1]) && !(tangent[k] > length[k]);
  }

  /// Whether the two arcs at the ends of each leg fit along it once quantized.
  private boolean tangentsFit() {
    for (int i = 0; i + 1 < x.length; i++) {
      if (quantize(tangent[i]) + quantize(tangent[i + 1]) > quantize(length[i])) {
        return false;
      }
    }

    return true;
  }

  /// Whether the path cannot be laid at an offset: the offset lies outside the world, or a corner
  /// on the inside of a turn meets at a point that is not finite, lies far outside the world, or
  /// lies beyond the far end of a leg the corner joins.
  private boolean unfitAt(long across) {
    if (outside(across)) {
      return true;
    }

    for (int k = 1; k + 1 < x.length; k++) {
      if (turn[k] != 0 && radius[k] - turn[k] * across <= 0 && meetsBeyond(k, across)) {
        return true;
      }
    }

    return false;
  }

  /// The binary64 point where the offset legs either side of a corner cross.
  private double[] meet(int k, long across) {
    double w = across;
    double nax = -uz[k - 1];
    double naz = ux[k - 1];
    double nbx = -uz[k];
    double nbz = ux[k];
    double q = 1 + (nax * nbx + naz * nbz);

    return new double[] {x[k] + w * ((nax + nbx) / q), z[k] + w * ((naz + nbz) / q)};
  }

  /// Whether the point where the offset legs of a corner cross is not usable: not finite, far
  /// outside the world, or beyond the far end of either leg.
  private boolean meetsBeyond(int k, long across) {
    double[] meet = meet(k, across);
    for (double coordinate : meet) {
      if (!Double.isFinite(coordinate) || Math.abs(coordinate) > MEET) {
        return true;
      }
    }

    long mx = quantize(meet[0]);
    long mz = quantize(meet[1]);
    BigInteger before =
        along(
            mx - UNIT_LONG * x[k - 1], mz - UNIT_LONG * z[k - 1], x[k] - x[k - 1], z[k] - z[k - 1]);
    BigInteger after =
        along(
            mx - UNIT_LONG * x[k + 1], mz - UNIT_LONG * z[k + 1], x[k + 1] - x[k], z[k + 1] - z[k]);

    return before.signum() < 0 || after.signum() > 0;
  }

  /// The dot product of two vectors, exact.
  private static BigInteger along(long px, long pz, long dx, long dz) {
    return BigInteger.valueOf(px)
        .multiply(BigInteger.valueOf(dx))
        .add(BigInteger.valueOf(pz).multiply(BigInteger.valueOf(dz)));
  }

  /// The value in fixed point, rounded half up.
  private static long quantize(double value) {
    return (long) StrictMath.floor(value * UNIT + 0.5);
  }

  /// The point in fixed point.
  ///
  /// @throws IllegalStateException when a coordinate is not a number or lies beyond 2 to the 29, a
  ///   bound every point of a line that fits keeps. A point past it means the line was worked out
  ///   wrongly, and failing here stops a walk of an endless number of steps.
  private static Point point(double px, double pz) {
    if (!(Math.abs(px) <= POINT) || !(Math.abs(pz) <= POINT)) {
      throw new IllegalStateException(
          "a point of the line lies beyond 2 to the 29: " + px + ", " + pz);
    }

    return new Point(quantize(px), quantize(pz));
  }

  private static BigInteger squared(long a, long b) {
    return BigInteger.valueOf(a)
        .multiply(BigInteger.valueOf(a))
        .add(BigInteger.valueOf(b).multiply(BigInteger.valueOf(b)));
  }

  /// The sign of `ax * bz - az * bx`, exact.
  private static int crossSign(long ax, long az, long bx, long bz) {
    long highFirst = Math.multiplyHigh(ax, bz);
    long highSecond = Math.multiplyHigh(az, bx);
    if (highFirst != highSecond) {
      return highFirst < highSecond ? -1 : 1;
    }

    return Long.compareUnsigned(ax * bz, az * bx);
  }

  /// The side a vector points to: east when it runs at least as far in x as in z and not west, west
  /// when it runs so and west, south when it runs further in z and south, and north otherwise.
  private static Side face(long dx, long dz) {
    if (Math.abs(dx) >= Math.abs(dz)) {
      return dx >= 0 ? Side.EAST : Side.WEST;
    }

    return dz > 0 ? Side.SOUTH : Side.NORTH;
  }

  private Side facingOfLeg(int leg) {
    return face(x[leg + 1] - x[leg], z[leg + 1] - z[leg]);
  }

  /// The line of the path at an offset: a piece along the first leg, then for each corner what it
  /// takes, then a piece along the last leg.
  private List<Piece> pieces(long across) {
    double w = across;
    var pieces = new ArrayList<Piece>();
    Point at = point(x[0] + w * -uz[0], z[0] + w * ux[0]);

    for (int k = 1; k + 1 < x.length; k++) {
      at = corner(pieces, at, k, across);
    }

    int last = x.length - 2;
    Point end = point(x[last + 1] + w * -uz[last], z[last + 1] + w * ux[last]);
    pieces.add(new Straight(at, end, facingOfLeg(last), last + 1));
    return pieces;
  }

  /// Adds the pieces of one corner, and gives the point the line is at after it.
  private Point corner(List<Piece> pieces, Point at, int k, long across) {
    double w = across;
    double nax = -uz[k - 1];
    double naz = ux[k - 1];
    Side facing = facingOfLeg(k - 1);

    if (turn[k] == 0) {
      Point to = point(x[k] + w * nax, z[k] + w * naz);
      pieces.add(new Straight(at, to, facing, k));
      return to;
    }

    long reach = radius[k] - turn[k] * across;
    if (reach <= 0) {
      double[] meet = meet(k, across);
      Point to = point(meet[0], meet[1]);
      pieces.add(new Straight(at, to, facing, k));
      return to;
    }

    double ax = x[k] - tangent[k] * ux[k - 1];
    double az = z[k] - tangent[k] * uz[k - 1];
    double bx = x[k] + tangent[k] * ux[k];
    double bz = z[k] + tangent[k] * uz[k];
    double signed = turn[k] * radius[k];
    Point center = point(ax + signed * -uz[k - 1], az + signed * ux[k - 1]);
    Point start = point(ax + w * nax, az + w * naz);
    Point end = point(bx + w * -uz[k], bz + w * ux[k]);

    pieces.add(new Straight(at, start, facing, k));
    pieces.add(new Round(start, end, center, reach * UNIT_LONG, turn[k], k));
    return end;
  }

  /// The cells of the line, each walk's first cell left out but the first walk's, with a step
  /// straight back undone.
  private List<Path.Cell> walked(long across) {
    var kept = new ArrayList<Path.Cell>();
    stepped(across, kept::add);
    return kept;
  }

  /// Gives each cell of the line to a visitor, in the order of the path, until it answers `false`,
  /// and says whether it never did. The cells are those of [#cells(List, List, long)]. A cell is
  /// handed on once no fold can still undo it, so what is held is the cell being visited, the two
  /// before it and the cells a fold at the start of a walk to come could undo, at most the bound of
  /// that fold for each walk and none when the walk to come cannot start a fold.
  ///
  /// @param corners the corners of a path that fits
  /// @param radii the radius of each corner
  /// @param across the offset to the right of the path
  /// @param visitor takes a cell and answers whether to go on
  /// @return whether every cell was visited
  /// @throws IllegalArgumentException when the path is unfit at the offset, which for a fold is
  ///   found where the line reaches it, after the cells before it were visited
  public static boolean visit(
      List<Position> corners, List<Long> radii, long across, Predicate<Path.Cell> visitor) {
    CurvedLine line = of(corners, radii).orElseThrow();
    if (line.unfitAt(across)) {
      throw new IllegalArgumentException("the path cannot be laid at an offset of " + across);
    }

    return line.stepped(across, visitor);
  }

  /// The cells of the walks of the line of a path that fits, each walk's first cell left out but
  /// the first walk's, with no step undone and nothing refused. Tests compare it with a plain
  /// reading of how the folds are undone.
  static List<LineCell> listed(List<Position> corners, List<Long> radii, long across) {
    var cells = new ArrayList<LineCell>();
    CurvedLine line = of(corners, radii).orElseThrow();
    line.new Steps(line.stretches(across), Reading.RAW).forEachRemaining(cells::add);
    return cells;
  }

  /// Whether the path can be laid at an offset, which for a fold takes a walk of the line, when a
  /// walk of it can start a fold, as far as the last such fold or the first that passes its bound.
  ///
  /// @param corners the corners
  /// @param radii the radius of each corner
  /// @param across the offset to the right of the path
  /// @return whether the path can be laid at the offset
  public static boolean fitsAt(List<Position> corners, List<Long> radii, long across) {
    return of(corners, radii)
        .filter(line -> !line.unfitAt(across))
        .filter(line -> line.foldsFit(across))
        .isPresent();
  }

  /// Refuses a walked path that fits unless it can be laid at every offset from one to another,
  /// before any line is laid. The tests on the corners, a few sums for each corner, are made at
  /// every offset before any line is walked for a fold, and each runs from the outermost offsets
  /// in, where a band too wide for its path is unfit, so such a band is refused at once.
  ///
  /// @param corners the corners of a path that fits
  /// @param radii the radius of each corner
  /// @param from the lowest offset, within the bound
  /// @param to the highest offset, within the bound
  /// @throws IllegalArgumentException when the path is unfit at an offset from `from` to `to`
  static void refuseUnfit(List<Position> corners, List<Long> radii, long from, long to) {
    CurvedLine line = of(corners, radii).orElseThrow();
    OptionalLong cornered = outermostWhere(from, to, line::unfitAt);
    if (cornered.isPresent()) {
      throw new IllegalArgumentException(
          "the path cannot be laid at an offset of " + cornered.getAsLong());
    }

    OptionalLong folded = outermostWhere(from, to, across -> !line.foldsFit(across));
    if (folded.isPresent()) {
      throw new IllegalArgumentException(
          "the line folds back on itself too far at an offset of " + folded.getAsLong());
    }
  }

  /// The first offset from one to another that a test holds for, taking them by size from the
  /// largest down, the positive first of two of one size; none when it holds for none.
  private static OptionalLong outermostWhere(long from, long to, LongPredicate test) {
    long low = from;
    long high = to;
    while (low <= high) {
      long across = Math.abs(high) >= Math.abs(low) ? high-- : low++;
      if (test.test(across)) {
        return OptionalLong.of(across);
      }
    }

    return OptionalLong.empty();
  }

  /// Whether no fold of the line passes its bound. A fold starts only at the first cell of a walk
  /// that can start one, so a line with no such walk is not walked.
  private boolean foldsFit(long across) {
    List<Stretch> stretches = stretches(across);
    if (stretches.stream().noneMatch(Stretch::startsFold)) {
      return true;
    }

    return new Steps(stretches, Reading.UNDONE).fits();
  }

  /// A walk of the line and what a fold that starts in it is held to.
  ///
  /// @param walk the walk
  /// @param corner the corner of the piece the walk is a part of
  /// @param bound the depth a fold that starts in the walk may reach
  /// @param hold the cells to hold back while the walk is taken, so that a fold at the start of a
  ///   walk to come can undo them
  /// @param startsFold whether a fold can start at the walk's first cell
  private record Stretch(Walk walk, int corner, long bound, long hold, boolean startsFold) {}

  /// Where a walk starts and ends, as cells.
  private record Course(long fromX, long fromZ, long toX, long toZ) {
    static Course of(Walk walk) {
      return new Course(
          cell(walk.from().x()), cell(walk.from().z()), cell(walk.to().x()), cell(walk.to().z()));
    }

    long signX() {
      return Long.signum(toX - fromX);
    }

    long signZ() {
      return Long.signum(toZ - fromZ);
    }

    long steps() {
      return Math.abs(toX - fromX) + Math.abs(toZ - fromZ);
    }

    /// Whether the step from a cell goes along x.
    boolean alongX(Track track, long cellX, long cellZ) {
      return cellX != toX && (cellZ == toZ || track.alongX(cellX, cellZ, signX(), signZ()));
    }

    /// The cell after the start, when the walk has a step.
    long[] first(Track track) {
      boolean along = alongX(track, fromX, fromZ);
      return new long[] {fromX + (along ? signX() : 0), fromZ + (along ? 0 : signZ())};
    }

    /// Whether a cell is one of the two cells a walk can be at just before its end.
    boolean beforeEnd(long[] cell) {
      boolean alongX = cell[0] == toX - signX() && cell[1] == toZ;
      boolean alongZ = cell[0] == toX && cell[1] == toZ - signZ();
      return alongX || alongZ;
    }
  }

  /// The walks of the line in order, each with its bound and what to hold back.
  private List<Stretch> stretches(long across) {
    var walks = new ArrayList<Walk>();
    var corners = new ArrayList<Integer>();
    var bounds = new ArrayList<Long>();
    List<Piece> pieces = pieces(across);

    for (int p = 0; p < pieces.size(); p++) {
      long before = radius[pieces.get(Math.max(p - 1, 0)).corner()] + Math.abs(across) + 1;
      for (Walk walk : pieces.get(p).walks()) {
        walks.add(walk);
        corners.add(pieces.get(p).corner());
        bounds.add(before);
      }
    }

    List<Course> courses = walks.stream().map(Course::of).toList();
    boolean[] starts = starts(walks, courses);
    long[] holds = holds(courses, bounds, starts);
    var stretches = new ArrayList<Stretch>();
    for (int w = 0; w < walks.size(); w++) {
      stretches.add(new Stretch(walks.get(w), corners.get(w), bounds.get(w), holds[w], starts[w]));
    }

    return stretches;
  }

  /// Whether a fold can start at the first cell of each walk. A fold starts at the first cell a
  /// walk gives after its start, and only when that cell is one of the two a walk before it could
  /// have ended by: within a walk, a cell is never at the place of the one two before it. A walk
  /// without a step has no cell, starts none and is passed over.
  private static boolean[] starts(List<Walk> walks, List<Course> courses) {
    var starts = new boolean[walks.size()];
    int prev = -1;
    for (int w = 0; w < walks.size(); w++) {
      if (courses.get(w).steps() == 0) {
        continue;
      }

      long[] first = courses.get(w).first(walks.get(w).track());
      starts[w] = prev >= 0 && courses.get(prev).beforeEnd(first);
      prev = w;
    }

    return starts;
  }

  /// The cells to hold back while each walk is taken: those that a fold at the start of a walk to
  /// come could undo. Only a walk that can start a fold adds its bound to what is held, whatever
  /// walk came before it. A walk after one that may be in a fold cannot tell whether it takes its
  /// cells, so it covers none of what the folds after it could undo. A walk that starts no fold
  /// after a walk that takes all its cells takes all its own, and covers that many. A walk without
  /// a step has no cell and changes nothing.
  private static long[] holds(List<Course> courses, List<Long> bounds, boolean[] starts) {
    int count = courses.size();
    var settled = new boolean[count];
    int prev = -1;
    for (int w = 0; w < count; w++) {
      if (courses.get(w).steps() == 0) {
        settled[w] = prev >= 0 && settled[prev];
        continue;
      }

      settled[w] = !(prev >= 0 && (!settled[prev] || starts[w]));
      prev = w;
    }

    var holds = new long[count];
    long ahead = 0;
    for (int w = count - 1; w >= 0; w--) {
      holds[w] = ahead;
      long own = starts[w] ? bounds.get(w) : 0;
      ahead = own + (settled[w] ? Math.max(0, ahead - courses.get(w).steps()) : ahead);
    }

    return holds;
  }

  /// Gives each cell of the walks of the line to a visitor, each walk's first cell left out but the
  /// first walk's, with a step straight back undone, until it answers `false`, and says whether it
  /// never did.
  ///
  /// @throws IllegalArgumentException when a fold passes its bound
  private boolean stepped(long across, Predicate<Path.Cell> visitor) {
    var steps = new Steps(stretches(across), Reading.UNDONE);
    while (steps.hasNext()) {
      if (!visitor.test(steps.next().cell())) {
        return false;
      }
    }

    return true;
  }

  /// How the cells of the walks are read: every one, or with each step straight back undone.
  private enum Reading {
    RAW,
    UNDONE
  }

  /// The cells of the walks of the line, each walk's first cell left out but the first walk's, read
  /// one at a time. Unless they are read raw, a step straight back is undone: the cells wait in a
  /// taking until no fold can drop them, so a read walks only as far as the next cell needs.
  private final class Steps implements Iterator<LineCell> {
    private final List<Stretch> stretches;
    private final Reading reading;
    private final ArrayDeque<LineCell> ready = new ArrayDeque<>();
    private final Taking taking = new Taking(ready);
    private int next = 1;
    private Stretch stretch;
    private Course course;
    private long cx;
    private long cz;
    private long walked;
    private boolean started;
    private boolean ended;

    /// The cells of the walks of a line, from the start of its first walk.
    Steps(List<Stretch> stretches, Reading reading) {
      this.stretches = stretches;
      this.reading = reading;
      this.stretch = stretches.getFirst();
      this.course = Course.of(stretch.walk());
      this.cx = course.fromX();
      this.cz = course.fromZ();
      taking.begin(stretch);
    }

    /// Whether the line has a cell left.
    ///
    /// @throws IllegalArgumentException when the walk to it passes the bound of a fold
    @Override
    public boolean hasNext() {
      while (ready.isEmpty() && !ended) {
        advance();
        if (taking.refused()) {
          throw new IllegalArgumentException("the line folds back on itself too far");
        }
      }

      return !ready.isEmpty();
    }

    @Override
    public LineCell next() {
      if (!hasNext()) {
        throw new NoSuchElementException("the line has no cell left");
      }

      return ready.removeFirst();
    }

    /// Reads the cells of the line, and says whether no fold passed its bound on the way. Past the
    /// last walk that can start a fold, once the cell before was taken rather than undone, no cell
    /// can be undone again, so the rest of the line is not read.
    boolean fits() {
      int last = 0;
      for (int w = 0; w < stretches.size(); w++) {
        last = stretches.get(w).startsFold() ? w : last;
      }

      while (!ended && !taking.refused() && !pastEveryFold(last)) {
        advance();
        ready.clear();
      }

      return !taking.refused();
    }

    /// Whether the walk being taken comes after the last walk that can start a fold, and no fold is
    /// going on, so no cell of the line can be undone from here on.
    private boolean pastEveryFold(int last) {
      return next - 1 > last && !taking.folding();
    }

    /// Takes the next cell of the walks, or hands on what is held once there is none.
    private void advance() {
      if (!step()) {
        taking.finish();
        ended = true;
      }
    }

    /// Takes the next cell of the walks, starting the next walk where one ends, and says whether
    /// there was one. A walk's first cell is left out but the first walk's. Each step moves one
    /// cell toward the end, so a walk ends after exactly the steps of its course.
    ///
    /// @throws IllegalStateException when a walk is not at its end cell after those steps, which
    ///   only a defect in the choice of a step can cause, and which would otherwise walk on without
    ///   end
    private boolean step() {
      if (!started) {
        started = true;
        take();
        return true;
      }

      while (walked == course.steps()) {
        ended(course);
        if (next == stretches.size()) {
          return false;
        }

        stretch = stretches.get(next++);
        taking.begin(stretch);
        course = Course.of(stretch.walk());
        cx = course.fromX();
        cz = course.fromZ();
        walked = 0;
      }

      boolean alongX = course.alongX(stretch.walk().track(), cx, cz);
      cx += alongX ? course.signX() : 0;
      cz += alongX ? 0 : course.signZ();
      walked++;
      take();
      return true;
    }

    /// Checks that the walk of a course is at its end cell.
    private void ended(Course course) {
      if (cx != course.toX() || cz != course.toZ()) {
        throw new IllegalStateException(
            "a walk from "
                + course
                + " is at "
                + cx
                + ", "
                + cz
                + " after its "
                + course.steps()
                + " steps");
      }
    }

    /// Takes the cell the walk is at.
    private void take() {
      var cell = new LineCell(at(stretch.walk().track(), cx, cz), stretch.corner());
      switch (reading) {
        case RAW -> ready.addLast(cell);
        case UNDONE -> taking.take(cell);
      }
    }
  }

  /// Takes the cells of the walks one at a time. A cell at the place of the cell before the last
  /// one kept is not taken, and the last one kept is dropped, which is one step of a fold. The
  /// cells taken wait here until no fold can drop them, and are then handed on. A fold that passes
  /// its bound is refused, and nothing more is taken.
  private static final class Taking {
    private final ArrayDeque<LineCell> sink;
    private final ArrayDeque<LineCell> held = new ArrayDeque<>();
    private long handed;
    private long bound;
    private long hold;
    private long depth;
    private long limit;
    private boolean refused;

    private Taking(ArrayDeque<LineCell> sink) {
      this.sink = sink;
    }

    /// Starts a walk.
    void begin(Stretch stretch) {
      this.bound = stretch.bound();
      this.hold = stretch.hold();
    }

    /// Takes a cell, or undoes the last one, unless a fold was refused.
    void take(LineCell cell) {
      if (refused) {
        return;
      }

      if (undoes(cell)) {
        undo();
        return;
      }

      depth = 0;
      held.addLast(cell);
      handOn(hold + 2);
    }

    /// Whether a fold passed its bound.
    boolean refused() {
      return refused;
    }

    /// Whether the last cell was undone rather than taken, so a fold may still go on.
    boolean folding() {
      return depth > 0;
    }

    /// Hands on the cells that remain, unless a fold was refused.
    void finish() {
      if (!refused) {
        handOn(0);
      }
    }

    /// Whether a cell is at the place of the cell before the last one kept.
    private boolean undoes(LineCell cell) {
      if (handed + held.size() < 2) {
        return false;
      }

      if (held.size() < 2) {
        throw new IllegalStateException("a fold reaches back to cells already handed on");
      }

      var back = held.descendingIterator();
      back.next();
      return back.next().cell().at().equals(cell.cell().at());
    }

    /// Drops the last cell kept and counts a step of a fold, which starts at this walk's bound.
    private void undo() {
      if (depth == 0) {
        limit = bound;
      }

      depth++;
      refused = depth > limit;
      if (!refused) {
        held.removeLast();
      }
    }

    /// Hands on the oldest cells until `keep` are left.
    private void handOn(long keep) {
      while (held.size() > keep) {
        handed++;
        sink.addLast(held.removeFirst());
      }
    }
  }

  /// The cell of a fixed-point coordinate.
  private static long cell(long fixed) {
    return Math.floorDiv(fixed + HALF, UNIT_LONG);
  }

  private Path.Cell at(Track track, long cx, long cz) {
    return new Path.Cell(new Position(cx, y, cz), track.facing(cx, cz));
  }
}
