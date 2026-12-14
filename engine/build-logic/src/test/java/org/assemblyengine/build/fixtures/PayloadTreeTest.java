package org.assemblyengine.build.fixtures;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Optional;
import org.assemblyengine.build.fixtures.PayloadTree.Compound;
import org.assemblyengine.build.fixtures.PayloadTree.Reason;
import org.junit.jupiter.api.Test;

/// Holds the model's reader and writer of payloads to the rules of the payload text and of the
/// protocol's payload form, including the ones no fixture states, such as the length of a string.
class PayloadTreeTest {
  private static final String SAMPLE = "{\"Owner\":\"\",\"lanes\":[1,2],\"style\":\"solid\"}";
  private static final String SAMPLE_PAYLOAD =
      "CgAACAAFT3duZXIAAAkABWxhbmVzAwAAAAIAAAABAAAAAggABXN0eWxlAAVzb2xpZAA=";

  @Test
  void aTextWritesTheBytesOfTheProtocolsPayloadForm() {
    assertEquals(SAMPLE_PAYLOAD, PayloadTree.encode(tree(SAMPLE)));
    assertEquals(tree(SAMPLE), PayloadTree.decode(SAMPLE_PAYLOAD).orElseThrow());
  }

  @Test
  void theEntriesOfACompoundAreWrittenInCodePointOrderWhateverOrderTheTextGivesThem() {
    String reversed = "{\"style\":\"solid\",\"lanes\":[1,2],\"Owner\":\"\"}";

    assertEquals(SAMPLE_PAYLOAD, PayloadTree.encode(tree(reversed)));
    // U+FF5A is above the surrogates in UTF-16 and below U+1F600 in code points.
    String text = "{\"\uD83D\uDE00\":1,\"\uFF5A\":2}";
    String payload = PayloadTree.encode(tree(text));
    Compound decoded = PayloadTree.decode(payload).orElseThrow();

    assertEquals(List.of("\uFF5A", "\uD83D\uDE00"), List.copyOf(decoded.entries().keySet()));
  }

  @Test
  void everyKindOfNumberHasItsWidthAndRange() {
    assertEquals(Optional.of(Reason.RANGE_BYTE), reason("{\"a\":128b}"));
    assertEquals(Optional.empty(), reason("{\"a\":127b}"));
    assertEquals(Optional.of(Reason.RANGE_BYTE), reason("{\"a\":-129b}"));
    assertEquals(Optional.empty(), reason("{\"a\":-128b}"));
    assertEquals(Optional.of(Reason.RANGE_SHORT), reason("{\"a\":32768s}"));
    assertEquals(Optional.empty(), reason("{\"a\":32767s}"));
    assertEquals(Optional.of(Reason.RANGE_SHORT), reason("{\"a\":-32769s}"));
    assertEquals(Optional.empty(), reason("{\"a\":-32768s}"));
    assertEquals(Optional.of(Reason.RANGE_INT), reason("{\"a\":2147483648}"));
    assertEquals(Optional.empty(), reason("{\"a\":2147483647}"));
    assertEquals(Optional.of(Reason.RANGE_INT), reason("{\"a\":-2147483649}"));
    assertEquals(Optional.empty(), reason("{\"a\":-2147483648}"));
    assertEquals(Optional.of(Reason.RANGE_LONG), reason("{\"a\":9223372036854775808L}"));
    assertEquals(Optional.empty(), reason("{\"a\":9223372036854775807L}"));
    assertEquals(Optional.of(Reason.RANGE_LONG), reason("{\"a\":-9223372036854775809L}"));
    assertEquals(Optional.empty(), reason("{\"a\":-9223372036854775808L}"));
  }

  @Test
  void aNumberOfOneTypeFillsExactlyItsWidth() {
    // type 1, name "a", then the value, then the end tag: -1b is one byte, -1s two, -1 four and -1L
    // eight.
    assertEquals("CgAAAQABYf8A", PayloadTree.encode(tree("{\"a\":-1b}")));
    assertEquals("CgAAAgABYf//AA==", PayloadTree.encode(tree("{\"a\":-1s}")));
    assertEquals("CgAAAwABYf////8A", PayloadTree.encode(tree("{\"a\":-1}")));
    assertEquals("CgAABAABYf//////////AA==", PayloadTree.encode(tree("{\"a\":-1L}")));
  }

