package org.assemblyengine.engine.plan.lower;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.plan.compose.Lowered;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Rational;
import org.assemblyengine.extension.api.Role;
import org.assemblyengine.extension.api.RoleName;
import org.assemblyengine.extension.api.Scope;
import org.assemblyengine.extension.api.SpatialClass;
import org.assemblyengine.extension.api.lowering.Anchor;
import org.assemblyengine.extension.api.lowering.Brace;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.Key;
import org.assemblyengine.extension.api.lowering.Part;
import org.assemblyengine.extension.api.lowering.Place;
import org.assemblyengine.extension.api.lowering.Section;
import org.assemblyengine.extension.api.lowering.Slot;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.extension.api.space.Side;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInfo;
import org.junit.jupiter.api.io.TempDir;

/// Lowers a curved sweep far longer than the site in a JVM whose heap is small, so that a lowering
/// whose memory follows the length of the path fails with an out-of-memory error and one whose
/// memory follows the site does not. A path the contract accepts is judged against the bounds
/// without being held, so it ends outside the bounds and never in an `Error`.
///
/// The lowering runs in a separate JVM with a fixed heap, so that the outcome does not depend on
/// the test JVM's heap.
class CurvedSweepsHeapTest {
  // Holding the cells of a path of 134,217,729 cells takes well over 10 GiB, and holding those of
  // 33,554,433 cells took 3.7 GiB, so a lowering that holds the path cannot fit this heap.
  private static final String HEAP = "-Xmx256m";
  private static final int LEG_EXPONENT = 26;

  // The corner after the sharp apex of the filled sweep, and the hole its band leaves under the
  // apex, which only a fill sets.
  private static final Anchor APEX_END = CurvedSweepsTest.at(14, 2, 2);
  private static final Position APEX_HOLE = new Position(8, 2, 7);

  // The slowest correct run takes about 35 seconds; a lowering that walks a path it should have
  // refused would take far longer than this, and is failed rather than waited for.
  private static final Duration LIMIT = Duration.ofMinutes(2);

  // A terminal beside a sweep is judged by arithmetic on its segments and the cells near it, in
  // milliseconds; reading a line of 2 to the 30 cells takes over half a minute.
  private static final Duration QUICK = Duration.ofSeconds(10);

  @TempDir Path logs;

  private String test = "";

  @BeforeEach
  void named(TestInfo info) {
    test = info.getDisplayName();
  }

  /// How the lowering JVM ended.
  private record Run(int exit, String output, String errors) {}

  /// The program of the lowering JVM. Its first argument names the sweep: `legs` lowers two legs of
  /// 2 to the power of its second argument cells round a corner of radius 8, with a terminal at its
  /// start when a third argument is given; `wide` lowers a path of the greatest radius and the
  /// greatest offsets round a gentle turn; `fold` lowers a leg of 2 to the 25 cells that a second
  /// leg turns back along; `bend` lowers a path with one sharp corner followed by long legs and
  /// large arcs; `keyed` lowers a keyed profile, a brace and a slot that follows a section along
  /// legs of nearly 2 to the 25 cells that start inside the site; `wideRuns` lowers `wide` with
  /// runs for sections; `far` lowers those legs keyed to a run 2 to the 24 cells to the right;
  /// `sloped` lowers a keyed run that moves along a long segmented leg that climbs. It says what
  /// the element came to, how long it took and the greatest heap it used.
  static final class Lower {
    private Lower() {}

    /// The forms of a sweep of two legs round a corner of radius 8.
    private static List<Form> legs(String[] arguments) {
      long half = (1L << Integer.parseInt(arguments[1])) / 2;
      var path =
          List.of(
              CurvedSweepsTest.at(-half, 0, -half),
              CurvedSweepsTest.at(half, 0, -half),
              CurvedSweepsTest.at(half, 0, half));
      var forms = new ArrayList<Form>();
      forms.add(CurvedSweepsTest.curve(List.of(0L, 8L, 0L), path));
      if (arguments.length > 2) {
        forms.add(new Form.Terminal(new Position(-half, 0, -half), Side.WEST));
      }

      return forms;
    }

