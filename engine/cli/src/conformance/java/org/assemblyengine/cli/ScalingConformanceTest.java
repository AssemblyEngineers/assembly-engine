package org.assemblyengine.cli;

import static org.assemblyengine.cli.ScalingWork.Work.ANSWERS_CHECKED;
import static org.assemblyengine.cli.ScalingWork.Work.BLOCKS_EMITTED;
import static org.assemblyengine.cli.ScalingWork.Work.BLOCKS_READ;
import static org.assemblyengine.cli.ScalingWork.Work.COMPILES;
import static org.assemblyengine.cli.ScalingWork.Work.NODES_LOWERED;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Growth that functional tests cannot see, because the result stays right while the work for it
/// multiplies. Each case runs one operation on two small synthetic worlds and compares the work
/// counted, never the time, against the bound the larger one has to meet. The counts that the
/// product does not yet hold to their bounds are in [ScalingTargetTest], which runs outside CI.
class ScalingConformanceTest {
  @TempDir Path directory;

  @Test
  void planningOneBlockReadsNoMoreInALargerWorld() throws IOException {
    assertPlanGrowsAtMost(new ScalingWorld(64, 0, 0, 0), new ScalingWorld(1024, 0, 0, 0));
  }

  @Test
  void planningOneBlockReadsNoMoreWhereMoreIsBuilt() throws IOException {
    assertPlanGrowsAtMost(new ScalingWorld(64, 0, 0, 0), new ScalingWorld(64, 0, 100_000, 0));
  }

  @Test
  void aGridTwiceAsLargeTakesAtMostTwiceTheWork() throws IOException {
    var small = ScalingGrid.counted(directory, 20);
    var large = ScalingGrid.counted(directory, 40);

    assertGrows(2.2, small.firstBuild(), large.firstBuild(), "a first build", COMPILES);
    assertGrows(1.2, small.plan(), large.plan(), "planning a built grid", COMPILES);
    assertGrows(
        2.2,
        small.plan(),
        large.plan(),
        "planning a built grid",
        ANSWERS_CHECKED,
        BLOCKS_READ,
        BLOCKS_EMITTED,
        NODES_LOWERED);
    assertEquals(3, small.solvedAfterMove(), "elements a move leaves to solve");
    assertEquals(3, large.solvedAfterMove(), "elements a move leaves to solve");
    assertGrows(1.2, small.move(), large.move(), "solving and accepting a move", COMPILES);
  }

  @Test
  void aHillsideTakesNoMoreWorkThanItsArea() throws IOException {
    var small = firstBuild(new ScalingWorld(256, 0, 0, 32), "small");
    var large = firstBuild(new ScalingWorld(256, 0, 0, 44), "large");

    assertGrows(
        2.1,
        small,
        large,
        "the first build of a hillside",
        COMPILES,
        ANSWERS_CHECKED,
        BLOCKS_READ,
        BLOCKS_EMITTED);
  }

  private Map<ScalingWork.Work, Long> firstBuild(ScalingWorld world, String name)
      throws IOException {
    var site = world.write(directory.resolve(name));
    return ScalingWork.count(() -> ScalingRun.accept(site, ScalingRun.solve(site)));
  }

  private void assertPlanGrowsAtMost(ScalingWorld small, ScalingWorld large) throws IOException {
    var smallSite = small.write(directory.resolve("small"));
    var largeSite = large.write(directory.resolve("large"));
    assertGrows(
        1.2,
        ScalingWork.count(() -> ScalingRun.plan(smallSite)),
        ScalingWork.count(() -> ScalingRun.plan(largeSite)),
        "planning one block",
        COMPILES,
        BLOCKS_READ,
        BLOCKS_EMITTED);
  }

  private static void assertGrows(
      double factor,
      Map<ScalingWork.Work, Long> small,
      Map<ScalingWork.Work, Long> large,
      String operation,
      ScalingWork.Work... counted) {
    for (ScalingWork.Work work : counted) {
      ScalingWork.assertGrowsAtMost(factor, work, small, large, operation);
    }
  }
}
