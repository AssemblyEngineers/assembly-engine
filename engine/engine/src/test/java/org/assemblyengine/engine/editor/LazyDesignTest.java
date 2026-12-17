package org.assemblyengine.engine.editor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.LockSupport;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;

/// Pins that design cells are worked out on the first ask and once, also when several threads ask.
class LazyDesignTest {
  private static DesignCells cells() {
    var run =
        new DesignCells.Owned(
            0, 0, 0, 1, DesignCells.Role.WRITE, "minecraft:stone", Map.of(), "floor", false, false);
    return new DesignCells(List.of(run));
  }

  @Test
  void aSourceThatThrowsIsAskedAgainByTheNextCall() {
    var calls = new AtomicInteger();
    var design =
        new LazyDesign(() -> {
          if (calls.incrementAndGet() == 1) {
            throw new IllegalStateException("not this time");
          }
          return cells();
        });

    assertThrows(IllegalStateException.class, design::get);
    assertFalse(design.isWorkedOut());

    assertEquals(cells(), design.get());
    assertEquals(2, calls.get());
  }

  @Test
  void onceWorkedOutTheMeansOfWorkingTheCellsOutIsLetGo() {
    var held = new ArrayList<WeakReference<Object>>();
    LazyDesign design = holdingSomething(held);

    DesignCells worked = design.get();

    // The collector is asked a few times, since one request is only a hint.
    for (int i = 0; i < 20 && held.getFirst().get() != null; i++) {
      System.gc();
      LockSupport.parkNanos(50_000_000L);
    }
    assertNull(held.getFirst().get());
    assertSame(worked, design.get());
  }

  /// A design whose source holds something that the caller can see only weakly.
  private static LazyDesign holdingSomething(List<WeakReference<Object>> held) {
    var weight = new Object();
    held.add(new WeakReference<>(weight));
    return new LazyDesign(new Heavy(weight));
  }

  /// A source that holds something, as the planner it comes from does.
  private record Heavy(Object weight) implements Supplier<DesignCells> {
    @Override
    public DesignCells get() {
      return cells();
    }
  }

  @Test
  void nothingIsWorkedOutUntilTheFirstAskAndThenTheSameCellsAreKept() {
    var calls = new AtomicInteger();
    var design =
        new LazyDesign(() -> {
          calls.incrementAndGet();
          return cells();
        });

    assertEquals(0, calls.get());
    assertFalse(design.isWorkedOut());
    DesignCells first = design.get();

    assertSame(first, design.get());
    assertEquals(1, calls.get());
    assertTrue(design.isWorkedOut());
  }

  @Test
  void cellsAlreadyWorkedOutAreGivenAsTheyAre() {
    DesignCells known = cells();

    assertTrue(LazyDesign.of(known).isWorkedOut());
    assertSame(known, LazyDesign.of(known).get());
  }

  @Test
  void severalThreadsAskingWorkTheCellsOutOnce() throws Exception {
    var calls = new AtomicInteger();
    // Slow, so that the threads that ask meet in the middle of the first one's work.
    var design =
        new LazyDesign(() -> {
          calls.incrementAndGet();
          LockSupport.parkNanos(200_000_000L);
          return cells();
        });

    ExecutorService threads = Executors.newFixedThreadPool(4);
    try {
      List<Future<DesignCells>> asked =
          List.of(
              threads.submit(design::get),
              threads.submit(design::get),
              threads.submit(design::get),
              threads.submit(design::get));
      for (Future<DesignCells> future : asked) {
        assertSame(design.get(), future.get());
      }
    } finally {
      threads.shutdown();
    }

    assertEquals(1, calls.get());
  }
}
