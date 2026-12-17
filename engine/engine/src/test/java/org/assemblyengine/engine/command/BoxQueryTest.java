package org.assemblyengine.engine.command;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigInteger;
import org.assemblyengine.engine.command.BoxQuery.Corner;
import org.junit.jupiter.api.Test;

/// Pins the box of `ae query`: its count of cells is exact past 64 bits, the cap is on that count,
/// and a lowest corner past the highest on any axis is no box.
class BoxQueryTest {
  private static final DigestPrefix SNAPSHOT = DigestPrefix.parse("a04f").orElseThrow();

  @Test
  void aBoxCountsBothCornersOnEveryAxis() {
    assertEquals(BigInteger.ONE, box(new Corner(5, -3, 7), new Corner(5, -3, 7)).cells());
    assertEquals(
        BigInteger.valueOf(2 * 3 * 4), box(new Corner(0, 0, 0), new Corner(1, 2, 3)).cells());
  }

  @Test
  void theCountOfAWholeRangeBoxDoesNotWrap() {
    var whole =
        box(
            new Corner(Integer.MIN_VALUE, Integer.MIN_VALUE, Integer.MIN_VALUE),
            new Corner(Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MAX_VALUE));

    assertEquals(BigInteger.TWO.pow(96), whole.cells());
    assertTrue(whole.tooLarge());
  }

  @Test
  void theCapIsInclusive() {
    assertFalse(box(new Corner(0, 0, 0), new Corner(63, 63, 63)).tooLarge());
    assertTrue(box(new Corner(0, 0, 0), new Corner(64, 63, 63)).tooLarge());
    assertTrue(box(new Corner(0, 0, 0), new Corner(63, 64, 63)).tooLarge());
    assertTrue(box(new Corner(0, 0, 0), new Corner(63, 63, 64)).tooLarge());
  }

  @Test
  void aLowestCornerPastTheHighestOnAnyAxisIsNoBox() {
    assertThrows(
        IllegalArgumentException.class, () -> box(new Corner(1, 0, 0), new Corner(0, 0, 0)));
    assertThrows(
        IllegalArgumentException.class, () -> box(new Corner(0, 1, 0), new Corner(0, 0, 0)));
    assertThrows(
        IllegalArgumentException.class, () -> box(new Corner(0, 0, 1), new Corner(0, 0, 0)));
  }

  @Test
  void aBoxIsNamedByItsCornersJoinedByTwoDots() {
    assertEquals("-1,2,3..4,5,6", box(new Corner(-1, 2, 3), new Corner(4, 5, 6)).name());
  }

  private static BoxQuery box(Corner min, Corner max) {
    return new BoxQuery(SNAPSHOT, min, max);
  }
}
