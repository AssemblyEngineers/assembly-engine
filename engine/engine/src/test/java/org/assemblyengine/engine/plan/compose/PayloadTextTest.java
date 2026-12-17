package org.assemblyengine.engine.plan.compose;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.sync.protocol.Nbt;
import org.junit.jupiter.api.Test;

/// Pins the grammar and the limits of a payload text: what it reads as, and each way it is not a
/// payload text.
class PayloadTextTest {
  private static String latin(int... bytes) {
    var raw = new byte[bytes.length];
    for (int i = 0; i < bytes.length; i++) {
      raw[i] = (byte) bytes[i];
    }
    return new String(raw, StandardCharsets.ISO_8859_1);
  }

  private static Nbt.Compound compound(Map<String, Nbt.Tag> entries) {
    var sorted = new TreeMap<String, Nbt.Tag>(CodePointOrder.INSTANCE);
    sorted.putAll(entries);
    return new Nbt.Compound(sorted);
  }

  private static Optional<Nbt.Compound> read(String text) {
    return PayloadText.read(text);
  }

  private static void invalid(String text) {
    assertEquals(Optional.empty(), read(text), text);
  }

  private static void valid(String text) {
    assertTrue(read(text).isPresent(), text);
  }

  @Test
  void aTextReadsAsTheTagsItWrites() {
    Nbt.Compound read =
        read("{\"a\":1b,\"b\":2s,\"c\":3,\"d\":4L,\"e\":\"x\",\"f\":[1,2],\"g\":{\"h\":1b},"
                + "\"i\":[B;1b,2b],\"j\":[I;],\"k\":[L;5L],\"l\":[]}")
            .orElseThrow();

    var expected = new TreeMap<String, Nbt.Tag>(CodePointOrder.INSTANCE);
    expected.put("a", new Nbt.Raw(1, latin(1)));
    expected.put("b", new Nbt.Raw(2, latin(0, 2)));
    expected.put("c", new Nbt.Raw(3, latin(0, 0, 0, 3)));
    expected.put("d", new Nbt.Raw(4, latin(0, 0, 0, 0, 0, 0, 0, 4)));
    expected.put("e", new Nbt.Raw(8, latin(0, 1, 'x')));
    expected.put(
        "f",
        new Nbt.Listed(
            3, List.of(new Nbt.Raw(3, latin(0, 0, 0, 1)), new Nbt.Raw(3, latin(0, 0, 0, 2)))));
    expected.put("g", compound(Map.of("h", new Nbt.Raw(1, latin(1)))));
    expected.put("i", new Nbt.Raw(7, latin(0, 0, 0, 2, 1, 2)));
    expected.put("j", new Nbt.Raw(11, latin(0, 0, 0, 0)));
    expected.put("k", new Nbt.Raw(12, latin(0, 0, 0, 1, 0, 0, 0, 0, 0, 0, 0, 5)));
    expected.put("l", new Nbt.Listed(0, List.of()));

    assertEquals(compound(expected), read);
  }

  @Test
  void anEntryTakesItsPlaceInCodePointOrderWhateverOrderTheTextWritesIt() {
    assertEquals(read("{\"a\":1b,\"b\":2b}"), read("{\"b\":2b,\"a\":1b}"));
    // A supplementary character orders after a character of the basic plane above it, as a code
    // point does and a UTF-16 order does not.
    List<String> names =
        List.copyOf(read("{\"\ud83d\ude00\":1b,\"\uff5e\":2b}").orElseThrow().entries().keySet());
    assertEquals(List.of("\uff5e", "\ud83d\ude00"), names);
  }

  @Test
  void theEndsOfTheFourRangesAreNumbersAndOneBeyondIsNot() {
    valid("{\"a\":127b,\"b\":-128b}");
    valid("{\"a\":32767s,\"b\":-32768s}");
    valid("{\"a\":2147483647,\"b\":-2147483648}");
    valid("{\"a\":9223372036854775807L,\"b\":-9223372036854775808L}");

    invalid("{\"a\":128b}");
    invalid("{\"a\":-129b}");
    invalid("{\"a\":32768s}");
    invalid("{\"a\":-32769s}");
    invalid("{\"a\":2147483648}");
    invalid("{\"a\":-2147483649}");
    invalid("{\"a\":9223372036854775808L}");
    invalid("{\"a\":-9223372036854775809L}");
    // An array's element is held to the range of its kind too.
    invalid("{\"a\":[B;128b]}");
    invalid("{\"a\":[I;2147483648]}");
    invalid("{\"a\":[L;9223372036854775808L]}");
  }

