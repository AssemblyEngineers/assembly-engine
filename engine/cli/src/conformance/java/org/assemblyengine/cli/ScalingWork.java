package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import jdk.jfr.Recording;
import jdk.jfr.consumer.RecordedEvent;
import jdk.jfr.consumer.RecordedMethod;
import jdk.jfr.consumer.RecordingFile;

/// Counts how often the product does each kind of work while an action runs, through the flight
/// recorder's method timing, so that the product needs no hook of its own. Only this JVM is
/// counted, which leaves out the solver process; everything counted here happens in the engine.
///
/// A count is of method calls, so it does not depend on the machine. It does depend on the names
/// below, which is why a test checks that each count it compares is above zero.
final class ScalingWork {
  /// The work counted and the methods whose calls measure it.
  enum Work {
    /// Compiles of a whole design, which every path reaches through one method.
    COMPILES("org.assemblyengine.engine.plan.Planner::compileInspected"),
    /// Saved answers of a solver checked again against the world.
    ANSWERS_CHECKED("org.assemblyengine.engine.plan.SolvedContext::matches"),
    /// Blocks, or columns of them, read from the stored snapshot.
    BLOCKS_READ(
        "org.assemblyengine.world.snapshot.SnapshotView::content",
        "org.assemblyengine.world.snapshot.SnapshotView::matchesColumnToFloor"),
    /// Chunks of the stored snapshot indexed for reading.
    CHUNKS_LOADED("org.assemblyengine.world.snapshot.SnapshotView$RunIndex::add"),
    /// Blocks the lowered forms claim.
    BLOCKS_EMITTED("org.assemblyengine.engine.plan.lower.FormResolver$Contribution::<init>"),
    /// Nodes of the grid lowered.
    NODES_LOWERED("test.lattice.engine.Entry$Node::lower");

    /// The methods, separated as the recorder's filter separates them.
    private final String methods;

    Work(String... methods) {
      this.methods = String.join(";", methods);
    }
  }

  /// An action whose work is counted.
  @FunctionalInterface
  interface Action {
    void run() throws IOException;
  }

  private ScalingWork() {}

  static Map<Work, Long> count(Action action) throws IOException {
    Path file = Files.createTempFile("work", ".jfr");
    try (var recording = new Recording()) {
      var methods = new ArrayList<String>();
      for (Work work : Work.values()) methods.add(work.methods);
      recording.enable("jdk.MethodTiming").with("filter", String.join(";", methods));
      recording.start();
      action.run();
      recording.stop();
      recording.dump(file);
      return tally(RecordingFile.readAllEvents(file));
    } finally {
      Files.delete(file);
    }
  }

  private static Map<Work, Long> tally(List<RecordedEvent> events) {
    // The recorder reports a method more than once, and only the last report holds every call. A
    // component's class is loaded anew by each load of the design, so the id of the class keeps the
    // loads apart.
    var calls = new HashMap<String, Long>();
    for (RecordedEvent event : events) {
      if (!event.getEventType().getName().equals("jdk.MethodTiming")) continue;
      RecordedMethod method = event.getValue("method");
      String name = method.getType().getName() + "::" + method.getName();
      String key = name + " " + method.getDescriptor() + " " + method.getType().getId();
      calls.merge(key, event.getLong("invocations"), Math::max);
    }
    var counts = new EnumMap<Work, Long>(Work.class);
    for (Work work : Work.values()) {
      long total = 0;
      List<String> counted = List.of(work.methods.split(";"));
      for (var call : calls.entrySet()) {
        String name = call.getKey().substring(0, call.getKey().indexOf(' '));
        if (counted.contains(name)) total += call.getValue();
      }
      counts.put(work, total);
    }
    return counts;
  }

  /// Holds the count of the larger case to a multiple of the smaller one's, which must have counted
  /// something, or the names above no longer name the work.
  static void assertGrowsAtMost(
      double factor, Work work, Map<Work, Long> small, Map<Work, Long> large, String operation) {
    long before = small.get(work);
    long after = large.get(work);
    assertTrue(before > 0, () -> operation + " counted no " + work);
    assertTrue(
        after <= factor * before,
        () ->
            operation
                + " grew faster than "
                + factor
                + "x in "
                + work
                + ": "
                + before
                + " then "
                + after);
  }
}
