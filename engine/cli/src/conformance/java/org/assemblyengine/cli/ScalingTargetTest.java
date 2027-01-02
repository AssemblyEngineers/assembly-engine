package org.assemblyengine.cli;

import static org.assemblyengine.cli.ScalingWork.Work.ANSWERS_CHECKED;
import static org.assemblyengine.cli.ScalingWork.Work.BLOCKS_EMITTED;
import static org.assemblyengine.cli.ScalingWork.Work.BLOCKS_READ;
import static org.assemblyengine.cli.ScalingWork.Work.CHUNKS_LOADED;
import static org.assemblyengine.cli.ScalingWork.Work.NODES_LOWERED;
import static org.assemblyengine.cli.ScalingWork.Work.RECEIPT_READS;
import static org.assemblyengine.cli.ScalingWork.Work.SORTED_MERGES;
import static org.assemblyengine.cli.ScalingWork.Work.SORTED_STEPS;
import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.ToLongFunction;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// The scaling tests at their target sizes, timed, and the work counts that do not yet meet their
/// bounds. They run only with `-PscalingTarget`, on a machine with nothing else to do, and a test
/// fails when its bound is not met. The bounds that cannot be measured yet have no test here: a
/// world with two assemblies cannot be planned, polling for changes does not exist, and Studio
/// cannot open a world of many assemblies.
///
/// A count belongs in [ScalingConformanceTest] once the product meets its bound.
class ScalingTargetTest {
  private static final int RUNS = Integer.getInteger("assembly.scalingRuns", 3);

  @TempDir Path directory;

  @Test
  void planOneBlockBySnapshot() throws Exception {
    compare(
        new Row("plan one block, by snapshot", ScalingProbe.Operation.PLAN, 1.2, 1.2),
        new Size("1,024 chunks", write("small", new ScalingWorld(1_024, 0, 0, 0))),
        new Size("390,000 chunks", write("large", new ScalingWorld(390_000, 0, 0, 0))));
  }

  @Test
  void planOneBlockByHistory() throws Exception {
    compare(
        new Row("plan one block, by history", ScalingProbe.Operation.PLAN, 1.2, 0),
        new Size("nothing built", write("small", new ScalingWorld(64, 0, 0, 0))),
        new Size("10,000,000 built", write("large", new ScalingWorld(64, 0, 10_000_000, 0))));
  }

  @Test
  void moveOneElement() throws Exception {
    compare(
        new Row("move one element", ScalingProbe.Operation.SOLVE_AND_ACCEPT, 1.2, 0),
        new Size("60 elements", moved("small", 60)),
        new Size("200 elements", moved("large", 200)));
  }

  @Test
  void firstBuildOfAGrid() throws Exception {
    compare(
        new Row("first build of a grid", ScalingProbe.Operation.SOLVE_AND_ACCEPT, 2.2, 0),
        new Size("100 elements", write("small", new ScalingWorld(256, 100, 0, 0))),
        new Size("200 elements", write("large", new ScalingWorld(256, 200, 0, 0))));
  }

  /// The made-up solver answers at once, so this row times the engine's work on one large solved
  /// element and says nothing about the time of a real solver.
  @Test
  void solveOneHillside() throws Exception {
    compare(
        new Row("solve one hillside", ScalingProbe.Operation.SOLVE, 2.1, 0),
        new Size("256 per side", write("small", new ScalingWorld(1_024, 0, 0, 256))),
        new Size("352 per side", write("large", new ScalingWorld(1_024, 0, 0, 352))));
  }

  @Test
  void aMoveTakesTheSameWorkInALargerGrid() throws IOException {
    var small = ScalingGrid.counted(directory, 20);
    var large = ScalingGrid.counted(directory, 40);

    assertGrows(
        1.2,
        small.move(),
        large.move(),
        "solving and accepting a move",
        ANSWERS_CHECKED,
        BLOCKS_READ,
        BLOCKS_EMITTED,
        SORTED_MERGES,
        SORTED_STEPS,
        NODES_LOWERED);
  }

  @Test
  void aFirstBuildTakesWorkInProportionToItsGrid() throws IOException {
    var small = ScalingGrid.counted(directory, 20);
    var large = ScalingGrid.counted(directory, 40);

    assertGrows(
        2.2,
        small.firstBuild(),
        large.firstBuild(),
        "a first build",
        ANSWERS_CHECKED,
        BLOCKS_READ,
        BLOCKS_EMITTED,
        SORTED_MERGES,
        SORTED_STEPS,
        NODES_LOWERED);
  }

  /// The small world has some history too, because a count of nothing has no multiple.
  @Test
  void planningReadsNoMoreHistoryWhereMoreIsBuilt() throws IOException {
    var small = write("small", new ScalingWorld(64, 0, 100_000, 0));
    var large = write("large", new ScalingWorld(64, 0, 1_000_000, 0));

    assertGrows(
        1.2,
        ScalingWork.count(() -> ScalingRun.plan(small)),
        ScalingWork.count(() -> ScalingRun.plan(large)),
        "planning one block",
        RECEIPT_READS,
        SORTED_STEPS);
  }

