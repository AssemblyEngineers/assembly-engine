package org.assemblyengine.canonical.json;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/// Pins how the reader answers on cases the conformance fixtures do not cover: the shape of the
/// answer, and input built to overflow the stack or the integer parser. The fixtures themselves run
/// in the conformance tests.
class CanonicalJsonReaderTest {
  @Test
  void returnsTheValueWhoseCanonicalBytesItRead() {
    byte[] bytes = "{\"a\":\"\u00e9\\n\",\"b\":[1,0]}".getBytes(StandardCharsets.UTF_8);

    var expected =
        new JsonObject(
            Map.of(
                "a", new JsonString("\u00e9\n"),
                "b", new JsonArray(List.of(new JsonInteger(1), new JsonInteger(0)))));

    assertEquals(new ReadResult.Accepted(expected), CanonicalJson.read(bytes));
  }

  @Test
  void reportsARefusalAsAResultNotAnException() {
    assertInstanceOf(ReadResult.Refused.class, CanonicalJson.read(new byte[0]));
    assertInstanceOf(ReadResult.Refused.class, CanonicalJson.read(bytesOf("[1, 2]")));
    assertInstanceOf(ReadResult.Refused.class, CanonicalJson.read(bytesOf("-0")));
    assertInstanceOf(ReadResult.Refused.class, CanonicalJson.read(bytesOf("1.0")));
    assertInstanceOf(ReadResult.Refused.class, CanonicalJson.read(bytesOf("\"\\ud800\"")));
    assertInstanceOf(ReadResult.Refused.class, CanonicalJson.read(bytesOf("\"\\udc00\"")));
    assertInstanceOf(ReadResult.Refused.class, CanonicalJson.read(bytesOf("\"\\udc00\\ud800\"")));
    assertEquals(
        new ReadResult.Accepted(new JsonString("😀")),
        CanonicalJson.readValue(bytesOf("\"\\ud83d\\ude00\"")));
  }

  @Test
  void refusesBytesThatAreCloseToCanonicalWithoutRepairingThem() {
    // Each is a value in a different layout or spelling; the canonical bytes are `{"a":[]}`.
    for (String close :
        List.of("{\"a\":[]} ", " {\"a\":[]}", "{\"a\": []}", "{\"\\u0061\":[]}", "{\"a\":[]}\n")) {
      assertInstanceOf(ReadResult.Refused.class, CanonicalJson.read(bytesOf(close)), close);
    }
    assertEquals(
        new ReadResult.Accepted(new JsonObject(Map.of("a", new JsonArray(List.of())))),
        CanonicalJson.read(bytesOf("{\"a\":[]}")));
  }

  @Test
  void readValueTakesAnyLayoutOfAValueAndReturnsTheSameValueTheReaderDoes() {
    // The layout is free: whitespace, key order, an escape and a final newline.
    byte[] laidOut = bytesOf(" {\"b\": [1, -0],\n \"a\": \"\\u00e9\\n\"}\n");

    var expected =
        new JsonObject(
            Map.of(
                "a", new JsonString("\u00e9\n"),
                "b", new JsonArray(List.of(new JsonInteger(1), new JsonInteger(0)))));

    assertEquals(new ReadResult.Accepted(expected), CanonicalJson.readValue(laidOut));
    assertEquals(
        CanonicalJson.readValue(CanonicalJson.write(expected)), CanonicalJson.readValue(laidOut));
    assertInstanceOf(ReadResult.Refused.class, CanonicalJson.read(laidOut));
  }

  @Test
  void readValueRefusesWhatIsNotAValueAtEveryStageBeforeTheCanonicalOne() {
    // The stages in turn: an overlong byte pair, a trailing comma, a duplicate key, a fraction and
    // a lone surrogate escape.
    byte[] overlong = {'"', (byte) 0xC0, (byte) 0x80, '"'};

    assertInstanceOf(ReadResult.Refused.class, CanonicalJson.readValue(overlong));
    assertInstanceOf(ReadResult.Refused.class, CanonicalJson.readValue(bytesOf("[1,]")));
    assertInstanceOf(
        ReadResult.Refused.class, CanonicalJson.readValue(bytesOf("{\"a\": 1, \"a\": 2}")));
    assertInstanceOf(ReadResult.Refused.class, CanonicalJson.readValue(bytesOf("1.5")));
    assertInstanceOf(ReadResult.Refused.class, CanonicalJson.readValue(bytesOf("\"\\ud800\"")));
    assertInstanceOf(ReadResult.Refused.class, CanonicalJson.readValue(new byte[0]));
  }

  @Test
  void acceptsArraysNestedFiveHundredTwelveDeepAndRefusesOneMore() {
    assertInstanceOf(ReadResult.Accepted.class, CanonicalJson.read(bytesOf(nested(512))));
    assertInstanceOf(ReadResult.Refused.class, CanonicalJson.read(bytesOf(nested(513))));
  }

  @Test
  void refusesVeryDeepInputWithoutOverflowingTheStack() {
    byte[] opens = new byte[1_000_000];
    Arrays.fill(opens, (byte) '[');

    assertInstanceOf(ReadResult.Refused.class, CanonicalJson.read(opens));
  }

  @Test
  void readsSignedLongBoundsAndRefusesTheirNeighbors() {
    assertEquals(
        new ReadResult.Accepted(new JsonInteger(Long.MIN_VALUE)),
        CanonicalJson.read(bytesOf("-9223372036854775808")));
    assertEquals(
        new ReadResult.Accepted(new JsonInteger(Long.MAX_VALUE)),
        CanonicalJson.read(bytesOf("9223372036854775807")));
    assertInstanceOf(ReadResult.Refused.class, CanonicalJson.read(bytesOf("-9223372036854775809")));
    assertInstanceOf(ReadResult.Refused.class, CanonicalJson.read(bytesOf("9223372036854775808")));
  }

  @Test
  void refusesAnIntegerFarOutsideTheRange() {
    byte[] digits = "9".repeat(400).getBytes(StandardCharsets.UTF_8);

    assertInstanceOf(ReadResult.Refused.class, CanonicalJson.read(digits));
  }

  private static String nested(int depth) {
    return "[".repeat(depth) + "]".repeat(depth);
  }

  private static byte[] bytesOf(String text) {
    return text.getBytes(StandardCharsets.UTF_8);
  }
}
