package org.assemblyengine.build.fixtures;

import java.math.BigInteger;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

/// The cells of a sweep's path as the curved path contract gives them, worked out from the corners,
/// the radii and the way the path is laid alone. A segmented path keeps the rule of straight
/// segments; a walked path, which every path with a radius above 0 is, is laid as legs and arcs in
/// one horizontal plane, quantized to a fixed-point grid and walked one face at a time. Nothing
/// here is shared with the engine's rasterizer.
final class CurvedPaths {
  /// The fixed-point units in one cell.
  static final long UNIT = 65_536;

  /// The largest distance of a curved path's x or z from 0, its largest radius and its largest
  /// offset.
  static final long REACH = 1L << 25;

  /// The largest distance of the x or z from 0 of a point where a curved path's offset legs meet.
  static final double MEET_REACH = 1L << 28;

  private static final long HALF = UNIT / 2;

  // The kept cells the fit check holds below the last one, so that a line as long as the world is
  // checked without keeping all of it. A fold that would reach further back throws.
  private static final int HOLD = 1 << 20;

  private CurvedPaths() {}

  /// A corner of a path: a position and the radius of the arc that rounds it.
  record Corner(long x, long y, long z, long radius) {}

  /// How a path's cells are laid: walked one face at a time along its line, or as straight segments
  /// whose cells on a diagonal touch only by an edge.
  enum Laying {
    WALKED,
    SEGMENTED;

    /// The laying of a path made without one: walked when a radius is above 0, segmented otherwise.
    static Laying of(List<Corner> corners) {
      return corners.stream().anyMatch(corner -> corner.radius() > 0) ? WALKED : SEGMENTED;
    }
  }

  /// One of the four directions a cell of a path faces.
  enum Facing {
    EAST(1, 0),
    SOUTH(0, 1),
    WEST(-1, 0),
    NORTH(0, -1);

    final long dx;
    final long dz;

    Facing(long dx, long dz) {
      this.dx = dx;
      this.dz = dz;
    }

    /// The direction a quarter turn clockwise from this one, seen from above.
    Facing right() {
      return values()[(ordinal() + 1) % 4];
    }

    /// The nearest of the four directions to a horizontal direction, a tie going to the x axis.
    static Facing of(long dx, long dz) {
      if (Math.abs(dx) >= Math.abs(dz)) {
        return dx >= 0 ? EAST : WEST;
      }
      return dz > 0 ? SOUTH : NORTH;
    }

    /// The nearest of the four directions to a horizontal direction given exactly.
    static Facing of(BigInteger dx, BigInteger dz) {
      if (dx.abs().compareTo(dz.abs()) >= 0) {
        return dx.signum() >= 0 ? EAST : WEST;
      }
      return dz.signum() > 0 ? SOUTH : NORTH;
    }
  }

  /// A cell of a path and the direction it faces.
  record Cell(long x, long y, long z, Facing facing) {
    boolean samePlace(Cell other) {
      return x == other.x && y == other.y && z == other.z;
    }
  }

  /// Why a list of corners and radii makes no path.
  enum Refusal {
    /// The corners and radii break a rule of the records, so neither a `Path` nor a `Sweep` holds
    /// them.
    INVALID,
    /// The records hold them, and the curve they describe cannot be laid.
    UNFIT
  }

  /// Whether the records refuse the corners, radii and laying, or the walked path cannot be laid,
  /// either at all or at one of the offsets.
  static Optional<Refusal> refusal(List<Corner> corners, Laying laying, Collection<Long> acrosses) {
    if (corners.size() < 2 || corners.getFirst().radius() != 0 || corners.getLast().radius() != 0) {
      return Optional.of(Refusal.INVALID);
    }
    if (corners.stream().anyMatch(corner -> corner.radius() < 0)) {
      return Optional.of(Refusal.INVALID);
    }
    if (laying == Laying.SEGMENTED && Laying.of(corners) == Laying.WALKED) {
      return Optional.of(Refusal.INVALID);
    }
    if (laying == Laying.SEGMENTED) {
      return Optional.empty();
    }

    boolean laid =
        fits(corners)
            && acrosses.stream().allMatch(across -> fitsAt(corners, across))
            && acrosses.stream().noneMatch(across -> foldsTooDeep(corners, across));
    return laid ? Optional.empty() : Optional.of(Refusal.UNFIT);
  }