  @Test
  void aStringIsAtMost65535BytesInModifiedUtf8AndSoIsAName() {
    assertEquals(Optional.empty(), reason(string("a", 65_535)));
    assertEquals(Optional.of(Reason.STRING_LENGTH), reason(string("a", 65_536)));
    assertEquals(Optional.empty(), reason(string("\u00e9", 32_767)));
    assertEquals(Optional.of(Reason.STRING_LENGTH), reason(string("\u00e9", 32_768)));
    assertEquals(Optional.empty(), reason(string("\uFF5A", 21_845)));
    assertEquals(Optional.of(Reason.STRING_LENGTH), reason(string("\uFF5A", 21_846)));
    assertEquals(Optional.empty(), reason(string("\uD83D\uDE00", 10_922)));
    assertEquals(Optional.of(Reason.STRING_LENGTH), reason(string("\uD83D\uDE00", 10_923)));
    assertEquals(Optional.of(Reason.STRING_LENGTH), reason("{\"" + "a".repeat(65_536) + "\":1}"));
    assertEquals(Optional.empty(), reason("{\"" + "a".repeat(65_535) + "\":1}"));
  }

  @Test
  void aTextNestsAtMost32CompoundsListsAndArraysWithTheRootFirst() {
    assertEquals(Optional.empty(), reason("{\"a\":".repeat(31) + "{}" + "}".repeat(31)));
    assertEquals(Optional.of(Reason.DEPTH), reason("{\"a\":".repeat(32) + "{}" + "}".repeat(32)));
    assertEquals(Optional.empty(), reason("{\"a\":" + "[".repeat(31) + "]".repeat(31) + "}"));
    assertEquals(
        Optional.of(Reason.DEPTH), reason("{\"a\":" + "[".repeat(32) + "]".repeat(32) + "}"));
    assertEquals(
        Optional.empty(), reason("{\"a\":" + "[".repeat(30) + "[B;]" + "]".repeat(30) + "}"));
    assertEquals(
        Optional.of(Reason.DEPTH),
        reason("{\"a\":" + "[".repeat(31) + "[B;]" + "]".repeat(31) + "}"));
    assertEquals(
        Optional.empty(), reason("{\"a\":" + "[".repeat(30) + "{}" + "]".repeat(30) + "}"));
    assertEquals(
        Optional.of(Reason.DEPTH),
        reason("{\"a\":" + "[".repeat(31) + "{}" + "]".repeat(31) + "}"));
  }

  @Test
  void eachWayOutOfTheGrammarHasItsReason() {
    assertEquals(Optional.of(Reason.SYNTAX), reason(""));
    assertEquals(Optional.of(Reason.SYNTAX), reason("{"));
    assertEquals(Optional.of(Reason.SYNTAX), reason("[]"));
    assertEquals(Optional.of(Reason.SYNTAX), reason("{\"a\":}"));
    assertEquals(Optional.of(Reason.SYNTAX), reason("{\"a\":1,}"));
    assertEquals(Optional.of(Reason.SYNTAX), reason("{a:1}"));
    assertEquals(Optional.of(Reason.SYNTAX), reason("{\"a\":1.5}"));
    assertEquals(Optional.of(Reason.SYNTAX), reason("{\"a\":1B}"));
    assertEquals(Optional.of(Reason.SYNTAX), reason("{\"a\":+1}"));
    assertEquals(Optional.of(Reason.SYNTAX), reason("{\"a\": 1}"));
    assertEquals(Optional.of(Reason.SYNTAX), reason("{\"a\":-}"));
    assertEquals(Optional.of(Reason.SYNTAX), reason("{\"a\":\"x}"));
    assertEquals(Optional.of(Reason.SYNTAX), reason("{\"a\":[B;1]}"));
    assertEquals(Optional.of(Reason.SYNTAX), reason("{\"a\":[I;1b]}"));
    assertEquals(Optional.of(Reason.SYNTAX), reason("{\"a\":[L;1]}"));
    assertEquals(Optional.of(Reason.SYNTAX), reason("{\"a\":[1,]}"));
    assertEquals(Optional.of(Reason.SYNTAX), reason("{\"a\":[,]}"));
    assertEquals(Optional.of(Reason.SYNTAX), reason("{\"a\":[I;1,]}"));
    assertEquals(Optional.of(Reason.CONTROL_CHARACTER), reason("{\"a\":\"\u001f\"}"));
    assertEquals(Optional.empty(), reason("{\"a\":\" \"}"));
    assertEquals(Optional.of(Reason.TRAILING), reason("{}x"));
    assertEquals(Optional.of(Reason.TRAILING), reason("{}{}"));
    assertEquals(Optional.of(Reason.LEADING_ZERO), reason("{\"a\":01}"));
    assertEquals(Optional.of(Reason.NEGATIVE_ZERO), reason("{\"a\":-0}"));
    assertEquals(Optional.of(Reason.NON_ASCII_DIGIT), reason("{\"a\":\u0663}"));
    assertEquals(Optional.of(Reason.NON_ASCII_DIGIT), reason("{\"a\":1\u0663}"));
    assertEquals(Optional.of(Reason.CONTROL_CHARACTER), reason("{\"a\":\"\t\"}"));
    assertEquals(Optional.of(Reason.BAD_ESCAPE), reason("{\"a\":\"\\n\"}"));
    assertEquals(Optional.of(Reason.DUPLICATE_KEY), reason("{\"a\":1,\"a\":2}"));
    assertEquals(Optional.of(Reason.MIXED_LIST), reason("{\"a\":[1,\"x\"]}"));
    assertEquals(Optional.of(Reason.MIXED_LIST), reason("{\"a\":[1,2s]}"));
  }