    /// The forms of a sweep at the greatest radius, with sections at the greatest offsets to the
    /// left and the right, round a turn gentle enough that the tangent fits its legs.
    private static List<Form> wide() {
      long world = 1L << 25;
      var path =
          List.of(
              CurvedSweepsTest.at(-world, 0, 0),
              CurvedSweepsTest.at(0, 0, 0),
              CurvedSweepsTest.at(world - 1, 0, 1L << 20));
      return List.of(CurvedSweepsTest.curveAt(List.of(0L, world, 0L), path, 0, -world, world - 1));
    }

    /// The forms of that sweep with each section a run two cells high, which lays it as a profile
    /// that varies.
    private static List<Form> wideRuns() {
      var sweep = (Form.Sweep) wide().getFirst();
      List<Section> runs =
          sweep.profile().stream()
              .map(section -> Section.run(section.across(), 0, 1, section.part()))
              .toList();
      return List.of(new Form.Sweep(sweep.path(), sweep.radii(), runs, List.of()));
    }

    /// The forms of a sweep along the legs of [#keyed()] keyed at its start and its end to a deck
    /// and a run two cells high at 2 to the 24 cells to its right.
    private static List<Form> far() {
      var keyed = (Form.Sweep) keyed().getFirst();
      var body = new Role(new RoleName("curves:body"), SpatialClass.BODY, Scope.UNSCOPED);
      Part stone = Part.of(body, "a", new BlockState("minecraft:stone", Map.of()));
      List<Section> sections =
          List.of(new Section(0, 0, stone), Section.run(1L << 24, 0, 1, stone));
      List<Key> keys =
          List.of(
              new Key(new Place.Fraction(new Rational(0, 1)), sections),
              new Key(new Place.Fraction(new Rational(1, 1)), sections));
      return List.of(
          new Form.Sweep(
              keyed.path(), keyed.radii(), keyed.laying(), List.of(), List.of(), keys, List.of()));
    }

    /// The forms of a keyed sweep whose three sections side by side, from the first station to the
    /// last before the second corner, go round a sharp apex inside the site and leave a hole of
    /// their band there, and whose leg after that corner, of 2 to the 24 cells, has none.
    private static List<Form> filled() {
      var path = List.of(CurvedSweepsTest.at(2, 2, 2), CurvedSweepsTest.at(8, 2, 8), APEX_END);
      var far = new ArrayList<>(path);
      far.add(CurvedSweepsTest.at(14, 2, -(1L << 24)));
      var body = new Role(new RoleName("curves:body"), SpatialClass.BODY, Scope.UNSCOPED);
      Part stone = Part.of(body, "a", new BlockState("minecraft:stone", Map.of()));
      List<Section> sections =
          List.of(new Section(-1, 0, stone), new Section(0, 0, stone), new Section(1, 0, stone));
      List<Key> keys =
          List.of(
              new Key(new Place.Station(0), sections), new Key(new Place.Station(24), List.of()));
      return List.of(
          new Form.Sweep(
              far,
              List.of(0L, 0L, 0L, 0L),
              org.assemblyengine.extension.api.space.Path.Laying.WALKED,
              List.of(),
              List.of(),
              keys,
              List.of()));
    }

    /// The cells of a band five lines wide along a walked path on the diagonal of a square 2 to the
    /// 16 cells on a side, whose box even a grid of one bit a column could not hold in this heap.
    /// It says `band` and the number of cells, rather than what an element came to.
    private static String band() {
      long side = 1L << 16;
      var path =
          new org.assemblyengine.extension.api.space.Path(
              List.of(new Position(0, 0, 0), new Position(side, 0, side)),
              List.of(0L, 0L),
              org.assemblyengine.extension.api.space.Path.Laying.WALKED);
      return "band " + path.band(-2, 2).size();
    }

