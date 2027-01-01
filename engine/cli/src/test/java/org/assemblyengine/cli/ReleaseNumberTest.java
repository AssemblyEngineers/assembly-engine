package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/// Pins the one form of a release number and the order of releases.
class ReleaseNumberTest {
  @Test
  void aNumberIsPrintedAsItWasWritten() {
    for (String text : List.of("0.7.0", "10.20.30", "999999.0.1")) {
      assertEquals(text, number(text).toString());
    }
  }

  @Test
  void anyOtherTextIsNoNumber() {
    for (String text :
        List.of(
            "",
            "1",
            "1.2",
            "1.2.3.4",
            "v1.2.3",
            "01.2.3",
            "1.2.3-rc1",
            "1.2.1000000",
            "1.2.3\n",
            " 1.2.3",
            "1..3",
            "-1.2.3",
            "1.2.\u0663")) {
      assertEquals(Optional.empty(), ReleaseNumber.parse(text), text);
    }
  }

  @Test
  void releasesAreComparedNumberByNumber() {
    assertTrue(number("0.10.0").newerThan(number("0.9.9")));
    assertTrue(number("1.0.0").newerThan(number("0.99.99")));
    assertTrue(number("0.6.2").newerThan(number("0.6.1")));
    assertFalse(number("0.6.1").newerThan(number("0.6.1")));
    assertFalse(number("0.6.1").newerThan(number("0.7.0")));
  }

  private static ReleaseNumber number(String text) {
    return ReleaseNumber.parse(text).orElseThrow();
  }
}
