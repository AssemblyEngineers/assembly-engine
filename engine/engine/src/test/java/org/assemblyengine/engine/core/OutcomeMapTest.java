package org.assemblyengine.engine.core;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import org.junit.jupiter.api.Test;

/// Pins how a done outcome changes its value and how a refusal is passed on as another type.
class OutcomeMapTest {
  private static final Finding FINDING =
      new Finding.Plain(Code.COMMAND_LINE, Cause.MISSING_COMMAND, Place.NONE);

  @Test
  void mapChangesWhatADoneOutcomeGave() {
    Outcome<Integer> mapped = new Outcome.Done<String>("abc").map(String::length);

    assertEquals(new Outcome.Done<>(3), mapped);
  }

  @Test
  void mapKeepsARefusalAndNeverCallsTheFunction() {
    Outcome<String> refused = new Outcome.Refused<>(List.of(FINDING));

    var mapped =
        refused.map(_ -> {
          throw new AssertionError("a refusal has nothing to map");
        });

    assertEquals(new Outcome.Refused<Integer>(List.of(FINDING)), mapped);
  }

  @Test
  void refusedAsKeepsEveryFindingInOrder() {
    var other = new Finding.Plain(Code.COMMAND_LINE, Cause.UNKNOWN_COMMAND, Place.NONE);
    var refused = new Outcome.Refused<String>(List.of(FINDING, other));

    Outcome.Refused<Integer> again = refused.refusedAs();

    assertEquals(List.of(FINDING, other), again.findings());
  }
}