  @Test
  void theValidFormsOfTheGrammarAreRead() {
    assertEquals(Optional.empty(), reason("{}"));
    assertEquals(Optional.empty(), reason("{\"a\":0,\"b\":-5,\"c\":10L,\"d\":0b,\"e\":0s}"));
    assertEquals(Optional.empty(), reason("{\"a\":\"say \\\"hi\\\" \\\\ \u00e9\"}"));
    assertEquals(
        Optional.empty(),
        reason(
            "{\"a\":[],\"b\":[[],[1]],\"c\":[{},{\"x\":1}],\"d\":[B;],\"e\":[I;1,2],\"f\":[L;3L],\"g\":[B;1b,-2b]}"));
    assertEquals(Optional.empty(), reason("{\"\":1}"));
  }

  @Test
  void aSurrogateWithNoPartnerIsNoPayloadText() {
    assertEquals(Optional.of(Reason.UNPAIRED_SURROGATE), reason("{\"a\":\"\uD800\"}"));
    assertEquals(Optional.of(Reason.UNPAIRED_SURROGATE), reason("{\"a\":\"\uDC00\"}"));
    assertEquals(Optional.of(Reason.UNPAIRED_SURROGATE), reason("{\"a\":\"x\uD83Dy\"}"));
    assertEquals(Optional.of(Reason.UNPAIRED_SURROGATE), reason("{\"a\":\"\uDE00\uD83D\"}"));
    assertEquals(Optional.of(Reason.UNPAIRED_SURROGATE), reason("{\"\uD83D\":1}"));
    assertEquals(Optional.of(Reason.UNPAIRED_SURROGATE), reason("{}\uD83D"));
    assertEquals(Optional.of(Reason.UNPAIRED_SURROGATE), reason("{\"a\":\"\uD83D😀\"}"));
    assertEquals(Optional.of(Reason.UNPAIRED_SURROGATE), reason("{\"a\":\uD800}"));
    assertEquals(Optional.empty(), reason("{\"a\":\"😀\"}"));
    assertEquals(Optional.empty(), reason("{\"😀\":\"😀😀\"}"));
  }

  @Test
  void eachTagIsChargedAsTheGamesReaderChargesIt() {
    // A compound is 48 and each entry 28 and two for each character of its name and 36 more, and a
    // number is its own charge: byte 9, short 10, int 12 and long 16.
    assertEquals(48, accounted("{}"));
    assertEquals(48 + 66 + 9, accounted("{\"a\":1b}"));
    assertEquals(48 + 66 + 10, accounted("{\"a\":1s}"));
    assertEquals(48 + 66 + 12, accounted("{\"a\":1}"));
    assertEquals(48 + 66 + 16, accounted("{\"a\":1L}"));
    assertEquals(48 + 68 + 12, accounted("{\"ab\":1}"));
    assertEquals(48 + 66 + 12, accounted("{\"ｚ\":1}"));
    assertEquals(48 + 68 + 12, accounted("{\"😀\":1}"));
    assertEquals(48 + 66 + 48, accounted("{\"a\":{}}"));
    // A string is 36 and two for each character, a character being a UTF-16 unit and not a byte.
    assertEquals(48 + 66 + 36, accounted("{\"a\":\"\"}"));
    assertEquals(48 + 66 + 36 + 4, accounted("{\"a\":\"xy\"}"));
    assertEquals(48 + 66 + 36 + 2, accounted("{\"a\":\"ｚ\"}"));
    assertEquals(48 + 66 + 36 + 4, accounted("{\"a\":\"😀\"}"));
    assertEquals(48 + 66 + 36 + 2, accounted("{\"a\":\"é\"}"));
    // A list is 37 and 4 for each element, which is charged as well, and an array is 24 and its
    // bytes
    // after the length: one for a byte, four for an int and eight for a long.
    assertEquals(48 + 66 + 37, accounted("{\"a\":[]}"));
    assertEquals(48 + 66 + 37 + 2 * (4 + 12), accounted("{\"a\":[1,2]}"));
    assertEquals(48 + 66 + 37 + 2 * (4 + 48), accounted("{\"a\":[{},{}]}"));
    assertEquals(48 + 66 + 37 + (4 + 37) + (4 + 37 + 4 + 12), accounted("{\"a\":[[],[1]]}"));
    assertEquals(48 + 66 + 24, accounted("{\"a\":[B;]}"));
    assertEquals(48 + 66 + 24 + 2, accounted("{\"a\":[B;1b,2b]}"));
    assertEquals(48 + 66 + 24 + 4, accounted("{\"a\":[I;1]}"));
    assertEquals(48 + 66 + 24 + 8, accounted("{\"a\":[L;1L]}"));
    // The float and the double of a payload the game wrote are charged as an int and a long.
    assertEquals(
        48 + 68 + 16 + 68 + 12,
        PayloadTree.accounted(
            PayloadTree.decode("CgAABgACZGJABAAAAAAAAAUAAmZsP8AAAAA=").orElseThrow()));
  }

