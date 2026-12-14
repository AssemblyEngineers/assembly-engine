package org.assemblyengine.engine.reader;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.assemblyengine.engine.core.Cause;
import org.junit.jupiter.api.Test;

/// Pins how an accepted reading changes its value and how a refusal is passed on as another type.
class ReadingMapTest {
  private static final Refusal REFUSAL = new Refusal(Cause.UNKNOWN, "bad");

  @Test
  void mapChangesTheAcceptedValue() {
    Reading<Integer> mapped = new Reading.Accepted<>("abc").map(String::length);

    assertEquals(new Reading.Accepted<>(3), mapped);
  }

  @Test
  void mapKeepsARefusalAndNeverCallsTheFunction() {
    Reading<String> refused = new Reading.Refused<>(REFUSAL);

    var mapped =
        refused.map(_ -> {
          throw new AssertionError("a refusal has nothing to map");
        });

    assertEquals(new Reading.Refused<Integer>(REFUSAL), mapped);
  }

  @Test
  void refusedAsKeepsTheRefusal() {
    Reading.Refused<Integer> again = new Reading.Refused<String>(REFUSAL).refusedAs();

    assertEquals(REFUSAL, again.refusal());
  }
}