  /// The cells of a path that the records hold and that can be laid, moved `across` cells to its
  /// right.
  static List<Cell> cells(List<Corner> corners, Laying laying, long across) {
    return switch (laying) {
      case SEGMENTED -> straightCells(corners, across).stream().map(Taken::cell).toList();
      case WALKED -> curvedCells(corners, across);
    };
  }

  /// The corner each cell of the path moved `across` cells to its right is of, by the cell's index:
  /// for a segmented path the index of the corner its segment ends at, and for a walked one that of
  /// the corner of the piece whose walk gives it.
  static List<Integer> corners(List<Corner> corners, Laying laying, long across) {
    List<Taken> taken =
        switch (laying) {
          case SEGMENTED -> straightCells(corners, across);
          case WALKED -> take(corners, across, Integer.MAX_VALUE).taken();
        };
    return taken.stream().map(Taken::corner).toList();
  }

  // A cell of a line and the index of the corner it is of.
  private record Taken(Cell cell, int corner) {}

  // The cells of the segments, each moved toward its own right, a cell equal to the one before it
  // left out.
  private static List<Taken> straightCells(List<Corner> corners, long across) {
    var cells = new ArrayList<Taken>();
    for (int k = 0; k + 1 < corners.size(); k++) {
      Corner p = corners.get(k);
      Corner q = corners.get(k + 1);
      long dx = q.x() - p.x();
      long dy = q.y() - p.y();
      long dz = q.z() - p.z();
      long n = Math.max(Math.abs(dx), Math.max(Math.abs(dy), Math.abs(dz)));
      Facing facing = Facing.of(dx, dz);
      Facing right = facing.right();

      for (long i = 0; i <= n; i++) {
        var cell =
            new Cell(
                p.x() + nearest(i, dx, n) + across * right.dx,
                p.y() + nearest(i, dy, n),
                p.z() + nearest(i, dz, n) + across * right.dz,
                facing);
        if (cells.isEmpty() || !cells.getLast().cell().samePlace(cell)) {
          cells.add(new Taken(cell, k + 1));
        }
      }
    }
    return List.copyOf(cells);
  }

  // The offset of a segment's cell i on an axis whose difference is d, of a segment of n steps.
  private static long nearest(long i, long d, long n) {
    return n == 0 ? 0 : Math.floorDiv(2 * i * d + n, 2 * n);
  }

  // A point in binary64, before it is quantized.
  private record Spot(double x, double z) {}

  private record Leg(long dx, long dz, double length) {
    static Leg between(Corner from, Corner to) {
      long dx = to.x() - from.x();
      long dz = to.z() - from.z();
      return new Leg(dx, dz, StrictMath.sqrt((double) (dx * dx + dz * dz)));
    }

    boolean isEmpty() {
      return dx == 0 && dz == 0;
    }
  }

  // The geometry of a corner between two legs, in binary64 arithmetic as the contract writes it:
  // the
  // legs' lengths, `la * lb + dot`, the tangent length and the legs' unit vectors.
  private record Turn(
      Corner corner,
      int side,
      long dot,
      double la,
      double lb,
      double bend,
      double t,
      double uax,
      double uaz,
      double ubx,
      double ubz) {
    boolean fits() {
      if (side == 0) {
        return dot >= 0;
      }
      return corner.radius() <= 0 || (bend > 0 && t <= la && t <= lb);
    }

    double ax() {
      return corner.x() - t * uax;
    }

    double az() {
      return corner.z() - t * uaz;
    }

    double bx() {
      return corner.x() + t * ubx;
    }

    double bz() {
      return corner.z() + t * ubz;
    }

    double cx() {
      return ax() + (double) (side * corner.radius()) * -uaz;
    }

    double cz() {
      return az() + (double) (side * corner.radius()) * uax;
    }

    // Where the two legs moved `w` to their right cross.
    Spot meet(double w) {
      double q = 1 + (nax() * nbx() + naz() * nbz());
      return new Spot(
          corner.x() + w * ((nax() + nbx()) / q), corner.z() + w * ((naz() + nbz()) / q));
    }

    double nax() {
      return -uaz;
    }

    double naz() {
      return uax;
    }

    double nbx() {
      return -ubz;
    }

    double nbz() {
      return ubx;
    }
  }