  @Test
  void aListIsChargedBeyondItsTextAndABoundOnTheTextCannotKeepToTheQuota() {
    // The text of a list of 140,000 ints is about 280,000 characters, and the game charges it more
    // than the quota, as it charges each element 16.
    String small = "{\"lanes\":[" + "1,".repeat(139_999) + "1]}";

    assertTrue(small.length() < 300_000);
    assertEquals(Optional.empty(), reason(small));
    assertEquals(48 + 74 + 37 + 16L * 140_000, accounted(small));
    assertTrue(accounted(small) > PayloadTree.QUOTA);
    assertTrue(accounted(small) > PayloadTree.BOUND);
    // An empty compound is three characters of text and 52 of charge, the most for the text.
    String compounds = "{\"a\":[" + "{},".repeat(40_330) + "{}]}";

    assertTrue(compounds.length() < 125_000);
    assertTrue(accounted(compounds) > PayloadTree.QUOTA);
  }

  @Test
  void theChargeOfAPayloadReachesTheBoundToTheByte() {
    // 126,961 ints in a list named a and a byte named by eight characters are charged exactly the
    // bound.
    String at = "{\"a\":[" + "1,".repeat(126_960) + "1],\"bbbbbbbb\":1b}";
    String over = "{\"a\":[" + "1,".repeat(126_960) + "1],\"bbbbbbbbb\":1b}";
    String under = "{\"a\":[" + "1,".repeat(126_960) + "1],\"bbbbbbb\":1b}";

    assertEquals(PayloadTree.BOUND, accounted(at));
    assertEquals(PayloadTree.BOUND + 2, accounted(over));
    assertEquals(PayloadTree.BOUND - 2, accounted(under));
    assertEquals(2_031_616L, PayloadTree.BOUND);
    assertEquals(2_097_152L, PayloadTree.QUOTA);
    assertEquals(65_536L, PayloadTree.RESERVED);
  }

  private static long accounted(String text) {
    return PayloadTree.accounted(tree(text));
  }

  @Test
  void aFloatAndADoubleAreKeptByTheReaderOfThePayloadForm() {
    String payload = "CgAABgACZGJABAAAAAAAAAUAAmZsP8AAAAA=";

    assertTrue(PayloadTree.decode(payload).isPresent());
    assertEquals(payload, PayloadTree.encode(PayloadTree.decode(payload).orElseThrow()));
  }

  @Test
  void anEmptyListAndAnEmptyArrayAreNotTheSame() {
    assertFalse(
        PayloadTree.encode(tree("{\"a\":[]}")).equals(PayloadTree.encode(tree("{\"a\":[B;]}"))));
    assertEquals(PayloadTree.encode(tree("{\"a\":[]}")), "CgAACQABYQAAAAAAAA==");
  }

