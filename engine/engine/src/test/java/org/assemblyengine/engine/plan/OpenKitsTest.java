package org.assemblyengine.engine.plan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

/// Checks how the findings of an open kit are set beside those of its compile.
class OpenKitsTest {
  @Test
  void theFindingsOfAnOpenKitAreLookedUpAndNotSearchedFor() {
    var compared = new AtomicInteger();
    List<Counted> held =
        IntStream.range(0, 10_000).mapToObj(id -> new Counted(id, compared)).toList();
    List<Counted> found =
        IntStream.range(0, 20_000).mapToObj(id -> new Counted(19_999 - id, compared)).toList();

    List<Counted> unheld = OpenKits.unheld(held, found);

    assertEquals(found.subList(0, 10_000), unheld);
    // Searching the held ones for each found one would compare tens of millions of pairs.
    assertTrue(compared.get() < 200_000, () -> compared.get() + " comparisons");
  }

  /// An item that counts how often it is compared.
  private static final class Counted {
    private final int id;
    private final AtomicInteger compared;

    Counted(int id, AtomicInteger compared) {
      this.id = id;
      this.compared = compared;
    }

    @Override
    public boolean equals(Object other) {
      compared.incrementAndGet();
      return other instanceof Counted counted && counted.id == id;
    }

    @Override
    public int hashCode() {
      return id;
    }
  }
}
