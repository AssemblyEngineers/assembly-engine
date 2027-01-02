package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import jdk.jfr.Recording;
import jdk.jfr.consumer.RecordedEvent;
import jdk.jfr.consumer.RecordedMethod;
import jdk.jfr.consumer.RecordingFile;

/// Counts how often the product does each kind of work while an action runs, through the flight
/// recorder's method timing, so that the product needs no hook of its own. Only this JVM is
/// counted, which leaves out the solver process; everything counted here happens in the engine.
///
/// A count is of method calls, so it does not depend on the speed of the machine. It does depend on
/// the names below. The recorder reports every method of a loaded class, with zero calls too, so a
/// work whose method it did not report has no count, and a test fails instead of reading the
/// silence as no work. That also holds for a method whose class the action never loads.
///
/// The counts of `TreeMap` cover every thread of this JVM, and `successor` is internal to the JDK.
/// A JDK that renames it fails the tests, but one that keeps it and walks its maps another way
/// would weaken them silently.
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
    /// Blocks the resolved elements set or clear, one for each block however large the box that
    /// claims it.
    BLOCKS_EMITTED("org.assemblyengine.engine.plan.lower.Resolver::set"),
    /// Merges into sorted maps. The forms claim their blocks this way, so there is one for each
    /// block of a box, and one more each time a block is claimed again.
    SORTED_MERGES("java.util.TreeMap::merge"),
    /// Steps from one entry of a sorted map to the next. The cells of an element are held in sorted
    /// maps, so each walk or copy of them takes a step for each cell, and a copy built in order
    /// calls nothing of the product that could be counted instead. The count varies a little, with
    /// the first use of a class in this JVM and with snapshots decoded again after a collection, so
    /// its bounds need room.
    SORTED_STEPS("java.util.TreeMap::successor"),
    /// Comparisons of two cells of a physical check for equality. A hash map whose hash codes are
    /// well spread makes one only for a key it finds.
    CELL_COMPARISONS("org.assemblyengine.engine.solve.CapturedSolverInputs$Cell::equals"),
    /// Reads of stored receipts, two calls for each receipt read from its directory.
    RECEIPT_READS("org.assemblyengine.engine.receipt.ReceiptStore::readOne"),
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
      // A decoded snapshot is kept by a weak reference, so whether one from an earlier action is
      // still there depends on the collector. Collecting first starts every action without it, but
      // does not govern what happens between two commands of one action.
      System.gc();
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
      var unreported = new HashSet<String>(List.of(work.methods.split(";")));
      var counted = Set.copyOf(unreported);
      for (var call : calls.entrySet()) {
        String name = call.getKey().substring(0, call.getKey().indexOf(' '));
        if (!counted.contains(name)) continue;
        unreported.remove(name);
        total += call.getValue();
      }
      if (unreported.isEmpty()) counts.put(work, total);
    }
    return counts;
  }

  /// Holds the count of the larger case to a multiple of the smaller one's, which must be above
  /// zero for the multiple to mean anything.
  static void assertGrowsAtMost(
      double factor, Work work, Map<Work, Long> small, Map<Work, Long> large, String operation) {
    long before = counted(small, work, operation);
    long after = counted(large, work, operation);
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

  /// Holds a count to a limit of its own, for work that a sound operation barely does at all, where
  /// there is no smaller count to multiply.
  static void assertAtMost(long most, Work work, Map<Work, Long> counts, String operation) {
    long count = counted(counts, work, operation);
    assertTrue(
        count <= most, () -> operation + " took " + count + " " + work + ", at most " + most);
  }

  private static long counted(Map<Work, Long> counts, Work work, String operation) {
    Long count = counts.get(work);
    assertNotNull(count, () -> operation + " found no method to count for " + work);
    return count;
  }
}
