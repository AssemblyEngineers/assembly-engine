package org.assemblyengine.canonical.json;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/// Pins the canonical bytes with values built by hand, so the expected bytes are worked out from
/// the contract and not from the reader.
class CanonicalJsonWriterTest {
  @Test
  void writesTheContractExample() {
    // The contract's input { "b": [1, -0], "a": "é\n" } as a value: -0 is the integer 0.
    var value =
        new JsonObject(
            Map.of(
                "b", new JsonArray(List.of(new JsonInteger(1), new JsonInteger(0))),
                "a", new JsonString("\u00e9\n")));

    // The line feed is written as the two chars \ and n, and é as its UTF-8 bytes C3 A9.
    assertBytes("{\"a\":\"\u00e9\\n\",\"b\":[1,0]}", value);
  }

  @Test
  void writesNullTrueAndFalse() {
    assertBytes("null", JsonNull.NULL);
    assertBytes("true", JsonBoolean.TRUE);
    assertBytes("false", JsonBoolean.FALSE);
    assertBytes(
        "[null,true,false]",
        new JsonArray(List.of(JsonNull.NULL, JsonBoolean.TRUE, JsonBoolean.FALSE)));
  }

  @Test
  void writesIntegersInPlainDecimal() {
    assertBytes("0", new JsonInteger(0));
    assertBytes("-1", new JsonInteger(-1));
    assertBytes("9223372036854775807", new JsonInteger(Long.MAX_VALUE));
    assertBytes("-9223372036854775808", new JsonInteger(Long.MIN_VALUE));
  }

  @Test
  void writesEmptyContainersWithNothingInside() {
    assertBytes("[]", new JsonArray(List.of()));
    assertBytes("{}", new JsonObject(Map.of()));
    assertBytes(
        "{\"a\":[],\"b\":{}}",
        new JsonObject(Map.of("b", new JsonObject(Map.of()), "a", new JsonArray(List.of()))));
  }

  @Test
  void keepsTheOrderOfArrayElements() {
    assertBytes(
        "[3,1,2]",
        new JsonArray(List.of(new JsonInteger(3), new JsonInteger(1), new JsonInteger(2))));
  }

  @Test
  void escapesEachControlCharacterAsTheTableGives() {
    for (int c = 0; c < ' '; c++) {
      String expected =
          switch (c) {
            case '\b' -> "\\b";
            case '\t' -> "\\t";
            case '\n' -> "\\n";
            case '\f' -> "\\f";
            case '\r' -> "\\r";
            // Any other control character is a reverse solidus, u, 00 and two lowercase hex digits.
            default -> "\\u00" + (c < 0x10 ? "0" : "") + Integer.toHexString(c);
          };

      assertBytes("\"" + expected + "\"", new JsonString(Character.toString(c)));
    }
  }

  @Test
  void escapesTheQuotationMarkAndTheReverseSolidus() {
    assertBytes("\"\\\"\"", new JsonString("\""));
    assertBytes("\"\\\\\"", new JsonString("\\"));
  }

  @Test
  void writesEveryOtherCodePointAsRawUtf8() {
    // The solidus, DEL, the line and paragraph separators, a letter and two supplementary code
    // points.
    String raw =
        "/"
            + "\u007f"
            + "\u2028"
            + "\u2029"
            + "\u00e9"
            + Character.toString(0x1F600)
            + Character.toString(0x10FFFF);

    assertBytes("\"" + raw + "\"", new JsonString(raw));
  }

  @Test
  void writesNoncharactersAsRawUtf8() {
    String noncharacters =
        Character.toString(0xFDD0) + Character.toString(0xFFFE) + Character.toString(0xFFFF);

    assertBytes("\"" + noncharacters + "\"", new JsonString(noncharacters));
  }

  @Test
  void ordersKeysByCodePointWhateverOrderTheyWereGiven() {
    String halfwidth = Character.toString(0xFF61);
    String grinning = Character.toString(0x1F600);
    var members = new LinkedHashMap<String, JsonValue>();
    members.put(grinning, new JsonInteger(1));
    members.put(halfwidth, new JsonInteger(2));
    members.put("a", new JsonInteger(3));
    members.put("A", new JsonInteger(4));
    members.put("", new JsonInteger(5));
    members.put("ab", new JsonInteger(6));

    // The empty key first, then A before a, a before ab, then U+FF61 before U+1F600.
    assertBytes(
        "{\"\":5,\"A\":4,\"a\":3,\"ab\":6,\"" + halfwidth + "\":2,\"" + grinning + "\":1}",
        new JsonObject(members));
  }

  @Test
  void ordersKeysBeforeEscapingThem() {
    var members = new LinkedHashMap<String, JsonValue>();
    members.put("A", new JsonInteger(1));
    members.put("\n", new JsonInteger(2));

    // The line feed key sorts first as U+000A though it is written \n, which starts with U+005C.
    assertBytes("{\"\\n\":2,\"A\":1}", new JsonObject(members));
  }

  @Test
  void keepsDifferentNormalizationsOfALetterApart() {
    var members = new LinkedHashMap<String, JsonValue>();
    members.put("e\u0301", new JsonInteger(1));
    members.put("\u00e9", new JsonInteger(2));

    // The first code points decide: U+0065 is smaller than U+00E9, so the decomposed key is first.
    assertBytes("{\"e\u0301\":1,\"\u00e9\":2}", new JsonObject(members));
  }

  @Test
  void writesAValueOfAtMostTheLimitAndNoLongerOne() {
    // Nine bytes: the brackets and quotes, a three byte letter and a two byte one.
    var value = new JsonArray(List.of(new JsonString("\u20ac\u00e9")));

    assertArrayEquals(
        CanonicalJson.write(value), CanonicalJson.writeWithin(value, 9).orElseThrow());
    assertEquals(Optional.empty(), CanonicalJson.writeWithin(value, 8));
  }

  @Test
  void refusesAValueWhoseBytesNoArrayHolds() {
    var long1 = new JsonString("x".repeat(1_000_000));
    var value = new JsonArray(Collections.nCopies(3_000, long1));

    assertEquals(Optional.empty(), CanonicalJson.writeWithin(value, 100));
  }

  private static void assertBytes(String expected, JsonValue value) {
    assertArrayEquals(expected.getBytes(StandardCharsets.UTF_8), CanonicalJson.write(value));
  }
}
