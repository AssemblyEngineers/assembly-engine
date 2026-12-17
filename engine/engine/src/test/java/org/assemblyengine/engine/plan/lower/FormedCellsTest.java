package org.assemblyengine.engine.plan.lower;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.TimeUnit;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.language.Site;
import org.assemblyengine.engine.plan.PlanData;
import org.assemblyengine.engine.plan.compose.Lowered;
import org.assemblyengine.engine.registry.Lowers;
import org.assemblyengine.engine.registry.Registration;
import org.assemblyengine.extension.api.Role;
import org.assemblyengine.extension.api.RoleName;
import org.assemblyengine.extension.api.Scope;
import org.assemblyengine.extension.api.SpatialClass;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.Part;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.extension.api.space.Side;
import org.assemblyengine.sync.protocol.Snapshot;
import org.assemblyengine.world.snapshot.StoredSnapshot;
import org.junit.jupiter.api.Test;

/// Checks pre-clipping column membership and the stored cells it reads to judge a terminal.
class FormedCellsTest {
  private static final String AIR = "minecraft:air";
  private static final String STONE = "minecraft:stone";
  private static final String SNOW = "minecraft:snow";
  private static final Role BODY =
      new Role(new RoleName("deck:body"), SpatialClass.BODY, Scope.UNSCOPED);
  private static final Part PART = Part.of(BODY, "a", new BlockState(STONE, Map.of()));

  @Test
  void anEmptyIntersectionNeedsNoStoredReads() {
    Form.Columns columns = columns(0, 8);
    var beside = new Position(5, 0, 4);

    expectFill(false, columns, span(0, 8), -1, Map.of());
    expectFill(true, columns, new Box(beside, beside), 0, Map.of());
    expectFill(true, columns, span(9, 12), 0, Map.of());
    expectFill(true, columns, span(0, 3), 4, Map.of());
  }

  @Test
  void aCellBelowTheSiteCanStillBeFilledOrBlockedByGroundInsideIt() {
    Form.Columns columns = columns(0, 8);
    Box bounds = span(3, 5);

    expectFill(true, columns, bounds, 1, Map.of(8L, STONE, 1L, STONE), 5, 4, 3);
    expectFill(false, columns, bounds, 1, Map.of(3L, STONE), 5, 4, 3);
  }

  @Test
  void membershipPassesAirListedBlocksAndUnknownContentBeforeGround() {
    Form.Columns columns = columns(0, 6, SNOW);
    Map<Long, String> stored = Map.of(6L, AIR, 5L, SNOW, 3L, STONE, 1L, STONE);

    expectFill(true, columns, span(0, 6), 4, stored, 6, 5, 4);
    expectFill(false, columns, span(0, 6), 1, stored, 6, 5, 4, 3);
  }

  @Test
  void unknownGroundStillTakesPrecedenceOverAnInvalidTerminal() {
    Lowered lowered = lower(span(0, 16), 0, columns(15, 16), new Form.Terminal(at(14), Side.DOWN));

    assertEquals(
        Set.of(Cause.UNKNOWN_GROUND), assertInstanceOf(Lowered.Unresolved.class, lowered).causes());
  }

  @Test
  void aFullHeightFormReadsOnlyTheSite() throws IOException, InterruptedException {
    runIsolated("full-height");
  }

  @Test
  void aColumnStopsAtTheLowestSignedCoordinate() throws IOException, InterruptedException {
    runIsolated("lowest-cell");
  }

  private static void fullHeight() {
    Form.Columns columns = columns(Long.MIN_VALUE, Long.MAX_VALUE);
    Box bounds = span(0, 1);
    var beside = new Box(new Position(5, 0, 4), new Position(5, Long.MAX_VALUE, 4));
    expectFill(false, columns, bounds, Long.MIN_VALUE, Map.of(0L, STONE), 1, 0);
    expectFill(true, columns, bounds, Long.MAX_VALUE, Map.of());
    expectFill(true, columns, beside, 0, Map.of());

    var terminal = new Form.Terminal(at(0), Side.DOWN);
    Lowered lowered = lower(bounds, 0, columns, terminal);
    assertEquals(
        Set.of(Cause.TERMINAL_INWARD),
        assertInstanceOf(Lowered.Unresolved.class, lowered).causes());
  }

