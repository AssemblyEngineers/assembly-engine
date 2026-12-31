package org.assemblyengine.engine.language.syntax;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

/// Checks syntax and canonical line breaks without loading a component.
class NestedBlocksSyntaxTest {
  private static Parser.Result parse(String text) {
    var decoded = Utf8.decode("design.ae", text.getBytes(StandardCharsets.UTF_8));
    return Parser.parse(assertInstanceOf(Utf8.Decoded.Valid.class, decoded).source());
  }

  private static String canonical(String text) {
    var result = parse(text);
    var tree = assertInstanceOf(Parser.Result.Matched.class, result, result.toString()).tree();
    return Canonical.of(tree);
  }

  @Test
  void countsIndentationAndBothWordsAtTheLineLimit() {
    String line = "  pulse high { label = \"" + "🎵".repeat(93) + "\" }";
    assertEquals(120, line.codePointCount(0, line.length()));
    String design = "sequence dawn {\n" + line + "\n}\n";
    assertEquals(design, canonical(design));
    assertEquals(
        "sequence dawn {\n  pulse high {\n    label = \"" + "🎵".repeat(94) + "\"\n  }\n}\n",
        canonical(design.replace("🎵\"", "🎵🎵\"")));
  }

  @Test
  void keepsCommentsWithTheirOwnBlockAndUsesOneSpaceBetweenFields() {
    String design =
        """
        sequence dawn {
          pulse high {
            # lead
            beats = 4
          }
          pulse low { beats = 3 mode = slow }
        }
        """;
    assertEquals(design, canonical(design.replace("beats = 3 mode", "beats = 3    mode")));
  }

  @Test
  void aNameFollowedByAnEqualsSignStillStartsAMember() {
    assertEquals(
        "sequence dawn {\n  pulse = high\n  beats = 4\n}\n",
        canonical("sequence dawn { pulse \n = high beats = 4 }"));
  }

  @Test
  void aBlockCannotBeAListItem() {
    assertInstanceOf(
        Parser.Result.Failed.class, parse("sequence dawn { steps = [pulse high {}] }"));
  }

  @Test
  void aNestedBodyCountsAsOneRecord() {
    String prefix = "sequence dawn { " + "pulse high { ".repeat(Parser.NESTING_LIMIT);
    assertInstanceOf(
        Parser.Result.Matched.class, parse(prefix + "}".repeat(Parser.NESTING_LIMIT + 1)));
    assertInstanceOf(
        Parser.Result.TooDeep.class,
        parse(prefix + "pulse low {}" + "}".repeat(Parser.NESTING_LIMIT + 1)));
  }
}