    /// The forms of a leg of the greatest length that a second leg turns back along, round a corner
    /// of radius 3.
    private static List<Form> fold() {
      var path =
          List.of(
              CurvedSweepsTest.at(0, 0, 0),
              CurvedSweepsTest.at(1L << 25, 0, 0),
              CurvedSweepsTest.at(0, 0, 1),
              CurvedSweepsTest.at(0, 0, 40));
      return List.of(CurvedSweepsTest.curve(List.of(0L, 0L, 3L, 0L), path));
    }

    /// The forms of a sweep along legs of nearly 2 to the 25 cells round a corner of radius 8,
    /// starting inside the site: a deck, a rib keyed to sink at the middle, a wall two cells high
    /// beside them, a brace from the rib to the deck and a slot that follows the rib. Each station
    /// on the first leg is of its corner, as is every cell of the leg on each line, so a search for
    /// a station's cell that reads its corner's cells holds the leg.
    private static List<Form> keyed() {
      long far = (1L << 25) - 1;
      var path =
          List.of(
              CurvedSweepsTest.at(2, 2, 2),
              CurvedSweepsTest.at(far, 2, 2),
              CurvedSweepsTest.at(far, 2, far));
      var body = new Role(new RoleName("curves:body"), SpatialClass.BODY, Scope.UNSCOPED);
      Part stone = Part.of(body, "a", new BlockState("minecraft:stone", Map.of()));
      Name rib = new Name("rib");
      List<Key> keys = new ArrayList<>();
      for (long[] key : new long[][] {{0, 1, -1}, {1, 2, -2}, {1, 1, -1}}) {
        keys.add(
            new Key(
                new Place.Fraction(new Rational(key[0], key[1])),
                List.of(
                    new Section(0, 0, stone),
                    new Section(0, key[2], key[2], stone, Optional.of(rib)),
                    Section.run(1, 0, 2, stone))));
      }

      var brace =
          new Brace(new Brace.End(rib), new Brace.End(rib), 2, 4, 0, new Brace.Parts(stone));
      var slot = new Slot(new Name("posts"), 0, 1, 3, Optional.of(rib));
      return List.of(
          new Form.Sweep(
              path,
              List.of(0L, 8L, 0L),
              org.assemblyengine.extension.api.space.Path.Laying.WALKED,
              List.of(),
              List.of(slot),
              keys,
              List.of(brace)));
    }

    /// The forms of a keyed run along a segmented leg of nearly 2 to the 25 cells that climbs one
    /// cell every two, starting inside the site: the run moves two lines to the right by station 4,
    /// inside the site, where its joins span the heights of two stations' cells, and back by the
    /// last station.
    private static List<Form> sloped() {
      long far = (1L << 25) - 1;
      var path = List.of(CurvedSweepsTest.at(2, 2, 2), CurvedSweepsTest.at(far, 2 + far / 2, 2));
      var body = new Role(new RoleName("curves:body"), SpatialClass.BODY, Scope.UNSCOPED);
      Part stone = Part.of(body, "a", new BlockState("minecraft:stone", Map.of()));
      Name run = new Name("run");
      List<Key> keys =
          List.of(
              new Key(new Place.Station(0), List.of(new Section(0, 0, 1, stone, Optional.of(run)))),
              new Key(new Place.Station(4), List.of(new Section(2, 0, 1, stone, Optional.of(run)))),
              new Key(
                  new Place.Fraction(new Rational(1, 1)),
                  List.of(new Section(0, 0, 1, stone, Optional.of(run)))));
      return List.of(
          new Form.Sweep(
              path,
              List.of(0L, 0L),
              org.assemblyengine.extension.api.space.Path.Laying.SEGMENTED,
              List.of(),
              List.of(),
              keys,
              List.of()));
    }

    /// The forms of a path whose second corner turns back sharply, so that the walk after it can
    /// start a fold, and whose later legs and arcs are as long and as wide as a path can be there.
    private static List<Form> bend() {
      long far = 25165824;
      var path =
          List.of(
              CurvedSweepsTest.at(-(1L << 25), 0, 0),
              CurvedSweepsTest.at(0, 0, 0),
              CurvedSweepsTest.at(-8388608, 0, 8388608),
              CurvedSweepsTest.at(-8388608, 0, far),
              CurvedSweepsTest.at(far, 0, far),
              CurvedSweepsTest.at(far, 0, -far),
              CurvedSweepsTest.at(-far, 0, -far));
      var radii = List.of(0L, 0L, 1L << 21, 1L << 23, 1L << 23, 1L << 23, 0L);
      return List.of(CurvedSweepsTest.curve(radii, path));
    }