  @Test
  void planningLoadsNoMoreChunksInALargerWorld() throws IOException {
    var small = write("small", new ScalingWorld(64, 0, 0, 0));
    var large = write("large", new ScalingWorld(1_024, 0, 0, 0));

    assertGrows(
        1.2,
        ScalingWork.count(() -> ScalingRun.plan(small)),
        ScalingWork.count(() -> ScalingRun.plan(large)),
        "planning one block",
        CHUNKS_LOADED,
        SORTED_STEPS);
  }

  /// A row of the timed tests, with the most the larger case may take as a multiple of the smaller
  /// one. A memory bound of zero is none.
  private record Row(String name, ScalingProbe.Operation operation, double time, double memory) {}

  /// One of the two sizes of a row and the world written for it.
  private record Size(String label, ScalingWorld.Site site) {}

  private ScalingWorld.Site write(String name, ScalingWorld world) throws IOException {
    long start = System.nanoTime();
    var site = world.write(directory.resolve(name));
    report("generated " + world + " in " + (System.nanoTime() - start) / 1_000_000 + " ms");
    return site;
  }

  /// A built grid with one node moved, ready to solve again.
  private ScalingWorld.Site moved(String name, int elements) throws IOException {
    var site = write(name, new ScalingWorld(256, elements, 0, 0));
    ScalingRun.accept(site, ScalingRun.solve(site));
    ScalingRun.move(site, elements);
    return site;
  }

  private void compare(Row row, Size small, Size large) throws Exception {
    List<ScalingProbe.Sample> before = measure(row, small);
    List<ScalingProbe.Sample> after = measure(row, large);
    assertTrue(
        before.stream().allMatch(sample -> sample.failure().isEmpty()),
        () -> row.name() + ": " + small.label() + " gave no result");
    assertTrue(
        after.stream().allMatch(sample -> sample.failure().isEmpty()),
        () -> row.name() + ": not met, " + large.label() + " gave no result");

    assertAll(
        () -> bound(row.name(), "time", row.time(), before, after, ScalingProbe.Sample::millis),
        () -> {
          if (row.memory() > 0) {
            bound(
                row.name(), "memory", row.memory(), before, after, ScalingProbe.Sample::peakBytes);
          }
        });
  }

  private static void bound(
      String row,
      String measure,
      double most,
      List<ScalingProbe.Sample> small,
      List<ScalingProbe.Sample> large,
      ToLongFunction<ScalingProbe.Sample> value) {
    double ratio = (double) median(large, value) / median(small, value);
    String verdict =
        String.format(
            Locale.ROOT,
            "%s: %s %.2fx, bound %.1fx, %s",
            row,
            measure,
            ratio,
            most,
            ratio <= most ? "met" : "not met");
    report(verdict);
    assertTrue(ratio <= most, verdict);
  }

  private static long median(
      List<ScalingProbe.Sample> samples, ToLongFunction<ScalingProbe.Sample> value) {
    long[] sorted = samples.stream().mapToLong(value).sorted().toArray();
    return sorted[sorted.length / 2];
  }

  /// Runs the operation of the row on one size several times. A run that solves changes the site,
  /// so each starts from a copy of it. A size that gives no result is not run again.
  private List<ScalingProbe.Sample> measure(Row row, Size size)
      throws IOException, InterruptedException {
    var samples = new ArrayList<ScalingProbe.Sample>();
    for (int run = 0; run < RUNS; run++) {
      var site = size.site();
      if (row.operation() != ScalingProbe.Operation.PLAN) {
        Path copy = directory.resolve(site.root().getFileName() + "-" + run);
        CaseFiles.copy(site.root(), copy);
        site = new ScalingWorld.Site(copy, site.snapshot(), site.registry());
      }
      var sample = ScalingProbe.run(row.operation(), site, directory.resolve("probe.log"));
      samples.add(sample);
      String result =
          sample
              .failure()
              .orElseGet(
                  () -> sample.millis() + " ms, " + sample.peakBytes() / (1 << 20) + " MiB heap");
      report(row.name() + " | " + size.label() + " | run " + (run + 1) + " | " + result);
      if (sample.failure().isPresent()) break;
    }
    return samples;
  }

  private static void report(String line) {
    System.out.println("scaling | " + line);
  }

  private static void assertGrows(
      double factor,
      Map<ScalingWork.Work, Long> small,
      Map<ScalingWork.Work, Long> large,
      String operation,
      ScalingWork.Work... counted) {
    for (ScalingWork.Work work : counted) {
      report(operation + " | " + work + " | " + small.get(work) + " then " + large.get(work));
    }
    assertAll(
        Stream.of(counted)
            .map(work ->
                () -> ScalingWork.assertGrowsAtMost(factor, work, small, large, operation)));
  }
}
