package org.assemblyengine.build.reference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;

/// The lines `ReferenceJson` gives its values and its refusals, which the finding-catalog check
/// reports its findings at, and the nesting limit and the order of the stages it refuses at.
class ReferenceJsonTest {
  @Test
  void valuesKeepTheLineTheyStartOn() throws ReferenceJson.Refused {
    var object =
        (ReferenceJson.JsonObject)
            parse(
                "{\n  \"a\": [\n    1,\n\n    \"\\u00e9\\n\"],\n  \"b\": {\"c\": true, \"d\": null}\n}\n");

    assertEquals(1, object.line());
    assertEquals(
        List.of("a", "b"), object.members().stream().map(ReferenceJson.Member::key).toList());
    var array = (ReferenceJson.JsonArray) object.members().get(0).value();
    assertEquals(2, array.line());
    assertEquals(List.of(3, 5), array.elements().stream().map(ReferenceJson.Json::line).toList());
    assertEquals("é\n", ((ReferenceJson.Text) array.elements().get(1)).chars());
    assertEquals(6, object.members().get(1).value().line());
  }

  @Test
  void onlyALineFeedEndsALine() throws ReferenceJson.Refused {
    var array = (ReferenceJson.JsonArray) parse("[\r\n1,\r2,\r\n\r3]");

    assertEquals(
        List.of(2, 2, 3), array.elements().stream().map(ReferenceJson.Json::line).toList());
    assertRefused(ReferenceJson.Stage.JSON, 2, bytes("[\r\n1,\r\r2 3]"));
  }

  @Test
  void aRefusalKeepsTheLineOfItsProblem() {
    assertRefused(
        ReferenceJson.Stage.UTF_8, 3, new byte[] {'[', '\n', '1', ',', '\n', (byte) 0xff, ']'});
    // The line is that of the first bad byte, not of the end of the bytes.
    assertRefused(
        ReferenceJson.Stage.UTF_8, 2, new byte[] {'[', '\n', (byte) 0xff, '\n', '1', '\n', ']'});
    // The line counts bytes, not decoded characters, before the bad byte.
    assertRefused(
        ReferenceJson.Stage.UTF_8,
        2,
        new byte[] {'[', '"', (byte) 0xc3, (byte) 0xa9, '"', ',', '\n', (byte) 0xff, '\n', ']'});
    assertRefused(ReferenceJson.Stage.VALUE, 3, bytes("[\n1,\n\"\\ud800\"\n]"));
    assertRefused(ReferenceJson.Stage.VALUE, 2, bytes("{\n\"\\udc00\": 1\n}"));
    // The refusal is at the container that opens past the limit, the 513th, on line 3.
    assertRefused(ReferenceJson.Stage.VALUE, 3, bytes("\n[\n" + "[".repeat(512) + "]".repeat(513)));
    assertRefused(ReferenceJson.Stage.JSON, 3, bytes("{\n  \"a\": 1,\n  \"b\" 2\n}"));
    assertRefused(ReferenceJson.Stage.JSON, 2, bytes("[\n\"a\tb\"]"));
    assertRefused(ReferenceJson.Stage.VALUE, 3, bytes("{\n  \"a\": 1,\n  \"a\": 2\n}"));
    assertRefused(ReferenceJson.Stage.VALUE, 2, bytes("[0,\n1.5]"));
    assertRefused(ReferenceJson.Stage.VALUE, 2, bytes("{\"a\":\n1.5}"));
  }

  @Test
  void anyValueReadingKeepsWhatTheValueRulesRefuse() throws ReferenceJson.Refused {
    // The object is 1 deep and the 511 arrays in it make 512, the limit.
    var object =
        (ReferenceJson.JsonObject)
            ReferenceJson.parseAny(
                bytes(
                    "{\"a\":[22.5,-0,1e2],\"\\ud800\":1,\"a\":"
                        + "[".repeat(511)
                        + "]".repeat(511)
                        + "}"));

    assertEquals(
        List.of("a", "\ud800", "a"),
        object.members().stream().map(ReferenceJson.Member::key).toList());
    var numbers = (ReferenceJson.JsonArray) object.members().getFirst().value();
    assertEquals(
        List.of("22.5", "-0", "1e2"),
        numbers.elements().stream().map(n -> ((ReferenceJson.Numeral) n).lexeme()).toList());
  }

  @Test
  void anyValueReadingRefusesDeepNestingAndAByteOrderMark() {
    var deep =
        assertThrows(
            ReferenceJson.Refused.class,
            () ->
                ReferenceJson.parseAny(bytes("{\"a\":" + "[".repeat(512) + "]".repeat(512) + "}")));
    var marked =
        assertThrows(ReferenceJson.Refused.class, () -> ReferenceJson.parseAny(bytes("\uFEFF{}")));

    assertEquals(ReferenceJson.Stage.VALUE, deep.stage(), deep.getMessage());
    assertEquals(ReferenceJson.Stage.JSON, marked.stage(), marked.getMessage());
  }