    /// What the element came to: `outside` for one with no cell whose path reaches outside the
    /// bounds, `filled` for one inside them that sets the hole at the apex of [#filled()], `unfit`
    /// for one refused as `unfit_path`, and `other` for anything else.
    private static String outcome(Lowered element) {
      if (element instanceof Lowered.Composed composed
          && composed.outside()
          && composed.cells().isEmpty()) {
        return "outside";
      }

      if (element instanceof Lowered.Composed composed
          && !composed.outside()
          && composed.cells().containsKey(APEX_HOLE)) {
        return "filled";
      }

      if (element instanceof Lowered.Unresolved unresolved
          && unresolved.causes().equals(Set.of(Cause.TERMINAL_OUTSIDE))) {
        return "terminalOutside";
      }

      boolean unfit =
          element instanceof Lowered.Unresolved unresolved
              && unresolved.causes().equals(Set.of(Cause.UNFIT_PATH));
      return unfit ? "unfit" : "other";
    }

    /// The forms of a straight segmented sweep of 2 to the 30 cells from x -2 to the 29, with two
    /// sections side by side, and a terminal: `aside` 5 cells to the left of its middle, farther
    /// than any hole of their band lies; `beside` 3 cells to the left, as near as a hole could lie;
    /// `end` at its first end, facing back along it.
    private static List<Form> terminal(String where) {
      long half = 1L << 29;
      var body = new Role(new RoleName("curves:body"), SpatialClass.BODY, Scope.UNSCOPED);
      Part stone = Part.of(body, "a", new BlockState("minecraft:stone", Map.of()));
      var sweep =
          new Form.Sweep(
              List.of(CurvedSweepsTest.at(-half, 2, 2), CurvedSweepsTest.at(half, 2, 2)),
              List.of(0L, 0L),
              List.of(new Section(0, 0, stone), new Section(1, 0, stone)),
              List.of());
      var terminal =
          switch (where) {
            case "aside" -> new Form.Terminal(new Position(0, 2, -3), Side.NORTH);
            case "beside" -> new Form.Terminal(new Position(0, 2, -1), Side.NORTH);
            default -> new Form.Terminal(new Position(-half, 2, 2), Side.WEST);
          };
      return List.of(sweep, terminal);
    }

    /// Prints what the element came to, the milliseconds and the megabytes of the greatest heap
    /// sampled.
    public static void main(String[] arguments) throws InterruptedException {
      if (arguments[0].equals("band")) {
        System.out.println(band());
        return;
      }

      List<Form> forms =
          switch (arguments[0]) {
            case "legs" -> legs(arguments);
            case "wide" -> wide();
            case "bend" -> bend();
            case "keyed" -> keyed();
            case "wideRuns" -> wideRuns();
            case "far" -> far();
            case "filled" -> filled();
            case "sloped" -> sloped();
            case "aside", "beside", "end" -> terminal(arguments[0]);
            default -> fold();
          };

      var peak = new long[1];
      var sampler =
          new Thread(() -> {
            var memory = ManagementFactory.getMemoryMXBean();
            while (!Thread.currentThread().isInterrupted()) {
              peak[0] = Math.max(peak[0], memory.getHeapMemoryUsage().getUsed());
              try {
                Thread.sleep(5);
              } catch (InterruptedException done) {
                return;
              }
            }
          });
      sampler.setDaemon(true);
      sampler.start();

      long begin = System.nanoTime();
      Lowered element = CurvedSweepsTest.lower(forms, Map.of()).get("road");
      long millis = (System.nanoTime() - begin) / 1_000_000;
      sampler.interrupt();
      sampler.join();

      System.out.println(outcome(element) + " " + millis + " " + peak[0] / (1 << 20));
    }
  }

