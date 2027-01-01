package org.assemblyengine.engine.distribution;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Optional;
import org.assemblyengine.engine.registry.ComponentVersion;
import org.junit.jupiter.api.Test;

/// Pins how a version is read and ordered: three decimal numbers of at most nine digits without a
/// leading zero, compared as numbers with the major number first.
class ComponentVersionTest {
  @Test
  void aVersionIsThreeNumbersWrittenInDecimal() {
    assertEquals(Optional.of(new ComponentVersion(1, 10, 0)), ComponentVersion.parse("1.10.0"));
    assertEquals(Optional.of(new ComponentVersion(0, 0, 0)), ComponentVersion.parse("0.0.0"));
    assertEquals(
        Optional.of(new ComponentVersion(999_999_999, 0, 1)),
        ComponentVersion.parse("999999999.0.1"));
  }

  @Test
  void textThatIsNotWrittenAsTheIndexWritesAVersionIsRefused() {
    for (String text :
        List.of(
            "1.0",
            "1.0.0.0",
            "01.0.0",
            "1.00.0",
            "1.0.00",
            "1000000000.0.0",
            "1.0.0-rc",
            "",
            "a.b.c",
            " 1.0.0",
            "1.0.0\n",
            "-1.0.0")) {
      assertTrue(ComponentVersion.parse(text).isEmpty(), text);
    }
  }

  // Compared as text, 1.10.0 sorts before 1.9.0 and 1.10.10 before 1.10.2.
  @Test
  void versionsCompareAsNumbers() {
    assertTrue(new ComponentVersion(1, 10, 0).compareTo(new ComponentVersion(1, 9, 0)) > 0);
    assertTrue(new ComponentVersion(1, 10, 10).compareTo(new ComponentVersion(1, 10, 2)) > 0);
    assertTrue(new ComponentVersion(2, 0, 0).compareTo(new ComponentVersion(1, 99, 99)) > 0);
  }

  // Each number decides only when the ones before it are equal.
  @Test
  void aLowerMajorNumberIsLowerWhateverTheOthersAre() {
    assertTrue(new ComponentVersion(1, 99, 99).compareTo(new ComponentVersion(2, 0, 0)) < 0);
    assertTrue(new ComponentVersion(1, 2, 99).compareTo(new ComponentVersion(1, 3, 0)) < 0);
    assertEquals(0, new ComponentVersion(1, 2, 3).compareTo(new ComponentVersion(1, 2, 3)));
  }
}