  @Test
  void nestingToTheLimitIsReadAndOneDeeperIsRefused() throws ReferenceJson.Refused {
    for (String[] pair :
        new String[][] {{"[", "]", "[]", ","}, {"{\"a\":", "}", "{}", ",\"b\":"}}) {
      // The innermost container is empty and 1 deep, so each wrapper around it adds 1.
      String atLimit = pair[0].repeat(511) + pair[2] + pair[1].repeat(511);
      String pastLimit = pair[0].repeat(512) + pair[2] + pair[1].repeat(512);
      // Two siblings of 511 each make 512 together: the depth of one is not carried to the next.
      String side = pair[0].repeat(510) + pair[2] + pair[1].repeat(510);
      String siblings = pair[0] + side + pair[3] + side + pair[1];

      assertEquals(
          atLimit.length(), ReferenceJson.write(ReferenceJson.parse(bytes(atLimit))).length);
      ReferenceJson.parseAny(bytes(atLimit));
      assertEquals(
          siblings.length(), ReferenceJson.write(ReferenceJson.parse(bytes(siblings))).length);
      ReferenceJson.parseAny(bytes(siblings));

      assertRefused(ReferenceJson.Stage.VALUE, 1, bytes(pastLimit));
      var any =
          assertThrows(ReferenceJson.Refused.class, () -> ReferenceJson.parseAny(bytes(pastLimit)));
      assertEquals(ReferenceJson.Stage.VALUE, any.stage(), any.getMessage());
    }
  }

  @Test
  void nestingPastTheLimitIsRefusedAtJsonWhenTheTextIsNotJson() {
    String deepArrays = "[".repeat(513);
    String deepObjects = "{\"a\":".repeat(513);
    // A text is refused at the first stage that refuses it, and json comes before value, so these
    // are refused at json wherever the fault lies after the 513th opener.
    var texts =
        List.of(
            deepArrays + "]".repeat(513) + ",",
            deepArrays,
            deepArrays + "1,]]",
            deepArrays + "[1 2]" + "]".repeat(513),
            deepObjects + "{}" + "}".repeat(513) + "x",
            deepObjects + "{1}" + "}".repeat(513),
            deepObjects + "{\"b\" 1}" + "}".repeat(513),
            deepObjects + "tru" + "}".repeat(513),
            deepArrays + "\"a\tb\"" + "]".repeat(513));

    for (String text : texts) {
      assertRefusedBoth(ReferenceJson.Stage.JSON, bytes(text));
    }
    // The line is that of the fault, counted as the parser counts it.
    assertRefused(ReferenceJson.Stage.JSON, 3, bytes(deepArrays + "\n" + "]".repeat(513) + "\n,"));
    // A line feed before the 513th opener is counted once, not again when the text is read for
    // json.
    assertRefused(ReferenceJson.Stage.JSON, 3, bytes("\n" + deepArrays + "]".repeat(513) + "\n,"));
  }

  @Test
  void nestingPastTheLimitIsRefusedAtValueWhenTheTextIsJson() {
    // Members, strings, numbers and whitespace after the 513th opener are all read as JSON.
    String rest = "[1, \"x\\n\", true, null, {}, [], {\"k\": [-2], \"m\": 0}]";
    String text = "[".repeat(512) + "\n" + rest + "\n" + "]".repeat(512);

    assertRefused(ReferenceJson.Stage.VALUE, 2, bytes(text));
    assertRefused(ReferenceJson.Stage.VALUE, 1, bytes("[".repeat(513) + "]".repeat(513)));
    assertRefusedBoth(ReferenceJson.Stage.VALUE, bytes(text));
  }

  @Test
  void nestingFarPastTheLimitIsRefusedWithoutOverflowingTheStack() {
    // Far deeper than any stack holds, so a parser that recurses before it counts overflows first.
    int levels = 1_000_000;
    for (String[] pair : new String[][] {{"[", "]", "[]"}, {"{\"a\":", "}", "{}"}}) {
      String text = pair[0].repeat(levels - 1) + pair[2] + pair[1].repeat(levels - 1);

      assertRefusedBoth(ReferenceJson.Stage.VALUE, bytes(text));

      // The check that the rest is a JSON text does not recurse either.
      assertRefusedBoth(ReferenceJson.Stage.JSON, bytes(text + ","));
    }
  }

  @Test
  void aCanonicalRefusalIsOnTheFirstLine() {
    var refused =
        assertThrows(ReferenceJson.Refused.class, () -> ReferenceJson.read(bytes("[1,\n2]")));

    assertEquals(ReferenceJson.Stage.CANONICAL, refused.stage());
    assertEquals(1, refused.line());
  }

  // A refusal both readers of a JSON text give at the same stage, since they share the nesting
  // limit.
  private static void assertRefusedBoth(ReferenceJson.Stage stage, byte[] bytes) {
    var parsed = assertThrows(ReferenceJson.Refused.class, () -> ReferenceJson.parse(bytes));
    var parsedAny = assertThrows(ReferenceJson.Refused.class, () -> ReferenceJson.parseAny(bytes));

    assertEquals(stage, parsed.stage(), parsed.getMessage());
    assertEquals(stage, parsedAny.stage(), parsedAny.getMessage());
  }

  private static void assertRefused(ReferenceJson.Stage stage, int line, byte[] bytes) {
    var refused = assertThrows(ReferenceJson.Refused.class, () -> ReferenceJson.parse(bytes));

    assertEquals(stage, refused.stage(), refused.getMessage());
    assertEquals(line, refused.line(), refused.getMessage());
  }

  private static ReferenceJson.Json parse(String text) throws ReferenceJson.Refused {
    return ReferenceJson.parse(bytes(text));
  }

  private static byte[] bytes(String text) {
    return text.getBytes(StandardCharsets.UTF_8);
  }
}
