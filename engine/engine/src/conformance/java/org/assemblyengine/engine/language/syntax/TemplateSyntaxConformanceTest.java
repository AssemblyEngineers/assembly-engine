package org.assemblyengine.engine.language.syntax;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.language.CanonicalText;
import org.assemblyengine.engine.language.Formatter;
import org.assemblyengine.engine.language.Parsed;
import org.assemblyengine.engine.language.SourceReader;
import org.assemblyengine.engine.language.syntax.Syntax.Block;
import org.assemblyengine.engine.language.syntax.Syntax.Each;
import org.assemblyengine.engine.language.syntax.Syntax.Member;
import org.assemblyengine.engine.language.syntax.Syntax.Placeholder;
import org.junit.jupiter.api.Test;

/// Check template parsing, token positions, formatting and canonical text against written fixtures.
class TemplateSyntaxConformanceTest {
  private static final Path FIXTURES =
      Path.of(System.getProperty("assembly.fixtureRoot"), "templates");

  @Test
  void formatsWrittenDefinitionsAndCallsTwice() throws IOException {
    String expected = fixture("format/formatted");
    assertEquals(expected, format(fixture("format/written")));
    assertEquals(expected, format(expected));
    for (String path : List.of("nested", "positions", "compatibility", "named/nested")) {
      String written = format(fixture(path + "/written"));
      assertEquals(written, format(written), path);
    }
  }

  @Test
  void distinguishesTheKindAndMemberFromTheNewForms() throws IOException {
    List<Block> blocks = blocks(fixture("compatibility/written"));
    Block ordinary = blocks.getFirst();
    assertEquals("template", ordinary.type().text());
    assertTrue(ordinary.declaration().isEmpty());
    assertTrue(ordinary.call().isEmpty());
    assertEquals("each", member(ordinary, 0).name().text());
    assertEquals("template", member(ordinary, 1).name().text());
    assertTrue(blocks.get(1).declaration().orElseThrow().parameters().isPresent());
    assertTrue(blocks.get(2).call().orElseThrow().parameters().isEmpty());
    assertFalse(blocks.get(2).hasBody());
    assertTrue(blocks.get(3).hasBody());
    assertTrue(blocks.get(3).call().orElseThrow().parameters().isPresent());
  }

  @Test
  void keepsTheSourceOfAForwardedInputAndTheEndOfABodylessCall() throws IOException {
    String text = "# 😀\n" + fixture("files/definitions") + fixture("files/written");
    List<Block> blocks = blocks(text);
    Block definition = blocks.getFirst();
    assertEquals(4, definition.declaration().orElseThrow().keyword().offset());
    assertEquals("wash", definition.name().text());
    var call = definition.call().orElseThrow();
    assertEquals("std_ink", call.name().text());
    var input = call.parameters().orElseThrow().items().getFirst();
    assertEquals(new Placeholder(text.indexOf("$n") - 1, "n"), input.value().orElseThrow());
    assertEquals(text.codePointCount(0, text.indexOf(")\n") + 1), blocks.get(1).end());
    assertEquals(text.stripTrailing().length() - 1, blocks.get(2).end());
  }

  @Test
  void retainsAnExplicitRowAndAnOrdinaryMemberInItsBody() throws IOException {
    String text = Files.readAllLines(FIXTURES.resolve("named/errors/written.txt")).get(1);
    Block instance = blocks(text).getLast();
    var row = assertInstanceOf(Each.class, instance.body().entries().getFirst());
    assertEquals(text.indexOf("each west"), row.keyword().offset());
    assertEquals("west", row.name().text());
    var member = assertInstanceOf(Member.class, row.body().entries().getFirst());
    assertEquals("each", member.name().text());
    assertEquals(text.indexOf('}', row.keyword().offset()) + 1, row.end());
  }

  @Test
  void preservesCommentsAndBreaksLongArgumentLists() {
    String written = "template tint = ink( # before\n n = 2 # after\n , m = 3 )";
    assertEquals(
        "template tint = ink(\n  # before\n  n = 2,\n  # after\n  m = 3\n)\n", format(written));
    String value = "a".repeat(110);
    String longCall = "template tint = ink(n = " + value + ", m = 3)";
    assertEquals("template tint = ink(\n  n = " + value + ",\n  m = 3\n)\n", format(longCall));
  }