  // The turn at corner i of a curved path, which has a leg on each side.
  private static Turn turn(List<Corner> corners, int i) {
    Corner at = corners.get(i);
    return turn(at, Leg.between(corners.get(i - 1), at), Leg.between(at, corners.get(i + 1)));
  }

  private static Turn turn(Corner corner, Leg incoming, Leg outgoing) {
    double la = incoming.length();
    double lb = outgoing.length();
    long cross = incoming.dx() * outgoing.dz() - incoming.dz() * outgoing.dx();
    long dot = incoming.dx() * outgoing.dx() + incoming.dz() * outgoing.dz();
    int side = Long.signum(cross);
    double bend = la * lb + (double) dot;
    double t =
        side == 0 || corner.radius() == 0
            ? 0.0
            : (double) corner.radius() * (double) Math.abs(cross) / bend;

    return new Turn(
        corner,
        side,
        dot,
        la,
        lb,
        bend,
        t,
        incoming.dx() / la,
        incoming.dz() / la,
        outgoing.dx() / lb,
        outgoing.dz() / lb);
  }

  private static boolean fits(List<Corner> corners) {
    return cornersFit(corners) && tangentsFit(corners);
  }

  private static boolean cornersFit(List<Corner> corners) {
    long y = corners.getFirst().y();
    for (Corner corner : corners) {
      if (corner.y() != y
          || Math.abs(corner.x()) > REACH
          || Math.abs(corner.z()) > REACH
          || corner.radius() > REACH) {
        return false;
      }
    }
    return true;
  }

  // Each leg must leave room for the quantized tangents of the arcs at both ends. The
  // endpoints of the path have no arcs, so only the previous corner's tangent needs to be kept.
  private static boolean tangentsFit(List<Corner> corners) {
    Leg incoming = Leg.between(corners.getFirst(), corners.get(1));
    if (incoming.isEmpty()) {
      return false;
    }

    long previous = 0;
    for (int i = 1; i + 1 < corners.size(); i++) {
      Corner corner = corners.get(i);
      Leg outgoing = Leg.between(corner, corners.get(i + 1));
      if (outgoing.isEmpty()) {
        return false;
      }

      Turn turn = turn(corner, incoming, outgoing);
      if (!turn.fits()) {
        return false;
      }
      long tangent = quantize(turn.t());
      if (previous + tangent > quantize(incoming.length())) {
        return false;
      }
      previous = tangent;
      incoming = outgoing;
    }
    return previous <= quantize(incoming.length());
  }

  // Whether a walked path that can be laid can be laid at an offset: the offset inside the reach,
  // and at each corner whose offset legs meet at a point, that point finite, inside the reach of a
  // meet point, and not beyond the far end of either leg.
  private static boolean fitsAt(List<Corner> corners, long across) {
    if (across < -REACH || across > REACH) {
      return false;
    }

    for (int i = 1; i + 1 < corners.size(); i++) {
      Corner o = corners.get(i - 1);
      Corner p = corners.get(i);
      Corner q = corners.get(i + 1);
      Turn turn = turn(corners, i);
      if (turn.side() == 0 || p.radius() - turn.side() * across > 0) {
        continue;
      }

      Spot meet = turn.meet(across);
      if (!(Math.abs(meet.x()) <= MEET_REACH && Math.abs(meet.z()) <= MEET_REACH)) {
        return false;
      }
      Point m = Point.of(meet.x(), meet.z());
      boolean behind =
          dot(m.x() - o.x() * UNIT, m.z() - o.z() * UNIT, p.x() - o.x(), p.z() - o.z()).signum()
              < 0;
      boolean past =
          dot(m.x() - q.x() * UNIT, m.z() - q.z() * UNIT, q.x() - p.x(), q.z() - p.z()).signum()
              > 0;
      if (behind || past) {
        return false;
      }
    }
    return true;
  }

  /// A binary64 value in fixed-point units, a half rounded up.
  static long quantize(double value) {
    return (long) StrictMath.floor(value * UNIT + 0.5);
  }

