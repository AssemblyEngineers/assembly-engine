package org.assemblyengine.engine.render.asset;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;
import org.assemblyengine.engine.reader.Reading;
import org.junit.jupiter.api.Test;

/// Pins the rule by which a file of an asset archive is accepted: JSON of an object (RFC 8259) with
/// no member name twice in one object, read with its member order and its fractions, which
/// canonical JSON would lose or refuse.
class AssetJsonTest {
  @Test
  void floatingConversionsKeepDecimalRoundingZeroAndUnderflowSigns() {
    for (String text :
        List.of(
            "-0",
            "0.000",
            "-0e+99",
            "-1e-9999",
            "1e9999",
            "-1e9999",
            "1.00000000000000011102230246251565404236316680908203125",
            "1.00000000000000011102230246251565404236316680908203126",
            "1.000000059604644775390625",
            "1.000000059604644775390626",
            "3.40282356779733661637539395458142568448e38")) {
      var exact = new BigDecimal(text);
      AssetJson.Num number = number(text);

      assertEquals(
          Double.doubleToRawLongBits(exact.doubleValue()),
          Double.doubleToRawLongBits(number.doubleValue()),
          text);
      assertEquals(
          Float.floatToRawIntBits(exact.floatValue()),
          Float.floatToRawIntBits(number.floatValue()),
          text);
    }
  }

  @Test
  void hugeExponentsPreserveSaturationAndCoefficientZeroConversion() {
    assertEquals(Double.POSITIVE_INFINITY, number("1e999999999999999999999").doubleValue());
    assertEquals(Float.NEGATIVE_INFINITY, number("-1e999999999999999999999").floatValue());
    assertEquals(
        Double.doubleToRawLongBits(-0.0),
        Double.doubleToRawLongBits(number("-1e-999999999999999999999").doubleValue()));
    assertEquals(
        Float.floatToRawIntBits(-0.0f),
        Float.floatToRawIntBits(number("-1e-999999999999999999999").floatValue()));
    assertEquals(0L, Double.doubleToRawLongBits(number("-0e-999999999999999999999").doubleValue()));
    assertEquals(0, Float.floatToRawIntBits(number("-0e999999999999999999999").floatValue()));
  }

  @Test
  void refusalKeepsTheParserReasonAndIndex() {
    var refused =
        assertInstanceOf(Reading.Refused.class, new AssetJsonReader("{\"a\":}").document());

    assertEquals("not a value at index 5", refused.refusal().reason());
  }

  private static Optional<AssetJson.Obj> parse(String text) {
    return AssetJson.parse(text.getBytes(StandardCharsets.UTF_8));
  }

  @Test
  void anObjectKeepsItsMembersInFileOrder() {
    AssetJson.Obj object = parse("{\"b\":1,\"a\":2,\"c\":3}").orElseThrow();

    assertEquals(List.of("b", "a", "c"), List.copyOf(object.members().keySet()));
  }

  // The number a file writes as this lexeme.
  private static AssetJson.Num number(String lexeme) {
    return new AssetJson.Num(lexeme);
  }

  @Test
  void aNumberKeepsItsFractionAndExponent() {
    AssetJson.Obj object = parse("{\"a\":22.5,\"b\":-1e2,\"c\":0.0}").orElseThrow();

    assertEquals(number("22.5"), object.members().get("a"));
    assertEquals(number("-1e2"), object.members().get("b"));
    assertEquals(number("0.0"), object.members().get("c"));
  }

  @Test
  void aNumberKeepsTheTextItIsWrittenAs() {
    AssetJson.Obj object =
        parse("{\"a\":1E2,\"b\":1e+2,\"c\":-0,\"d\":1e2147483648}").orElseThrow();

    assertEquals("1E2", ((AssetJson.Num) object.members().get("a")).text());
    assertEquals("1e+2", ((AssetJson.Num) object.members().get("b")).text());
    assertEquals("-0", ((AssetJson.Num) object.members().get("c")).text());
    assertEquals("1e2147483648", ((AssetJson.Num) object.members().get("d")).text());
  }

  @Test
  void aWholeNumberWrittenWithAFractionOrExponentIsAnInteger() {
    assertEquals(OptionalInt.of(90), number("90.0").integer());
    assertEquals(OptionalInt.of(100), number("1e2").integer());
    assertEquals(OptionalInt.empty(), number("22.5").integer());
    assertEquals(OptionalInt.empty(), number("1e400000000").integer());
    assertEquals(OptionalInt.empty(), number("2147483648").integer());
    assertEquals(OptionalInt.of(Integer.MIN_VALUE), number("-2147483648").integer());
  }

  @Test
  void anExponentAtTheLimitOfAnIntScaleIsNotAnIntegerOfEitherSign() {
    assertEquals(OptionalInt.empty(), number("1e2147483647").integer());
    assertEquals(OptionalInt.empty(), number("-1e2147483647").integer());
    assertEquals(OptionalInt.empty(), number("1e-2147483647").integer());
  }

  @Test
  void zeroIsTheIntegerZeroWhateverItsExponent() {
    for (String zero :
        List.of("0e50", "-0e50", "0e2147483647", "0e-2147483647", "0e0", "-0", "0.000", "0.0e99")) {
      assertEquals(OptionalInt.of(0), number(zero).integer(), zero);
    }
  }

