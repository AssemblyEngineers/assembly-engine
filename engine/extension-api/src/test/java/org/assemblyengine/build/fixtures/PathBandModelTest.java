package org.assemblyengine.build.fixtures;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Random;
import org.assemblyengine.build.fixtures.CurvedPaths.Corner;
import org.assemblyengine.build.fixtures.CurvedPaths.Laying;
import org.assemblyengine.build.fixtures.CurvedPaths.Refusal;
import org.assemblyengine.extension.api.space.Path;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.Test;

/// Compares the bands a [Path] lays with those the band fixtures' model works out from the contract
/// alone, on many random paths of each kind: walked with arcs, walked with sharp corners, segmented
/// on one level and climbing, paths that cross themselves, segmented paths that pass over and under
/// themselves, and wide bands. The model's sources are compiled into these tests from the build
/// logic, so the two share no code.
class PathBandModelTest {
  /// How many paths of a kind are drawn.
  private static final int RUNS = 4000;

  /// A kind of path drawn at random: its laying and how its corners are drawn.
  private enum Kind {
    CURVED,
    SHARP,
    LEVEL,
    SLOPED,
    CROSSING,
    OVER_UNDER,
    WIDE
  }

  /// What a comparison of one kind came to: the bands compared and those with a hole.
  private record Tally(int compared, int holed, int refused) {}

  @Test
  void walkedPathsWithArcsLayTheModelsBands() {
    assertCompared(compare(Kind.CURVED, 11));
  }

  @Test
  void walkedPathsWithSharpCornersLayTheModelsBands() {
    assertCompared(compare(Kind.SHARP, 12));
  }

  @Test
  void segmentedPathsOnOneLevelLayTheModelsBands() {
    assertCompared(compare(Kind.LEVEL, 13));
  }

  @Test
  void segmentedPathsThatClimbLayTheModelsBands() {
    assertCompared(compare(Kind.SLOPED, 14));
  }

  @Test
  void pathsThatCrossThemselvesLayTheModelsBands() {
    assertCompared(compare(Kind.CROSSING, 15));
  }

  @Test
  void segmentedPathsThatPassOverAndUnderThemselvesLayTheModelsBands() {
    assertCompared(compare(Kind.OVER_UNDER, 16));
  }

  @Test
  void wideBandsLayTheModelsBands() {
    assertCompared(compare(Kind.WIDE, 17));
  }

  // Enough bands were compared, and enough of them had a hole, for the comparison to mean
  // something.
  private static void assertCompared(Tally tally) {
    assertTrue(tally.compared() > RUNS / 2, "bands were compared: " + tally);
    assertTrue(tally.holed() > RUNS / 20, "bands had holes: " + tally);
  }

  private static Tally compare(Kind kind, long seed) {
    var random = new Random(seed);
    int compared = 0;
    int holed = 0;
    int refused = 0;
    for (int run = 0; run < RUNS; run++) {
      List<Corner> corners = corners(kind, random);
      Laying laying = laying(kind, random);
      long width = kind == Kind.WIDE ? 4 + random.nextInt(7) : 1 + random.nextInt(4);
      long from = -random.nextInt((int) width);
      long to = from + width - 1;

      Optional<Integer> result = compare(corners, laying, from, to);
      if (result.isEmpty()) {
        refused++;
        continue;
      }

      compared++;
      holed += result.get() > 0 ? 1 : 0;
    }
    return new Tally(compared, holed, refused);
  }

  // Compares one band, and gives the number of its holes, or none for a band both refuse.
  private static Optional<Integer> compare(
      List<Corner> corners, Laying laying, long from, long to) {
    Optional<Refusal> refusal = CurvedPaths.refusal(corners, laying, List.of(0L));
    Path path;
    try {
      path = path(corners, laying);
    } catch (IllegalArgumentException unfit) {
      assertTrue(refusal.isPresent(), () -> "the model lays " + corners);
      return Optional.empty();
    }

    assertTrue(refusal.filter(Refusal.INVALID::equals).isEmpty(), () -> "a path of " + corners);
    Optional<List<Bands.BandCell>> model = Bands.band(corners, laying, from, to);
    if (model.isEmpty()) {
      assertThrows(
          IllegalArgumentException.class, () -> path.band(from, to), () -> said(corners, from, to));
      return Optional.empty();
    }

    var expected = new ArrayList<String>();
    model.get().forEach(cell -> expected.add(line(cell.x(), cell.y(), cell.z(), cell.across())));
    var actual = new ArrayList<String>();
    path.band(from, to)
        .forEach(
            cell -> actual.add(line(cell.at().x(), cell.at().y(), cell.at().z(), cell.across())));
    assertEquals(expected, actual, () -> said(corners, from, to));

    var lines = new HashSet<Position>();
    for (long across = from; across <= to; across++) {
      path.cells(across).forEach(cell -> lines.add(cell.at()));
    }
    return Optional.of(actual.size() - lines.size());
  }

  private static String line(long x, long y, long z, long across) {
    return x + " " + y + " " + z + " " + across;
  }

  private static String said(List<Corner> corners, long from, long to) {
    return "the band from " + from + " to " + to + " of " + corners;
  }

  private static Path path(List<Corner> corners, Laying laying) {
    List<Position> positions =
        corners.stream().map(corner -> new Position(corner.x(), corner.y(), corner.z())).toList();
    List<Long> radii = corners.stream().map(Corner::radius).toList();
    return new Path(positions, radii, Path.Laying.valueOf(laying.name()));
  }

  private static Laying laying(Kind kind, Random random) {
    return switch (kind) {
      case CURVED, SHARP -> Laying.WALKED;
      case LEVEL, SLOPED, OVER_UNDER -> Laying.SEGMENTED;
      case CROSSING, WIDE -> random.nextBoolean() ? Laying.WALKED : Laying.SEGMENTED;
    };
  }

  // The corners of a path of a kind: a few, near one another, so that its turns are sharp enough
  // and its legs close enough to leave holes.
  private static List<Corner> corners(Kind kind, Random random) {
    int count =
        switch (kind) {
          case CROSSING -> 5 + random.nextInt(3);
          case OVER_UNDER -> 4 + random.nextInt(2);
          case CURVED, SHARP, LEVEL, SLOPED, WIDE -> 3 + random.nextInt(3);
        };
    long range = kind == Kind.WIDE || kind == Kind.CURVED ? 16 : 9;
    boolean climbs = kind == Kind.SLOPED || kind == Kind.OVER_UNDER;

    var corners = new ArrayList<Corner>();
    for (int i = 0; i < count; i++) {
      long x = random.nextLong(2 * range + 1) - range;
      long z = random.nextLong(2 * range + 1) - range;
      long y = climbs ? 2L * i + random.nextInt(3) : 64;
      boolean inner = i > 0 && i < count - 1;
      long radius = kind == Kind.CURVED && inner ? random.nextInt(5) : 0;
      corners.add(new Corner(x, y, z, radius));
    }
    return corners;
  }
}