  @Test
  void rejectsIncompleteCallsAndSubstitutionsOutsideWholeValues() throws IOException {
    String unfinished = fixture("completion/written");
    assertEquals(unfinished.length(), failure(unfinished));
    for (String text :
        List.of(
            "template tint = ink(n = 1,)",
            "template tint = ink(n)",
            "template template ink(n,) {}",
            "template template ink(n = $n) {}",
            "template template ink(n) { each = $ n }",
            "template template ink(n) { each = 1$n }",
            "template template ink(n) { $n = 1 }",
            "template tint = ink(n = $n)",
            "template tint { each = [$n] }",
            "template tint { template template ink {} }")) {
      failure(text);
    }
    assertEquals(
        "template tint {\n  each = \"$n\"\n}\n", format("template tint { each = \"$n\" }"));
  }

  @Test
  void countsTheFirstRecordInAnInputAsLevelOne() {
    for (String prefix : List.of("template glint dot(at = ", "glint amber = dot(at = ")) {
      String suffix = prefix.startsWith("template") ? ") {}" : ")";
      String limit = prefix + "{ n = ".repeat(64) + "1" + " }".repeat(64) + suffix;
      assertEquals(format(limit), format(format(limit)));
      String excess = prefix + "{ n = ".repeat(65) + "1" + " }".repeat(65) + suffix;
      var source = Utf8.decode("a.ae", bytes(excess)).source();
      var deep = assertInstanceOf(Parser.Result.TooDeep.class, Parser.parseDesign(source));
      assertEquals(prefix.length() + 64 * "{ n = ".length(), deep.offset());
    }
  }

  @Test
  void keepsQualifiedInstanceNamesAndInputsWhole() {
    String text =
        "template glint dot(target = bay.blue) { shade = $target }\n"
            + "glint bay.amber = dot(target = bay.green)";
    assertEquals("bay.amber", blocks(text).getLast().name().text());
    assertTrue(format(text).contains("target = bay.blue"));
    assertTrue(format(text).contains("target = bay.green"));
    failure("glint amber { pulse bay.high = note }");
    failure("glint amber = dot(target = bay.green.extra)");
  }

  @Test
  void leavesBadPositionItemsForBindingOnlyInInputs() throws IOException {
    String text = Files.readAllLines(FIXTURES.resolve("diagnostics/written.txt")).get(18);
    assertTrue(format(text).contains("at = [1, 2.5, 3]"));
    String box = Files.readAllLines(FIXTURES.resolve("boxes/written.txt")).get(8);
    assertEquals(box.indexOf('.'), failure(box));
    failure("glint amber { points = [1, 2.5, 3] }");
    failure("template glint dot(n) { points = [1, 2.5, $n] }");
    failure("template glint dot(n = [1, $n, 3]) {}");
  }

  @Test
  void headersAndKitsUseTheOrdinaryGrammar() {
    for (String text :
        List.of("template tint = ink", "template template ink {}", "template tint { each = $n }")) {
      assertInstanceOf(Outcome.Refused.class, SourceReader.read("assembly.ae", bytes(text)));
      assertInstanceOf(Outcome.Refused.class, Formatter.format("sample.aekit", bytes(text)));
    }
  }

  @Test
  void checksNumbersInDefaultsAndArguments() {
    String text = "template template ink(n = 1/0) {} template tint = ink(n = 9223372036854775808)";
    var refused =
        assertInstanceOf(Outcome.Refused.class, SourceReader.readDesign("a.ae", bytes(text)));
    assertEquals(2, refused.findings().size());
  }

  private static String fixture(String path) throws IOException {
    return Files.readString(FIXTURES.resolve(path + ".txt"));
  }

  private static byte[] bytes(String text) {
    return text.getBytes(StandardCharsets.UTF_8);
  }

  private static String format(String text) {
    var done = assertInstanceOf(Outcome.Done.class, Formatter.formatDesign("a.ae", bytes(text)));
    return assertInstanceOf(CanonicalText.class, done.value()).text();
  }

  private static List<Block> blocks(String text) {
    var done = assertInstanceOf(Outcome.Done.class, SourceReader.readDesign("a.ae", bytes(text)));
    return assertInstanceOf(Parsed.class, done.value()).tree().items().stream()
        .filter(Block.class::isInstance)
        .map(Block.class::cast)
        .toList();
  }

  private static Member member(Block block, int index) {
    return assertInstanceOf(Member.class, block.body().entries().get(index));
  }

  private static int failure(String text) {
    var source = Utf8.decode("a.ae", bytes(text)).source();
    return assertInstanceOf(Parser.Result.Failed.class, Parser.parseDesign(source), text).offset();
  }
}