  private static void lowestCell() {
    long bottom = Long.MIN_VALUE;
    Box bounds = span(bottom, bottom + 1);
    Form.Columns columns = columns(bottom, bottom + 1);

    expectFill(true, columns, bounds, bottom, Map.of(bottom, AIR), bottom + 1, bottom);
    expectFill(false, columns, bounds, bottom, Map.of(bottom, STONE), bottom + 1, bottom);

    var terminal = new Form.Terminal(at(bottom), Side.DOWN);
    var lowered =
        assertInstanceOf(Lowered.Composed.class, lower(bounds, bottom, columns, terminal));
    assertEquals(Set.of(at(bottom), at(bottom + 1)), lowered.cells().keySet());
    assertTrue(lowered.seams().isEmpty());
    assertTrue(lowered.seamOutside());
  }

  // Keep a loop that skips clipping or wraps at the last cell out of the test worker.
  private static void runIsolated(String scenario) throws IOException, InterruptedException {
    Process process =
        new ProcessBuilder(
                Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-Xmx64m",
                "-cp",
                System.getProperty("java.class.path"),
                FormedCellsTest.class.getName(),
                scenario)
            .inheritIO()
            .start();
    try {
      assertTrue(process.waitFor(10, TimeUnit.SECONDS), "Column scan exceeded 10 seconds");
      assertEquals(0, process.exitValue());
    } finally {
      if (process.isAlive()) {
        assertTrue(process.destroyForcibly().waitFor(5, TimeUnit.SECONDS));
      }
    }
  }

  /// Runs the selected extreme case in a process the test can stop.
  public static void main(String[] arguments) {
    switch (arguments[0]) {
      case "full-height" -> fullHeight();
      case "lowest-cell" -> lowestCell();
      default -> throw new IllegalArgumentException(arguments[0]);
    }
  }

  private static void expectFill(
      boolean filled,
      Form.Columns columns,
      Box bounds,
      long y,
      Map<Long, String> stored,
      long... visits) {
    var expected = Arrays.stream(visits).mapToObj(FormedCellsTest::at).iterator();
    assertEquals(
        filled,
        FormedCells.filled(
            columns,
            at(y),
            bounds,
            read -> {
              assertTrue(expected.hasNext(), () -> "Unexpected stored read at " + read);
              assertEquals(expected.next(), read);
              return Optional.ofNullable(stored.get(read.y()));
            }));
    assertFalse(expected.hasNext(), "The scan skipped an expected stored read");
  }

  private static Lowered lower(
      Box bounds, long minY, Form.Columns columns, Form.Terminal terminal) {
    var element =
        new Site.Extension(
            "deck",
            new Place.Position("deck.ae", 1, 1),
            "fixture.deck",
            "deck",
            Map.of(),
            Map.of());
    var registration =
        new Registration(
            "deck",
            "fixture.deck",
            List.of(),
            List.of(),
            List.of(),
            new Lowers.Forms(e -> List.of(columns, terminal)),
            new TreeMap<>(Map.of(BODY.name().text(), BODY)));
    var site =
        new Site("minecraft:overworld", bounds, List.of(), List.of(element), List.of(), List.of());
    var snapshot =
        new StoredSnapshot(
            site.dimension(),
            0,
            minY,
            16,
            new Snapshot.Area(0, 0, 1, 1),
            List.of(PlanData.air(0, 0, 16)));

    return TestLowering.lower(site, List.of(registration), snapshot, PlanData.registry())
        .getFirst();
  }

  private static Form.Columns columns(long bottom, long top, String... passes) {
    return new Form.Columns(span(bottom, top), PART, List.of(passes));
  }

  private static Box span(long bottom, long top) {
    return new Box(at(bottom), at(top));
  }

  private static Position at(long y) {
    return new Position(4, y, 4);
  }
}