  @Test
  void aNumberWhoseExponentNoIntScaleHoldsIsAcceptedAndIsNoIntegerUnlessItIsZero() {
    AssetJson.Obj object =
        parse(
                "{\"a\":1e2147483648,\"b\":-1e-2147483649,\"c\":0e99999999999999999999,"
                    + "\"d\":-0e-99999999999999999999,\"e\":0.1e-2147483647,"
                    + "\"f\":1e+0000000000000000000005}")
            .orElseThrow();

    assertEquals(OptionalInt.empty(), integer(object, "a"));
    assertEquals(OptionalInt.empty(), integer(object, "b"));
    assertEquals(OptionalInt.of(0), integer(object, "c"));
    assertEquals(OptionalInt.of(0), integer(object, "d"));
    assertEquals(OptionalInt.empty(), integer(object, "e"));
    assertEquals(OptionalInt.of(100000), integer(object, "f"));
  }

  @Test
  void anExtremeExponentKeepsItsMagnitudeAndSignAtConversion() {
    AssetJson.Obj object =
        parse("{\"huge\":-1e2147483649,\"tiny\":-1e-2147483649,\"tinyFraction\":0.5e-2147483648}")
            .orElseThrow();

    AssetJson.Num huge = (AssetJson.Num) object.members().get("huge");
    AssetJson.Num tiny = (AssetJson.Num) object.members().get("tiny");
    AssetJson.Num tinyFraction = (AssetJson.Num) object.members().get("tinyFraction");

    assertEquals(Double.NEGATIVE_INFINITY, huge.doubleValue());
    assertEquals(Double.doubleToRawLongBits(-0.0), Double.doubleToRawLongBits(tiny.doubleValue()));
    assertEquals(0.0, tinyFraction.doubleValue());
    assertEquals(-1, huge.signum());
    assertEquals(-1, tiny.signum());
    assertTrue(huge.compareTo(BigDecimal.TEN.negate()) < 0);
    assertTrue(tiny.compareTo(BigDecimal.ONE.negate()) > 0);
  }

  private static OptionalInt integer(AssetJson.Obj object, String name) {
    return ((AssetJson.Num) object.members().get(name)).integer();
  }

  @Test
  void aStringReadsItsEscapes() {
    AssetJson.Obj object = parse("{\"a\":\"x\\n\\u0041\\ud83d\\ude00\"}").orElseThrow();

    assertEquals(new AssetJson.Str("x\nA\uD83D\uDE00"), object.members().get("a"));
  }

  @Test
  void whitespaceAroundValuesIsFree() {
    assertTrue(parse(" \t\r\n{ \"a\" : [ 1 , true , null ] }\n").isPresent());
  }

  @Test
  void aTextThatIsNotAnObjectIsNotAccepted() {
    assertTrue(parse("[]").isEmpty());
    assertTrue(parse("\"a\"").isEmpty());
    assertTrue(parse("1").isEmpty());
    assertTrue(parse("null").isEmpty());
  }

  @Test
  void aNameTwiceInOneObjectIsNotAcceptedAtAnyDepth() {
    assertTrue(parse("{\"a\":1,\"a\":2}").isEmpty());
    assertTrue(parse("{\"a\":{\"b\":1,\"b\":1}}").isEmpty());
    assertTrue(parse("{\"a\":[{\"b\":1,\"b\":1}]}").isEmpty());
  }

  @Test
  void theSameNameInDifferentObjectsIsAccepted() {
    assertTrue(parse("{\"a\":{\"a\":1},\"b\":{\"a\":1}}").isPresent());
  }

  @Test
  void aNameWrittenTwoWaysIsTheSameName() {
    assertTrue(parse("{\"a\":1,\"\\u0061\":2}").isEmpty());
  }

  @Test
  void textThatIsNotJsonIsNotAccepted() {
    assertTrue(parse("").isEmpty());
    assertTrue(parse("{").isEmpty());
    assertTrue(parse("{\"a\":1,}").isEmpty());
    assertTrue(parse("{\"a\":01}").isEmpty());

    assertTrue(parse("{\"a\":+1}").isEmpty());
    assertTrue(parse("{\"a\":1.}").isEmpty());
    assertTrue(parse("{\"a\":1e}").isEmpty());

    assertTrue(parse("{'a':1}").isEmpty());
    assertTrue(parse("{\"a\":tru}").isEmpty());

    assertTrue(parse("{\"a\":\"\t\"}").isEmpty());
    assertTrue(parse("{\"a\":\"\\x\"}").isEmpty());
    assertTrue(parse("{\"a\":\"\\u12\"}").isEmpty());

    assertTrue(parse("{}{}").isEmpty());
  }

  @Test
  void bytesThatAreNotWellFormedUtf8OrStartWithAByteOrderMarkAreNotAccepted() {
    assertTrue(AssetJson.parse(new byte[] {'{', '"', (byte) 0xC3, '"', ':', '1', '}'}).isEmpty());

    assertTrue(
        AssetJson.parse(new byte[] {(byte) 0xEF, (byte) 0xBB, (byte) 0xBF, '{', '}'}).isEmpty());
  }

  @Test
  void nestingBeyondTheLimitIsNotAcceptedAndNestingAtItIs() {
    String within = "[".repeat(AssetJson.MAX_DEPTH - 1) + "]".repeat(AssetJson.MAX_DEPTH - 1);
    String beyond = "[".repeat(AssetJson.MAX_DEPTH) + "]".repeat(AssetJson.MAX_DEPTH);

    assertTrue(parse("{\"a\":" + within + "}").isPresent());
    assertFalse(parse("{\"a\":" + beyond + "}").isPresent());
  }
}
