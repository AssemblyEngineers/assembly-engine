package org.assemblyengine.engine.plan.lower;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.stream.LongStream;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.plan.compose.Lowered;
import org.assemblyengine.extension.api.Rational;
import org.assemblyengine.extension.api.Role;
import org.assemblyengine.extension.api.RoleName;
import org.assemblyengine.extension.api.Scope;
import org.assemblyengine.extension.api.SpatialClass;
import org.assemblyengine.extension.api.lowering.Anchor;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.Key;
import org.assemblyengine.extension.api.lowering.Part;
import org.assemblyengine.extension.api.lowering.Place;
import org.assemblyengine.extension.api.lowering.Section;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInfo;
import org.junit.jupiter.api.io.TempDir;

/// Refuses a band, or a sweep of sections side by side, far too wide for its path, in a JVM whose
/// heap is small, so that a refusal that comes only after the lines inside the refused offset are
/// laid runs out of heap or time, and one decided before any line is laid comes at once.
///
/// Most paths have legs of 100 cells round one corner that turns right, so on its inside, to the
/// right, the offset legs cross beyond the far end of a leg past an offset of 100, and the path
/// cannot be laid there. To its left the lines go round the outside of the corner and can all be
/// laid, each longer than the last. One path is refused at a single offset inside its band, where
/// its line folds back too far, so a refusal that looks only at the outermost offsets misses it.
/// The lowering runs in a separate JVM with a fixed heap, so that the outcome does not depend on
/// the test JVM's heap.
class WideBandsHeapTest {
  // The lines of a band from -8192 to the first offset the walked paths refuse hold over a
  // hundred million cells, far more than this heap holds.
  private static final String HEAP = "-Xmx256m";

  // A refusal decided before any line is laid takes well under a second; laying the lines inside
  // the refused offset takes minutes or runs out of heap.
  private static final Duration LIMIT = Duration.ofMinutes(2);
  private static final Duration QUICK = Duration.ofSeconds(10);

  private static final long WIDE = 8192;

  @TempDir Path logs;

  private String test = "";

  @BeforeEach
  void named(TestInfo info) {
    test = info.getDisplayName();
  }

  /// How the JVM ended.
  private record Run(int exit, String output, String errors) {}

  /// The program of the JVM. Its argument names what it lays: `sharp` and `arc` lay the band from
  /// -8192 to 8192 of a walked path with a sharp corner and of one with an arc of radius 20;
  /// `bound` lays the band of the sharp path from the least offset a band takes to the greatest;
  /// `edge` lays the band of a segmented path beside the edge of what a `long` holds, whose cells
  /// to its right do not fit one, over the same offsets; `inner` lays the band from -8192 to 2 of a
  /// walked path of two sharp corners whose line folds back too far at the offset 1 alone; `fixed`
  /// and `keyed` lower a sweep along the sharp path with a section at every offset from -8192 to
  /// 8192, in a fixed profile or keyed at its two ends. It says what came of it and how long it
  /// took.
  static final class Lay {
    private Lay() {}

    private static final long BOUND = 1L << 25;

    // The `inner` band runs from -8192 up to 2, past the one offset its path cannot be laid at.
    private static final long INNER_TO = 2;

    private static List<Position> corners() {
      return List.of(new Position(0, 0, 0), new Position(100, 0, 0), new Position(100, 0, 100));
    }

    private static org.assemblyengine.extension.api.space.Path path(String which) {
      return switch (which) {
        case "arc" ->
            new org.assemblyengine.extension.api.space.Path(corners(), List.of(0L, 20L, 0L));
        case "edge" ->
            new org.assemblyengine.extension.api.space.Path(
                List.of(
                    new Position(0, 0, Long.MAX_VALUE - 200),
                    new Position(200, 0, Long.MAX_VALUE - 200)),
                List.of(0L, 0L),
                org.assemblyengine.extension.api.space.Path.Laying.SEGMENTED);
        case "inner" ->
            new org.assemblyengine.extension.api.space.Path(
                List.of(
                    new Position(-28, 64, -104),
                    new Position(166, 64, -30),
                    new Position(-9, 64, -42)),
                List.of(0L, 0L, 0L),
                org.assemblyengine.extension.api.space.Path.Laying.WALKED);
        default ->
            new org.assemblyengine.extension.api.space.Path(
                corners(),
                List.of(0L, 0L, 0L),
                org.assemblyengine.extension.api.space.Path.Laying.WALKED);
      };
    }

    /// `refused` when the band is refused, else `laid` and the number of its cells.
    private static String band(String which) {
      long reach = which.equals("bound") || which.equals("edge") ? BOUND : WIDE;
      long to = which.equals("inner") ? INNER_TO : reach;
      try {
        return "laid " + path(which).band(-reach, to).size();
      } catch (IllegalArgumentException refused) {
        return "refused";
      }
    }

    /// The sections of the sweeps, one at each offset from -8192 to 8192.
    private static List<Section> sections() {
      var body = new Role(new RoleName("curves:body"), SpatialClass.BODY, Scope.UNSCOPED);
      Part stone = Part.of(body, "a", new BlockState("minecraft:stone", Map.of()));
      return LongStream.rangeClosed(-WIDE, WIDE)
          .mapToObj(across -> new Section(across, 0, stone))
          .toList();
    }

