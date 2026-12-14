package org.assemblyengine.engine.render.asset;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.util.List;
import java.util.OptionalInt;
import org.junit.jupiter.api.Test;

/// Pins the range of the numbers a scene tile works out geometry from, decided from the text: a
/// value from -1,000,000 to 1,000,000 and at most 32 places after the point once the exponent is
/// applied.
class ModelNumbersTest {
  @Test
  void aLongCoefficientIsTrimmedBeforeBoundedConversion() {
    String number = "0." + "0".repeat(100_000) + "3200e100002";

    assertTrue(ModelNumbers.inRange(number));
    assertEquals(0, ModelNumbers.decimal(number).compareTo(BigDecimal.valueOf(32)));
    assertEquals(OptionalInt.of(32), new AssetJson.Num(number).integer());
  }

  @Test
  void exactCornerAndAngleComparisonsKeepTheLastSignificantDigit() {
    for (String value : List.of("32", "32.000", "3.2e1", "320e-1")) {
      assertEquals(0, ModelNumbers.compare(value, "32"), value);
    }
    assertTrue(ModelNumbers.compare("32.000000000000000000000000000000001", "32") > 0);
    assertTrue(ModelNumbers.compare("-16.000000000000000000000000000000001", "-16") < 0);
    assertEquals(0, ModelNumbers.compare("-2.250e+1", "-22.5"));
    assertTrue(ModelNumbers.compare("-22.500000000000000000000000000000001", "-22.5") < 0);
    assertEquals(0, ModelNumbers.compare("-0e-999999999999999999999999", "0"));
  }

  private static void inRange(String... lexemes) {
    for (String lexeme : lexemes) {
      assertTrue(ModelNumbers.inRange(lexeme), lexeme);
    }
  }

  private static void outOfRange(String... lexemes) {
    for (String lexeme : lexemes) {
      assertFalse(ModelNumbers.inRange(lexeme), lexeme);
    }
  }

  @Test
  void aValueAtEachBoundIsInRangeAndOnePastItIsNot() {
    inRange("1000000", "-1000000", "1e6", "1E+6", "1000000.0", "0.1e7", "-0.001e9", "1e+0006");
    inRange("999999.99999999999999999999999999", "9999999e-1", "0", "-0", "16");

    outOfRange("1000001", "-1000001", "1e7", "-1E7", "1000000.1", "1.000001e6", "10000001e-1");
    outOfRange("2000000", "9999999", "-1000000.00000000000000000000000001");
  }

  @Test
  void placesAreTheDigitsAfterThePointLessTheExponentWithTrailingZerosCounted() {
    // 32 places each: 1e-32, 32 digits after the point, and 34 digits less the exponent 2.
    inRange(
        "1e-32", "15.99999999999999999999999999999999", "0.0800000000000000000000000000000000e2");

    // 33 places, though the last is 8 at a value of 8.
    outOfRange("1e-33", "0.08000000000000000000000000000000000e2", "1." + "0".repeat(33));
  }

  @Test
  void aZeroIsOutOfRangeByItsPlacesAlone() {
    // A zero has no value to bound, but its places are written.
    inRange("0." + "0".repeat(32), "0e-32", "0.0e99999999999999999999999");

    outOfRange("0e-33", "0." + "0".repeat(33), "0e-9999999999999999999999");
  }

  @Test
  void anExponentOfAnyLengthIsDecidedWithoutWorkingOutTheNumber() {
    outOfRange("1e999999999", "1e-999999999", "1e99999999999", "-1e99999999999");
    outOfRange("1e" + "9".repeat(1000), "1e-" + "9".repeat(1000), "1E+" + "9".repeat(1000));

    inRange("1e-" + "0".repeat(1000) + "32", "1e+" + "0".repeat(1000) + "6");
  }

  @Test
  void aNumberIsPlacedByItsFirstDigitThatIsNotZero() {
    // The 0 written before the point is at the place of ten millions, and the number is 1.
    inRange("0.0000001e7", "-0.0000001e7", "0.00000001e14", "0." + "0".repeat(29) + "1e36");

    // 10,000,000 and 1,000,000.1 led by zeros.
    outOfRange("0.00000001e15", "0.0000010000001e12");
  }

  @Test
  void aLongRunOfDigitsIsDecidedByWhereItsFirstDigitLies() {
    String million = "1" + "0".repeat(6);

    inRange(million + "." + "0".repeat(32), "0." + "0".repeat(31) + "1");

    outOfRange("1" + "0".repeat(10_000_000), million + "." + "0".repeat(31) + "1");
  }

  @Test
  void anArrayIsInRangeWhenEachOfItsNumbersIs() {
    var fine = numbers("0", "8.5", "16");
    var tooFar = numbers("0", "1e7", "16");
    var tooFine = numbers("1e-33", "0", "16");

    assertTrue(ModelNumbers.inRange(fine));
    assertFalse(ModelNumbers.inRange(tooFar));
    assertFalse(ModelNumbers.inRange(tooFine));
  }

  private static AssetJson numbers(String... lexemes) {
    return new AssetJson.Arr(List.of(lexemes).stream().<AssetJson>map(AssetJson.Num::new).toList());
  }
}
