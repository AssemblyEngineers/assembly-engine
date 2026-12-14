package org.assemblyengine.engine.language.syntax;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/// Pins the value, the limits and the canonical spelling of integers, decimals and fractions, and
/// how the parser and the token scanner read them.
class NumbersTest {
  private static String zeros(int count) {
    return "0".repeat(count);
  }

  private static SourceText source(String text) {
    var decoded = Utf8.decode("f.ae", text.getBytes(StandardCharsets.UTF_8));
    return assertInstanceOf(Utf8.Decoded.Valid.class, decoded).source();
  }

  private static String reduced(String spelling) {
    Numbers.Reduced value = Numbers.reduced(spelling).orElseThrow();
    return value.numerator() + "/" + value.denominator();
  }

  @Test
  void aDecimalIsItsDigitsOverAPowerOfTenInLowestTerms() {
    assertEquals("25/4", reduced("6.25"));
    assertEquals("-1/2", reduced("-0.5"));
    assertEquals("0/1", reduced("0.000"));
    assertEquals("1/8", reduced("0.125"));
    assertEquals("-1/2000", reduced("-0.0005"));
  }

  @Test
  void aFractionIsReducedWithItsSignOnTheNumerator() {
    assertEquals("1/6", reduced("2/12"));
    assertEquals("-2/3", reduced("-4/6"));
    assertEquals("2/1", reduced("4/2"));
    assertEquals("0/1", reduced("0/5"));
    assertEquals("3/1", reduced("3"));
    assertEquals("-7/1", reduced("-7"));
  }

  @Test
  void aZeroDenominatorHasNoValue() {
    assertEquals(Optional.empty(), Numbers.reduced("1/0"));
    assertEquals(Optional.empty(), Numbers.reduced("0/0"));
    assertEquals(Optional.empty(), Numbers.reduced("-3/0"));
  }

  @Test
  void aValueFitsExactlyWhenBothPartsAreSignedLongsAfterReduction() {
    assertTrue(Numbers.reduced("9223372036854775807.0").orElseThrow().fits());
    assertTrue(Numbers.reduced("-9223372036854775808.0").orElseThrow().fits());
    assertTrue(Numbers.reduced("1/9223372036854775807").orElseThrow().fits());
    assertTrue(Numbers.reduced("18446744073709551614/2").orElseThrow().fits());
    assertFalse(Numbers.reduced("9223372036854775808.0").orElseThrow().fits());
    assertFalse(Numbers.reduced("-9223372036854775809/1").orElseThrow().fits());
    assertFalse(Numbers.reduced("1/9223372036854775808").orElseThrow().fits());
    assertFalse(Numbers.reduced("0.1234567890123456789012").orElseThrow().fits());
  }

  @Test
  void aPartOfMoreThan256DigitsIsTooLongAndGivesNoValue() {
    String atLimit = "1" + zeros(255);
    String past = "1" + zeros(256);

    assertFalse(Numbers.tooLong("0." + zeros(255) + "5"));
    assertTrue(Numbers.tooLong("0." + zeros(256) + "5"));
    assertFalse(Numbers.tooLong(atLimit + "/1"));
    assertTrue(Numbers.tooLong(past + "/1"));
    assertFalse(Numbers.tooLong("1/" + atLimit));
    assertTrue(Numbers.tooLong("1/" + past));
    assertFalse(Numbers.tooLong("-" + atLimit + "/1"));
    assertTrue(Numbers.tooLong("-" + past + "/1"));
    assertFalse(Numbers.tooLong(atLimit + ".5"));
    assertTrue(Numbers.tooLong(past + ".5"));
    assertFalse(Numbers.tooLong("-" + atLimit + ".5"));
    assertTrue(Numbers.tooLong("-" + past + ".5"));
    assertFalse(Numbers.tooLong(new BigInteger("9".repeat(400)).toString()));
    assertEquals(Optional.empty(), Numbers.reduced(past + "/1"));
    assertEquals(Optional.empty(), Numbers.reduced("0." + zeros(256) + "5"));
  }

  @Test
  void canonicalFormDropsTheZerosThatEndADecimalButItsFirstDigitAfterThePoint() {
    assertEquals("6.25", Numbers.canonical("6.250"));
    assertEquals("2.5", Numbers.canonical("2.50"));
    assertEquals("2.0", Numbers.canonical("2.00"));
    assertEquals("0.0", Numbers.canonical("0.00"));
    assertEquals("-0.5", Numbers.canonical("-0.50"));
    assertEquals("10.01", Numbers.canonical("10.0100"));
    assertEquals("10.0", Numbers.canonical("10.0"));
  }