  // A point in fixed-point units.
  private record Point(long x, long z) {
    long cellX() {
      return Math.floorDiv(x + HALF, UNIT);
    }

    long cellZ() {
      return Math.floorDiv(z + HALF, UNIT);
    }

    static Point of(double x, double z) {
      return new Point(quantize(x), quantize(z));
    }
  }

  // A piece of the curve at one offset: a line from one point to another, facing the way its leg
  // runs, or an arc around a center. Each is of a corner, whose index and radius it keeps: a line
  // of
  // the corner its leg ends at, an arc of the corner it rounds.
  private sealed interface Piece {
    Point from();

    Point to();

    int corner();

    long cornerRadius();
  }

  private record Line(Point from, Point to, long legX, long legZ, int corner, long cornerRadius)
      implements Piece {}

  private record Arc(
      Point from, Point to, Point center, long radius, int side, int corner, long cornerRadius)
      implements Piece {}

  // The pieces of a curved path's line at an offset: a line along each leg and, at each corner that
  // turns, an arc whose radius at the offset is above 0, or else the point where the offset legs
  // meet.
  private static List<Piece> pieces(List<Corner> corners, long across) {
    double a = across;
    Corner first = corners.getFirst();
    Corner second = corners.get(1);
    double lf =
        StrictMath.sqrt(
            (double)
                ((second.x() - first.x()) * (second.x() - first.x())
                    + (second.z() - first.z()) * (second.z() - first.z())));
    Point start =
        Point.of(
            first.x() + a * (-((second.z() - first.z()) / lf)),
            first.z() + a * ((second.x() - first.x()) / lf));

    var pieces = new ArrayList<Piece>();
    Point at = start;
    for (int i = 1; i + 1 < corners.size(); i++) {
      Corner p = corners.get(i);
      Turn turn = turn(corners, i);
      long legX = p.x() - corners.get(i - 1).x();
      long legZ = p.z() - corners.get(i - 1).z();
      long offset = p.radius() - turn.side() * across;

      if (turn.side() == 0) {
        Point x = Point.of(p.x() + a * turn.nax(), p.z() + a * turn.naz());
        pieces.add(new Line(at, x, legX, legZ, i, p.radius()));
        at = x;
      } else if (offset <= 0) {
        Spot meet = turn.meet(a);
        Point x = Point.of(meet.x(), meet.z());
        pieces.add(new Line(at, x, legX, legZ, i, p.radius()));
        at = x;
      } else {
        Point from = Point.of(turn.ax() + a * turn.nax(), turn.az() + a * turn.naz());
        Point to = Point.of(turn.bx() + a * turn.nbx(), turn.bz() + a * turn.nbz());
        pieces.add(new Line(at, from, legX, legZ, i, p.radius()));
        pieces.add(
            new Arc(from, to, Point.of(turn.cx(), turn.cz()), offset, turn.side(), i, p.radius()));
        at = to;
      }
    }

    Corner last = corners.getLast();
    Corner before = corners.get(corners.size() - 2);
    double ll =
        StrictMath.sqrt(
            (double)
                ((last.x() - before.x()) * (last.x() - before.x())
                    + (last.z() - before.z()) * (last.z() - before.z())));
    Point end =
        Point.of(
            last.x() + a * (-((last.z() - before.z()) / ll)),
            last.z() + a * ((last.x() - before.x()) / ll));
    pieces.add(
        new Line(
            at,
            end,
            last.x() - before.x(),
            last.z() - before.z(),
            corners.size() - 1,
            last.radius()));
    return List.copyOf(pieces);
  }

  // The cells of a curved path's line at an offset.
  private static List<Cell> curvedCells(List<Corner> corners, long across) {
    return take(corners, across, Integer.MAX_VALUE).cells();
  }

  // Whether a fold of a curved path's line at an offset undoes more cells than its corner's radius
  // and the offset allow.
  private static boolean foldsTooDeep(List<Corner> corners, long across) {
    return take(corners, across, HOLD).tooDeep();
  }