  private Run run(String... arguments) throws IOException, InterruptedException {
    Path errors = logs.resolve("errors-" + arguments.length + ".txt");
    var command =
        new ArrayList<>(
            List.of(
                Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                HEAP,
                "-XX:+UseG1GC",
                "-cp",
                System.getProperty("java.class.path"),
                Lower.class.getName()));
    command.addAll(List.of(arguments));

    Process process = new ProcessBuilder(command).redirectError(errors.toFile()).start();
    if (!process.waitFor(LIMIT.toSeconds(), TimeUnit.SECONDS)) {
      process.destroyForcibly().waitFor();
      fail(
          "%s: the lowering JVM for %s did not end within %d seconds, and its errors were: %s"
              .formatted(
                  test,
                  String.join(" ", arguments),
                  LIMIT.toSeconds(),
                  Files.readString(errors, StandardCharsets.UTF_8)));
    }

    String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
    return new Run(process.exitValue(), output, Files.readString(errors, StandardCharsets.UTF_8));
  }

  @Test
  void aCurvedSweepLongerThanTheSiteIsOutsideTheBoundsWithoutHoldingItsPath()
      throws IOException, InterruptedException {
    Run run = run("legs", Integer.toString(LEG_EXPONENT));

    assertEquals(0, run.exit(), run.errors());
    assertTrue(run.output().startsWith("outside "), run.output() + run.errors());
  }

  @Test
  void aTerminalOnThatSweepIsJudgedWithoutHoldingItsPathEither()
      throws IOException, InterruptedException {
    Run run = run("legs", Integer.toString(LEG_EXPONENT), "terminal");

    assertEquals(0, run.exit(), run.errors());
    assertTrue(run.output().startsWith("outside "), run.output() + run.errors());
  }

  // The bound of a fold at this radius and these offsets is over 2 to the 26, so a lowering that
  // holds back that many cells before each walk to come, rather than those a fold at the start of
  // the walk could undo, runs out of heap on the legs of 2 to the 25 cells.
  @Test
  void aPathAtTheGreatestRadiusAndOffsetsHoldsBackNoCellsForAFoldItCannotHave()
      throws IOException, InterruptedException {
    Run run = run("wide");

    assertEquals(0, run.exit(), run.errors());
    assertTrue(run.output().startsWith("outside "), run.output() + run.errors());
  }

  // Only the walk after the sharp corner can start a fold, so only its bound of 1 is held back
  // while the long walks after it are taken. A lowering that holds the bound of every walk after a
  // walk that can start a fold holds over 2 to the 23 cells before each arc, and runs out of heap.
  @Test
  void aSharpCornerBeforeLongLegsAndLargeArcsHoldsBackNoCellsForTheWalksAfterIt()
      throws IOException, InterruptedException {
    Run run = run("bend");

    assertEquals(0, run.exit(), run.errors());
    assertTrue(run.output().startsWith("outside "), run.output() + run.errors());
  }

  // Holding the cells of one leg of a line takes several GiB, so a lowering that reads to the last
  // cell of a station's corner for each station's cell runs out of heap at the first station.
  @Test
  void aKeyedSweepWithABraceAndAFollowingSlotFindsEachStationsCellWithoutHoldingTheLeg()
      throws IOException, InterruptedException {
    Run run = run("keyed");

    assertEquals(0, run.exit(), run.errors());
    assertTrue(run.output().startsWith("outside "), run.output() + run.errors());
  }

  // A search for a station's cell reads about three times the distance from the station to its
  // line, so a lowering that searches a line at 2 to the 25 cells before it judges the section's
  // cell there against the bounds holds tens of millions of cells and runs out of heap.
  @Test
  void runsAtTheGreatestOffsetsAreOutsideTheBoundsBeforeTheirLinesAreSearched()
      throws IOException, InterruptedException {
    Run run = run("wideRuns");

    assertEquals(0, run.exit(), run.errors());
    assertTrue(run.output().startsWith("outside "), run.output() + run.errors());
  }