    /// `unfit` when the sweep is refused as `unfit_path`, and `other` for anything else.
    private static String sweep(String which) {
      List<Anchor> anchors = corners().stream().<Anchor>map(Anchor.At::new).toList();
      List<Long> radii = List.of(0L, 0L, 0L);
      var laying = org.assemblyengine.extension.api.space.Path.Laying.WALKED;
      Form.Sweep sweep =
          which.equals("keyed")
              ? new Form.Sweep(
                  anchors,
                  radii,
                  laying,
                  List.of(),
                  List.of(),
                  List.of(
                      new Key(new Place.Fraction(new Rational(0, 1)), sections()),
                      new Key(new Place.Fraction(new Rational(1, 1)), sections())),
                  List.of())
              : new Form.Sweep(anchors, radii, laying, sections(), List.of());

      Lowered element = CurvedSweepsTest.lower(List.of(sweep), Map.of()).get("road");
      boolean unfit =
          element instanceof Lowered.Unresolved unresolved
              && unresolved.causes().equals(Set.of(Cause.UNFIT_PATH));
      return unfit ? "unfit" : "other";
    }

    /// Prints what came of it and the milliseconds it took.
    public static void main(String[] arguments) {
      long begin = System.nanoTime();
      String outcome =
          switch (arguments[0]) {
            case "fixed", "keyed" -> sweep(arguments[0]);
            default -> band(arguments[0]);
          };
      long millis = (System.nanoTime() - begin) / 1_000_000;

      System.out.println(outcome + " " + millis);
    }
  }

  private Run run(String argument) throws IOException, InterruptedException {
    Path errors = logs.resolve("errors.txt");
    var command =
        new ArrayList<>(
            List.of(
                Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                HEAP,
                "-XX:+UseG1GC",
                "-cp",
                System.getProperty("java.class.path"),
                Lay.class.getName(),
                argument));

    Process process = new ProcessBuilder(command).redirectError(errors.toFile()).start();
    if (!process.waitFor(LIMIT.toSeconds(), TimeUnit.SECONDS)) {
      process.destroyForcibly().waitFor();
      fail(
          "%s: the JVM for %s did not end within %d seconds, and its errors were: %s"
              .formatted(
                  test,
                  argument,
                  LIMIT.toSeconds(),
                  Files.readString(errors, StandardCharsets.UTF_8)));
    }

    String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
    return new Run(process.exitValue(), output, Files.readString(errors, StandardCharsets.UTF_8));
  }

  // The JVM ended, said what was expected, and took less than 10 seconds by the milliseconds it
  // printed.
  private static void assertQuickly(Run run, String outcome) {
    assertEquals(0, run.exit(), run.errors());
    assertTrue(run.output().startsWith(outcome + " "), run.output() + run.errors());

    long millis = Long.parseLong(run.output().trim().split(" ", -1)[1]);
    assertTrue(millis < QUICK.toMillis(), "took " + millis + " ms: " + run.output());
  }

  @Test
  void aBandFarTooWideForAWalkedPathWithASharpCornerIsRefusedBeforeAnyLineIsLaid()
      throws IOException, InterruptedException {
    assertQuickly(run("sharp"), "refused");
  }

  @Test
  void aBandFarTooWideForAWalkedPathWithAnArcIsRefusedBeforeAnyLineIsLaid()
      throws IOException, InterruptedException {
    assertQuickly(run("arc"), "refused");
  }

  // The offsets past the bound are refused at once, and from there in every offset is the inside
  // of the corner, so the band is refused at the first offset it tries.
  @Test
  void aBandAcrossEveryOffsetOfAWalkedPathIsRefusedBeforeAnyLineIsLaid()
      throws IOException, InterruptedException {
    assertQuickly(run("bound"), "refused");
  }

  // The path can be laid at 0, at 2 and at every offset down to -8192, and is refused at 1 by a
  // fold too deep, so the refusal is not decided at the outermost offsets. Laying the lines from
  // -8192 up to 0 before reaching it runs out of heap.
  @Test
  void aWideBandRefusedOnlyAtAnInnerOffsetByAFoldIsRefusedBeforeAnyLineIsLaid()
      throws IOException, InterruptedException {
    assertQuickly(run("inner"), "refused");
  }

  // The cells to the right of the path at an offset past 200 do not fit a `long`, so the band is
  // refused, and laying its lines from the left first holds 2 to the 25 lines of 201 cells.
  @Test
  void aSegmentedBandWhoseCellsDoNotFitALongIsRefusedBeforeAnyLineIsLaid()
      throws IOException, InterruptedException {
    assertQuickly(run("edge"), "refused");
  }

  @Test
  void aSweepOfSectionsSideBySideFarTooWideForItsPathIsRefusedAtOnce()
      throws IOException, InterruptedException {
    assertQuickly(run("fixed"), "unfit");
  }

  @Test
  void aKeyedSweepOfSectionsSideBySideFarTooWideForItsPathIsRefusedAtOnce()
      throws IOException, InterruptedException {
    assertQuickly(run("keyed"), "unfit");
  }
}
