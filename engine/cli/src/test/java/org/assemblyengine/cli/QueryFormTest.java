package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.Optional;
import org.assemblyengine.engine.command.BoxQuery.Corner;
import org.assemblyengine.engine.command.DigestPrefix;
import org.junit.jupiter.api.Test;

/// Pins the two values `ae query` reads that no other command does: a corner of cells, and a
/// selector that keeps the text it was written as.
class QueryFormTest {
  private final Form.CellCorner corner = new Form.CellCorner();

  @Test
  void aCornerIsThreeWholeNumbersJoinedByCommas() {
    assertEquals(Optional.of(new Corner(1, -2, 3)), corner.read("1,-2,3"));
    assertEquals(Optional.of(new Corner(0, 0, 0)), corner.read("0,0,0"));
    assertEquals(Optional.of(new Corner(0, 0, 7)), corner.read("-0,00,007"));
  }

  @Test
  void aCoordinateMayHaveAnyCountOfDigitsWhileItsValueIsInRange() {
    assertEquals(
        Optional.of(new Corner(5, Integer.MIN_VALUE, 0)),
        corner.read("00000000005,-00000000002147483648,0"));
    assertEquals(
        Optional.of(new Corner(Integer.MAX_VALUE, 0, 0)),
        corner.read("0000000000000000002147483647,0,0"));
  }

  @Test
  void aCornerWithAnythingElseBetweenOrAroundTheNumbersIsRefused() {
    for (String text :
        List.of(
            "", "1,2", "1,2,3,4", "1, 2,3", " 1,2,3", "1,2,3 ", "+1,2,3", "1,+2,3", "1.0,2,3",
            "1,,3", "--1,2,3", "a,b,c", "1;2;3")) {
      assertEquals(Optional.empty(), corner.read(text), text);
    }
  }

  @Test
  void aCoordinateIsAtLeastTheLowestIntAndAtMostTheHighest() {
    assertEquals(
        Optional.of(new Corner(Integer.MIN_VALUE, Integer.MAX_VALUE, 0)),
        corner.read("-2147483648,2147483647,0"));
    assertEquals(Optional.empty(), corner.read("2147483648,0,0"));
    assertEquals(Optional.empty(), corner.read("0,-2147483649,0"));
    assertEquals(Optional.empty(), corner.read("0,0,99999999999999999999999999"));
    assertEquals(Optional.empty(), corner.read("0,0,-99999999999999999999999999"));
  }

  @Test
  void aSelectorKeepsTheTextItWasWrittenAs() {
    var written = new Form.WrittenDigest().read("sha256:a04f");

    assertEquals(Optional.of(new Form.Written("sha256:a04f", new DigestPrefix("a04f"))), written);
    assertEquals(
        Optional.of(new Form.Written("a04f", new DigestPrefix("a04f"))),
        new Form.WrittenDigest().read("a04f"));
  }

  @Test
  void aSelectorThatIsNotLowercaseHexadecimalIsRefused() {
    var form = new Form.WrittenDigest();

    assertEquals(Optional.empty(), form.read(""));
    assertEquals(Optional.empty(), form.read("A04F"));
    assertEquals(Optional.empty(), form.read("sha256:"));
    assertEquals(Optional.empty(), form.read("a".repeat(65)));
  }
}