  @Test
  void aTextOutOfTheGrammarIsNotAPayloadText() {
    invalid("");
    invalid("{");
    invalid("{}x");
    invalid("[]");
    invalid("{\"a\":}");
    invalid("{\"a\":1,}");
    invalid("{\"a\" :1}");
    invalid("{\"a\": 1}");
    invalid("{ \"a\":1}");
    invalid("{a:1}");
    // A number: a leading zero, a negative zero, a sign but minus, a point, an exponent, a letter
    // that is no suffix and a digit outside ASCII.
    invalid("{\"a\":01}");
    invalid("{\"a\":00}");
    invalid("{\"a\":-0}");
    invalid("{\"a\":+1}");
    invalid("{\"a\":1.5}");
    invalid("{\"a\":1e5}");
    invalid("{\"a\":1f}");
    invalid("{\"a\":1B}");
    invalid("{\"a\":-}");
    invalid("{\"a\":\u0663}");
    invalid("{\"a\":1\u0663}");
    valid("{\"a\":0,\"b\":0b,\"c\":0L,\"d\":-1}");
    // A string: a raw control character, an escape but two, an unterminated string.
    invalid("{\"a\":\"\t\"}");
    invalid("{\"a\":\"\u0000\"}");
    // The last control character is U+001F, and the space after it is an ordinary one.
    invalid("{\"a\":\"\u001f\"}");
    invalid("{\"\u001f\":1b}");
    valid("{\"a\":\" \"}");
    invalid("{\"a\":\"\\n\"}");
    invalid("{\"a\":\"\\u0041\"}");
    invalid("{\"a\":\"x}");
    valid("{\"a\":\"\\\"\\\\\"}");
    // An array holds numbers of its kind alone.
    invalid("{\"a\":[B;1]}");
    invalid("{\"a\":[B;1s]}");
    invalid("{\"a\":[I;1b]}");
    invalid("{\"a\":[I;1L]}");
    invalid("{\"a\":[L;1]}");
    invalid("{\"a\":[X;1]}");
    invalid("{\"a\":[B;1b,]}");
  }

  @Test
  void aNameRepeatedInACompoundAtAnyDepthIsInvalid() {
    invalid("{\"a\":1b,\"a\":2b}");
    invalid("{\"a\":{\"b\":1b,\"b\":2b}}");
    invalid("{\"a\":[{\"b\":1b,\"b\":2b}]}");
    valid("{\"a\":{\"a\":1b},\"b\":{\"a\":1b}}");
  }

  @Test
  void aListHoldsOneTagTypeAndAListOfListsIsOneWhateverTheInnerTypes() {
    invalid("{\"a\":[1,\"x\"]}");
    invalid("{\"a\":[1,1b]}");
    invalid("{\"a\":[1,1L]}");
    invalid("{\"a\":[{},1]}");
    invalid("{\"a\":[[1],\"x\"]}");
    invalid("{\"a\":[[B;1b],[I;1]]}");
    valid("{\"a\":[[1],[\"x\"],[]]}");
    valid("{\"a\":[{\"b\":1b},{}]}");
  }

  @Test
  void aTextNestsAtMost32CompoundsListsAndArraysTheRootBeingTheFirst() {
    // Each repeat of this opens one compound, the first being the root.
    String open = "{\"a\":";
    valid(open.repeat(32) + "1b" + "}".repeat(32));
    invalid(open.repeat(33) + "1b" + "}".repeat(33));

    // A list and an array count as a level each.
    valid(open.repeat(31) + "[1]" + "}".repeat(31));
    invalid(open.repeat(32) + "[1]" + "}".repeat(32));
    valid(open.repeat(31) + "[B;1b]" + "}".repeat(31));
    invalid(open.repeat(32) + "[B;1b]" + "}".repeat(32));
    valid(open.repeat(30) + "[[]]" + "}".repeat(30));
    invalid(open.repeat(31) + "[[]]" + "}".repeat(31));
  }

  @Test
  void aStringAndANameOf65535BytesInModifiedUtf8AreTheMostAPayloadHolds() {
    String edge = "a".repeat(65_535);

    valid("{\"" + edge + "\":1b}");
    valid("{\"s\":\"" + edge + "\"}");
    invalid("{\"" + edge + "a\":1b}");
    invalid("{\"s\":\"" + edge + "a\"}");
    // Three bytes to the character, and a character of two bytes next to them.
    String triples = "\u20ac".repeat(21_845);
    valid("{\"s\":\"" + triples + "\"}");
    invalid("{\"s\":\"" + triples + "a\"}");
    String mixed = "\u20ac".repeat(21_844) + "\u00e9";
    valid("{\"s\":\"" + mixed + "a\"}");
    invalid("{\"s\":\"" + mixed + "aa\"}");
  }

  @Test
  void aSurrogateWithNoPartnerIsInvalidAndAPairIsAnotherCodePoint() {
    invalid("{\"s\":\"\ud800\"}");
    invalid("{\"s\":\"\udc00\"}");
    invalid("{\"s\":\"\udc00\ud800\"}");
    invalid("{\"\ud800\":1b}");
    invalid("{}\ud800");
    valid("{\"s\":\"\ud83d\ude00\"}");
    assertEquals(
        Optional.of(List.of("\ud83d\ude00")),
        read("{\"\ud83d\ude00\":1b}").map(root -> List.copyOf(root.entries().keySet())));
  }
}