  @Test
  void aPayloadIsReadOnlyInTheFormOfTheProtocol() {
    assertTrue(PayloadTree.decode(SAMPLE_PAYLOAD).isPresent());
    assertTrue(PayloadTree.decode("CgAA").isEmpty());
    assertTrue(PayloadTree.decode("not base64!").isEmpty());
    // The names of a compound must ascend, the root has no name, no id, x, y or z, and nothing
    // follows it.
    assertTrue(PayloadTree.decode("CgAACAABYgABeAgAAWEAAXkA").isEmpty());
    assertTrue(PayloadTree.decode("CgABeAgAAWEAAXgA").isEmpty());
    assertTrue(PayloadTree.decode("CgAACAABYQABeAgAAWEAAXkA").isEmpty());
    assertTrue(PayloadTree.decode(PayloadTree.encode(tree("{\"id\":1}"))).isEmpty());
    assertTrue(PayloadTree.decode(PayloadTree.encode(tree("{\"x\":1}"))).isEmpty());
    assertTrue(PayloadTree.decode(PayloadTree.encode(tree("{\"y\":1}"))).isEmpty());
    assertTrue(PayloadTree.decode(PayloadTree.encode(tree("{\"z\":1}"))).isEmpty());
    assertTrue(PayloadTree.decode(PayloadTree.encode(tree("{\"w\":{\"id\":1}}"))).isPresent());
    assertTrue(
        PayloadTree.decode("CgAACAAFT3duZXIAAAkABWxhbmVzAwAAAAIAAAABAAAAAggABXN0eWxlAAVzb2xpZAAA")
            .isEmpty());
    assertTrue(
        PayloadTree.decode("CgAACAAFT3duZXIAAAkABWxhbmVzAwAAAAIAAAABAAAAAggABXN0eWxlAAVzb2xpZA==")
            .isEmpty());
  }

  @Test
  void aPathNamesATagThroughCompoundsOnly() {
    Compound payload = tree("{\"a\":{\"b\":1},\"c\":[{\"d\":1}],\"e\":\"x\"}");

    assertTrue(PayloadTree.find(payload, List.of("a", "b")).isPresent());
    assertTrue(PayloadTree.find(payload, List.of("a")).isPresent());
    assertTrue(PayloadTree.find(payload, List.of("c", "d")).isEmpty());
    assertTrue(PayloadTree.find(payload, List.of("e", "f")).isEmpty());
    assertTrue(PayloadTree.find(payload, List.of("z")).isEmpty());
  }

  @Test
  void aTagIsTakenOutOrKeptFromTheCellByItsPath() {
    Compound written = tree("{\"a\":{\"b\":1,\"c\":2},\"d\":3}");
    Compound held = tree("{\"a\":{\"b\":9},\"d\":8,\"e\":7}");

    assertEquals(
        tree("{\"a\":{\"c\":2},\"d\":3}"),
        PayloadTree.without(written, List.of(List.of("a", "b"))));
    assertEquals(tree("{\"d\":3}"), PayloadTree.without(written, List.of(List.of("a"))));
    assertEquals(
        written,
        PayloadTree.without(
            written, List.of(List.of("z"), List.of("d", "x"), List.of("a", "z", "y"))));
    assertEquals(
        tree("{\"a\":{\"b\":9,\"c\":2},\"d\":3}"),
        PayloadTree.carried(written, held, List.of(List.of("a", "b"))));
    assertEquals(written, PayloadTree.carried(written, held, List.of(List.of("a", "x"))));
    assertEquals(
        tree("{\"a\":{\"c\":2},\"d\":3}"),
        PayloadTree.carried(written, tree("{\"a\":{}}"), List.of(List.of("a", "b"))));
    assertEquals(
        tree("{\"a\":{\"b\":1,\"c\":2},\"d\":3,\"e\":7}"),
        PayloadTree.carried(written, held, List.of(List.of("e"))));
    assertEquals(
        tree("{\"a\":{\"b\":1,\"c\":2}}"),
        PayloadTree.carried(written, tree("{}"), List.of(List.of("d"))));
  }

  @Test
  void aTagIsPutAtAPathMakingTheCompoundsOnTheWay() {
    Compound payload = tree("{\"a\":{\"b\":1}}");

    assertEquals(
        tree("{\"a\":{\"b\":2}}"),
        PayloadTree.put(payload, List.of("a", "b"), 0, tree("{\"v\":2}").entries().get("v")));
    assertEquals(
        tree("{\"a\":{\"b\":1},\"c\":{\"d\":2}}"),
        PayloadTree.put(payload, List.of("c", "d"), 0, tree("{\"v\":2}").entries().get("v")));
  }

  private static Compound tree(String text) {
    return PayloadTree.read(text)
        .tree()
        .orElseThrow(() ->
            new AssertionError(
                text + " is not a payload text: " + PayloadTree.read(text).reason()));
  }

  private static Optional<Reason> reason(String text) {
    return PayloadTree.read(text).reason();
  }

  private static String string(String character, int count) {
    return "{\"a\":\"" + character.repeat(count) + "\"}";
  }
}