  // The stations of the leg are counted and its keys placed without holding its cells, which take
  // several GiB, and each join the run makes as it moves is laid from its two ends alone.
  @Test
  void aLongSlopedKeyedSweepWhoseRunMovesIsOutsideTheBoundsWithoutHoldingItsPath()
      throws IOException, InterruptedException {
    Run run = run("sloped");

    assertEquals(0, run.exit(), run.errors());
    assertTrue(run.output().startsWith("outside "), run.output() + run.errors());
  }

  // The deck is inside the site at the first station, and the run 2 to the 24 cells to its right
  // is not, so its line is never searched.
  @Test
  void aKeyedRunFarToTheRightIsOutsideTheBoundsBeforeItsLineIsSearched()
      throws IOException, InterruptedException {
    Run run = run("far");

    assertEquals(0, run.exit(), run.errors());
    assertTrue(run.output().startsWith("outside "), run.output() + run.errors());
  }

  // A grid of the band's box holds 2 to the 32 columns, which is 512 MiB at one bit a column, while
  // the line cells and the columns near them are a few hundred thousand.
  @Test
  void aLongWideBandIsLaidWithoutAGridOfItsBox() throws IOException, InterruptedException {
    Run run = run("band");

    assertEquals(0, run.exit(), run.errors());
    assertTrue(run.output().startsWith("band "), run.output() + run.errors());
  }

  // The band of the run of the three sections goes along the whole path, and holding its lines
  // takes several GiB, so a fill that reads the band beyond the site to find the hole at the apex
  // runs out of heap.
  @Test
  void aKeyedSweepFillsTheHoleAtItsApexWithoutReadingItsBandAlongTheLongLeg()
      throws IOException, InterruptedException {
    Run run = run("filled");

    assertEquals(0, run.exit(), run.errors());
    assertTrue(run.output().startsWith("filled "), run.output() + run.errors());
  }

  // Reading the two lines of 2 to the 30 cells each to look for a hole at the terminal takes far
  // longer than the limit, so a check that reads a band before it knows the terminal is too far
  // from the path for any hole fails here.
  @Test
  void aTerminalFarFromALongSegmentedSweepIsJudgedWithoutReadingItsBand()
      throws IOException, InterruptedException {
    Run run = run("aside");

    assertEquals(0, run.exit(), run.errors());
    assertTrue(run.output().startsWith("terminalOutside "), run.output() + run.errors());
  }

  // Each line of a segmented sweep is read only where it can meet the cells near the terminal, so
  // a terminal on or near a line of 2 to the 30 cells is judged in the time of a short one. Reading
  // either line whole takes over half a minute.
  @Test
  void aTerminalAtTheEndOfALongSegmentedSweepIsJudgedWithoutReadingItsLines()
      throws IOException, InterruptedException {
    Run run = run("end");

    assertEquals(0, run.exit(), run.errors());
    assertTrue(run.output().startsWith("outside "), run.output() + run.errors());
    assertQuick(run);
  }

  @Test
  void aTerminalNearTheMiddleOfALongSegmentedSweepIsJudgedWithoutReadingItsLines()
      throws IOException, InterruptedException {
    Run run = run("beside");

    assertEquals(0, run.exit(), run.errors());
    assertTrue(run.output().startsWith("terminalOutside "), run.output() + run.errors());
    assertQuick(run);
  }

  // The lowering took less than 10 seconds, by the milliseconds the lowering JVM printed.
  private static void assertQuick(Run run) {
    long millis = Long.parseLong(run.output().trim().split(" ", -1)[1]);
    assertTrue(millis < QUICK.toMillis(), "took " + millis + " ms: " + run.output());
  }

  @Test
  void aLegOfTheGreatestLengthThatTheNextLegTurnsBackAlongIsRefusedWithoutWalkingBackAlongIt()
      throws IOException, InterruptedException {
    Run run = run("fold");

    assertEquals(0, run.exit(), run.errors());
    assertTrue(run.output().startsWith("unfit "), run.output() + run.errors());
  }
}