  // Each piece walked in turn into a taking, which holds the radius of the corner of the piece
  // before the one it is walking.
  private static Taking take(List<Corner> corners, long across, int hold) {
    long y = corners.getFirst().y();
    var taking = new Taking(across, hold);
    for (Piece piece : pieces(corners, across)) {
      taking.pieceStarts(piece.corner());
      switch (piece) {
        case Line line -> walk(line.from(), line.to(), line, y, taking);
        case Arc arc -> arcCells(arc, y, taking);
      }
      taking.pieceEnds(piece.cornerRadius());
    }
    return taking;
  }

  // The cells of a line taken as they are walked: the first cell of each walk after the first left
  // out, and each step straight back undone. A fold, the cells undone in a row, can only start at
  // the first cell a walk gives, and is held to the radius of the corner of the piece before the
  // one that starts it. Below the last cell it holds at most `hold` cells, and refuses to guess at
  // a
  // fold that would reach further back.
  private static final class Taking {
    private final ArrayDeque<Taken> under = new ArrayDeque<>();
    private final long across;
    private final int hold;
    private Taken top;
    private int corner;
    private boolean walkStarts;
    private boolean dropped;
    private long radiusBefore;
    private long depth;
    private long bound;
    private boolean tooDeep;

    Taking(long across, int hold) {
      this.across = across;
      this.hold = hold;
    }

    void startWalk() {
      walkStarts = true;
    }

    // The index of the corner of the piece about to be walked, which each cell its walks give is
    // of.
    void pieceStarts(int pieceCorner) {
      corner = pieceCorner;
    }

    // The radius of the corner of the piece just walked, which a fold that the next piece starts is
    // held to.
    void pieceEnds(long cornerRadius) {
      radiusBefore = cornerRadius;
    }

    void accept(Cell cell) {
      boolean first = walkStarts;
      walkStarts = false;
      if (first && top != null) {
        return;
      }
      if (under.isEmpty() && dropped) {
        throw new IllegalStateException(
            "a fold reaches back past the " + hold + " cells the check holds");
      }

      if (!under.isEmpty() && under.getLast().cell().samePlace(cell)) {
        top = under.removeLast();
        bound = depth == 0 ? radiusBefore + Math.abs(across) + 1 : bound;
        depth++;
        tooDeep |= depth > bound;
        return;
      }
      if (top != null) {
        under.addLast(top);
      }
      top = new Taken(cell, corner);
      depth = 0;
      if (under.size() > hold) {
        under.removeFirst();
        dropped = true;
      }
    }

    List<Cell> cells() {
      return taken().stream().map(Taken::cell).toList();
    }

    List<Taken> taken() {
      var taken = new ArrayList<>(under);
      taken.add(top);
      return List.copyOf(taken);
    }

    boolean tooDeep() {
      return tooDeep;
    }
  }

  // The cells of an arc, walked in parts split where it runs parallel to an axis.
  private static void arcCells(Arc arc, long y, Taking taking) {
    long r = arc.radius() * UNIT;
    Point c = arc.center();
    long wax = arc.from().x() - c.x();
    long waz = arc.from().z() - c.z();
    long wbx = arc.to().x() - c.x();
    long wbz = arc.to().z() - c.z();

    var splits = new ArrayList<Point>();
    for (Facing axis : Facing.values()) {
      long vx = r * axis.dx;
      long vz = r * axis.dz;
      if (arc.side() * cross(wax, waz, vx, vz).signum() > 0
          && arc.side() * cross(vx, vz, wbx, wbz).signum() > 0) {
        splits.add(new Point(c.x() + vx, c.z() + vz));
      }
    }

    Point at = arc.from();
    for (Point next : ordered(arc, splits)) {
      walk(at, next, arc, y, taking);
      at = next;
    }
  }

  // The split points in the order the arc reaches them: a point comes before another when the turn
  // from it to the other goes the arc's way.
  private static List<Point> ordered(Arc arc, List<Point> splits) {
    Point c = arc.center();
    var order = new ArrayList<>(splits);
    order.sort((p, q) ->
        -arc.side() * cross(p.x() - c.x(), p.z() - c.z(), q.x() - c.x(), q.z() - c.z()).signum());
    order.add(arc.to());
    return order;
  }