  @Test
  void canonicalFormReducesAFractionAndNeverConvertsBetweenForms() {
    assertEquals("1/6", Numbers.canonical("2/12"));
    assertEquals("-2/3", Numbers.canonical("-4/6"));
    assertEquals("2/1", Numbers.canonical("4/2"));
    assertEquals("0/1", Numbers.canonical("0/5"));
    assertEquals("1/2", Numbers.canonical("1/2"));
    assertEquals("2.0", Numbers.canonical("2.0"));
    assertEquals("2", Numbers.canonical("2"));
    assertEquals("-5", Numbers.canonical("-5"));
  }

  @Test
  void canonicalFormWritesAZeroDenominatorAndAPartOverTheLimitAsItWas() {
    String past = "1" + zeros(256);
    String atLimit = "1" + zeros(255);

    assertEquals("2/0", Numbers.canonical("2/0"));
    assertEquals(past + "0/" + past, Numbers.canonical(past + "0/" + past));
    assertEquals(past + "/2", Numbers.canonical(past + "/2"));
    assertEquals(past + ".50", Numbers.canonical(past + ".50"));
    assertEquals("-" + past + ".50", Numbers.canonical("-" + past + ".50"));
    assertEquals("0." + zeros(256) + "50", Numbers.canonical("0." + zeros(256) + "50"));
    assertEquals(atLimit + ".5", Numbers.canonical(atLimit + ".50"));
    assertEquals("-" + atLimit + ".5", Numbers.canonical("-" + atLimit + ".50"));
  }

  @Test
  void aMinusSignAndAZeroStartOnlyADecimalWithANonZeroDigit() {
    assertEquals("-0.5", canonicalOf("a b { m = -0.50 }"));
    assertEquals("-0.05", canonicalOf("a b { m = -0.050 }"));
    assertEquals("-0.1", canonicalOf("a b { m = -0.10 }"));
  }

  private static String canonicalOf(String text) {
    var matched = assertInstanceOf(Parser.Result.Matched.class, Parser.parse(source(text)));
    String canonical = Canonical.of(matched.tree());
    return canonical.substring(canonical.indexOf("= ") + 2, canonical.indexOf('\n', 8));
  }

  @Test
  void theParserRefusesTheSpellingsTheGrammarRefusesAtTheFirstCodePointNoSentenceContinuesWith() {
    List<String> refused =
        List.of(
            "a b { m = -0 }",
            "a b { m = -0.0 }",
            "a b { m = -0.00 }",
            "a b { m = .5 }",
            "a b { m = 5. }",
            "a b { m = 1e3 }",
            "a b { m = 1/-2 }",
            "a b { m = 1/ }",
            "a b { m = 1/02 }",
            "a b { m = 01.5 }",
            "a b { m = +1.5 }",
            "a b { m = [1.5] }",
            "a b { m = [[1/2]] }",
            "a b { m = -0/5 }");
    for (String text : refused) {
      assertInstanceOf(Parser.Result.Failed.class, Parser.parse(source(text)), text);
    }
  }

  @Test
  void theParserAcceptsADecimalAndAFractionAsAMembersValueOnly() {
    for (String text :
        List.of(
            "a b { m = 0.0 }",
            "a b { m = -0.05 }",
            "a b { m = 1/6 }",
            "a b { m = -1/2 }",
            "a b { m = 0/0 }",
            "a b { m = 10.001 }")) {
      assertInstanceOf(Parser.Result.Matched.class, Parser.parse(source(text)), text);
    }
  }

  @Test
  void theScannerReadsADecimalAndAFractionAsOneTokenEach() {
    List<Tokens.Token> tokens = Tokens.scan(source("m = -0.5 n = 1/6 p = 7 q = 1."));

    assertEquals(
        List.of("-0.5", "1/6", "7", "1", "."),
        tokens.stream()
            .filter(token ->
                token.kind() == Tokens.Kind.NUMBER
                    || token.kind() == Tokens.Kind.INTEGER
                    || token.kind() == Tokens.Kind.OTHER)
            .map(Tokens.Token::spelling)
            .toList());
    assertEquals(Tokens.Kind.NUMBER, tokens.get(2).kind());
    assertEquals(Tokens.Kind.NUMBER, tokens.get(5).kind());
    assertEquals(Tokens.Kind.INTEGER, tokens.get(8).kind());
  }
}
