package org.assemblyengine.cli;

import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.lang.management.MemoryPoolMXBean;
import java.lang.management.MemoryType;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.TimeUnit;

/// One timed operation of a scaling test in a JVM of its own, so that the heap it reaches and the
/// classes it loads are its own and not left from the world's generation or from the run before.
final class ScalingProbe {
  private static final String MARK = "measured ";
  private static final int MINUTES = 30;

  /// The operation timed, with the heap limit the `ae` launcher gives it.
  enum Operation {
    PLAN("-Xmx6g"),
    SOLVE(null),
    SOLVE_AND_ACCEPT(null);

    private final String heap;

    Operation(String heap) {
      this.heap = heap;
    }
  }

  /// What one run took, or why it gave no result.
  record Sample(long millis, long peakBytes, Optional<String> failure) {}

  private ScalingProbe() {}

  static Sample run(Operation operation, ScalingWorld.Site site, Path log)
      throws IOException, InterruptedException {
    var command = new ArrayList<String>();
    command.add(ProcessHandle.current().info().command().orElseThrow());
    if (operation.heap != null) command.add(operation.heap);
    command.add("--enable-native-access=ALL-UNNAMED");
    command.addAll(List.of("-cp", System.getProperty("java.class.path")));
    command.add(ScalingProbe.class.getName());
    command.addAll(List.of(operation.name(), site.root().toString()));
    command.addAll(List.of(site.snapshot(), site.registry()));

    var process =
        new ProcessBuilder(command).redirectErrorStream(true).redirectOutput(log.toFile()).start();
    if (!process.waitFor(MINUTES, TimeUnit.MINUTES)) {
      process.destroyForcibly().waitFor();
      return failed("no result within " + MINUTES + " minutes");
    }
    for (String line : Files.readAllLines(log)) {
      if (process.exitValue() == 0 && line.startsWith(MARK)) {
        String[] numbers = line.substring(MARK.length()).split(" ", -1);
        return new Sample(Long.parseLong(numbers[0]), Long.parseLong(numbers[1]), Optional.empty());
      }
    }
    return failed(reason(Files.readString(log), process.exitValue()));
  }

  private static String reason(String printed, int status) {
    if (printed.contains("OutOfMemoryError")) return "ran out of memory";
    return "exit " + status + ": " + printed.substring(0, Math.min(printed.length(), 600));
  }

  private static Sample failed(String reason) {
    return new Sample(0, 0, Optional.of(reason));
  }

  public static void main(String[] arguments) throws IOException {
    var operation = Operation.valueOf(arguments[0]);
    var site = new ScalingWorld.Site(Path.of(arguments[1]), arguments[2], arguments[3]);
    long start = System.nanoTime();
    switch (operation) {
      case PLAN -> ScalingRun.plan(site);
      case SOLVE -> ScalingRun.solve(site);
      case SOLVE_AND_ACCEPT -> ScalingRun.accept(site, ScalingRun.solve(site));
    }
    long millis = (System.nanoTime() - start) / 1_000_000;
    long peak =
        ManagementFactory.getMemoryPoolMXBeans().stream()
            .filter(pool -> pool.getType() == MemoryType.HEAP)
            .map(MemoryPoolMXBean::getPeakUsage)
            .mapToLong(usage -> usage.getUsed())
            .sum();
    System.out.println(MARK + millis + " " + peak);
  }
}