  // One monotone part of a piece, walked from the cell of one point to the cell of the other, a
  // face
  // at a time, each step to the candidate nearer the curve, a tie to the one on the right.
  private static void walk(Point from, Point to, Piece piece, long y, Taking taking) {
    long x = from.cellX();
    long z = from.cellZ();
    long ex = to.cellX();
    long ez = to.cellZ();
    long sx = Long.signum(ex - x);
    long sz = Long.signum(ez - z);

    // Once a fold has passed its bound the path is unfit whatever follows, so the walk stops there
    // rather than follow a fold that may run back further than the taking holds.
    taking.startWalk();
    taking.accept(new Cell(x, y, z, facing(piece, x, z)));
    while ((x != ex || z != ez) && !taking.tooDeep()) {
      boolean stepX;
      if (x == ex) {
        stepX = false;
      } else if (z == ez) {
        stepX = true;
      } else {
        int choice = choice(piece, x, z, sx, sz);
        stepX = choice < 0 || choice == 0 && sx * sz < 0;
      }

      x += stepX ? sx : 0;
      z += stepX ? 0 : sz;
      taking.accept(new Cell(x, y, z, facing(piece, x, z)));
    }
  }

  // Which of the two steps from a cell the piece takes: below 0 the step along x, above 0 the step
  // along z, and 0 when the rule ties. A line takes the candidate whose center is nearer the line.
  // An arc looks at the point midway between the candidates' centers: inside its circle it takes
  // the candidate farther from the center, outside it the nearer one.
  private static int choice(Piece piece, long x, long z, long sx, long sz) {
    return switch (piece) {
      case Line line -> {
        long ux = line.to().x() - line.from().x();
        long uz = line.to().z() - line.from().z();
        BigInteger alongX =
            cross((x + sx) * UNIT - line.from().x(), z * UNIT - line.from().z(), ux, uz).abs();
        BigInteger alongZ =
            cross(x * UNIT - line.from().x(), (z + sz) * UNIT - line.from().z(), ux, uz).abs();
        yield alongX.compareTo(alongZ);
      }
      case Arc arc -> {
        BigInteger r = BigInteger.valueOf(2 * arc.radius() * UNIT);
        int midway =
            squared(
                    2 * x * UNIT + sx * UNIT - 2 * arc.center().x(),
                    2 * z * UNIT + sz * UNIT - 2 * arc.center().z())
                .compareTo(r.multiply(r));
        int farther =
            squared((x + sx) * UNIT - arc.center().x(), z * UNIT - arc.center().z())
                .compareTo(
                    squared(x * UNIT - arc.center().x(), (z + sz) * UNIT - arc.center().z()));
        yield midway < 0 ? -farther : midway > 0 ? farther : 0;
      }
    };
  }

  // The square of a horizontal vector's length, exactly.
  private static BigInteger squared(long x, long z) {
    BigInteger bx = BigInteger.valueOf(x);
    BigInteger bz = BigInteger.valueOf(z);
    return bx.multiply(bx).add(bz.multiply(bz));
  }

  // The direction a cell of a piece faces: a line's leg, or the arc's tangent at the cell's center.
  private static Facing facing(Piece piece, long x, long z) {
    return switch (piece) {
      case Line line -> Facing.of(line.legX(), line.legZ());
      case Arc arc -> {
        BigInteger wx = BigInteger.valueOf(x * UNIT - arc.center().x());
        BigInteger wz = BigInteger.valueOf(z * UNIT - arc.center().z());
        BigInteger side = BigInteger.valueOf(arc.side());
        yield Facing.of(wz.negate().multiply(side), wx.multiply(side));
      }
    };
  }

  // The dot product of two horizontal vectors, exactly.
  private static BigInteger dot(long ax, long az, long bx, long bz) {
    return BigInteger.valueOf(ax)
        .multiply(BigInteger.valueOf(bx))
        .add(BigInteger.valueOf(az).multiply(BigInteger.valueOf(bz)));
  }

  // The z component of the cross product of two horizontal vectors, exactly.
  private static BigInteger cross(long ax, long az, long bx, long bz) {
    return BigInteger.valueOf(ax)
        .multiply(BigInteger.valueOf(bz))
        .subtract(BigInteger.valueOf(az).multiply(BigInteger.valueOf(bx)));
  }
}
