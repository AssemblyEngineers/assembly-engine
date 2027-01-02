package org.assemblyengine.build.fixtures;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.assemblyengine.build.reference.Language;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/// The reader's handling of carriage returns, bytes that are not UTF-8 and design-file paths,
/// tested on the reader itself so a failure names the rule rather than a fixture. They run against
/// the checked-in grammar, as the fixtures do.
class LanguageTest {
  private static Language language;

  @BeforeAll
  static void readGrammar() throws IOException {
    Path repository = Path.of(System.getProperty("assembly.engineDir")).getParent();
    language = LspFixtures.language(repository);
  }

  @Test
  void formatsTheWrittenTemplateFixture() throws IOException {
    Path fixture =
        Path.of(
            System.getProperty("assembly.engineDir"),
            "conformance",
            "fixtures",
            "templates",
            "format");
    var reading = language.read("a.ae", Files.readAllBytes(fixture.resolve("written.txt")));
    assertEquals(List.of(), reading.findings());
    assertEquals(
        Files.readString(fixture.resolve("formatted.txt")), Language.canonical(reading.source()));
    assertEquals(
        Files.readString(fixture.resolve("formatted.txt")),
        TunedCanonical.canonical(reading.source()).text());
  }

  @Test
  void countsInputRecordsFromLevelOne() {
    for (String prefix : List.of("template glint dot(at = ", "glint amber = dot(at = ")) {
      String suffix = prefix.startsWith("template") ? ") {}" : ")";
      String limit = prefix + "{ n = ".repeat(64) + "1" + " }".repeat(64) + suffix;
      assertEquals(List.of(), language.read("a.ae", utf8(limit)).findings());
      String excess = prefix + "{ n = ".repeat(65) + "1" + " }".repeat(65) + suffix;
      int column = prefix.length() + 64 * "{ n = ".length() + 1;
      assertEquals(
          List.of(new Language.Syntax("a.ae", 1, column, "nested_too_deep")),
          language.read("a.ae", utf8(excess)).findings());
    }
  }

  @Test
  void keepsQualifiedNamesInDesignsOnly() {
    String text =
        "template glint dot(target = bay.blue) {\n  shade = $target\n}\n\n"
            + "glint bay.amber = dot(target = bay.green)\n";
    var reading = language.read("a.ae", utf8(text));
    assertEquals(List.of(), reading.findings());
    assertEquals(text, Language.canonical(reading.source()));
    assertEquals(text, TunedCanonical.canonical(reading.source()).text());
    assertEquals(1, language.read("assembly.ae", utf8("glint bay.amber {}")).findings().size());
    assertEquals(
        1, language.read("sample.aekit", utf8("glint a { n = bay.blue }")).findings().size());
    assertEquals(1, language.read("a.ae", utf8("glint a { pulse bay.high {} }")).findings().size());
  }

  @Test
  void countsTheCommaAtTheExactLineLimit() {
    String name = "a".repeat(106);
    String first = name + " = [1, 2, 3]";
    String expected = "glint amber = dot(\n  " + first + "\n)\n";
    var last = language.read("a.ae", utf8("glint amber = dot(" + first + ")"));
    assertEquals(expected, Language.canonical(last.source()));
    var followed = language.read("a.ae", utf8("glint amber = dot(" + first + ", n = 2)"));
    assertEquals(
        "glint amber = dot(\n  " + name + " = [\n    1,\n    2,\n    3\n  ],\n  n = 2\n)\n",
        Language.canonical(followed.source()));
  }

  @Test
  void accountsForTheCommaAndOnlyTheLastHeaderLineWhenWrapping() {
    String name = "a".repeat(107);
    String text = "chime dawn { pulse high = note(" + name + " = [1,2,3], n = 2) { count = 4 } }";
    String expected =
        "chime dawn {\n  pulse high = note(\n    "
            + name
            + " = [\n      1,\n      2,\n      3\n    ],\n    n = 2\n  ) { count = 4 }\n}\n";
    var reading = language.read("a.ae", utf8(text));
    assertEquals(List.of(), reading.findings());
    assertEquals(expected, Language.canonical(reading.source()));
    assertEquals(expected, TunedCanonical.canonical(reading.source()).text());
  }

  @Test
  void nestedBlocksKeepTheirHeadersAndFitShortBodiesOnOneLine() throws IOException {
    Path fixture =
        Path.of(
            System.getProperty("assembly.engineDir"), "conformance", "fixtures", "nested-blocks");
    Language.Reading reading =
        language.read("nested.ae", Files.readAllBytes(fixture.resolve("nested.ae")));

    assertEquals(List.of(), reading.findings());
    String expected = Files.readString(fixture.resolve("canonical.ae"));
    assertEquals(expected, Language.canonical(reading.source()));
    assertEquals(expected, TunedCanonical.canonical(reading.source()).text());
  }

  @Test
  void nestedNumbersUseTheirReducedSpelling() {
    var reading = language.read("a.ae", utf8("sequence dawn { pulse high { ratio = 2/4 } }"));
    assertEquals(List.of(), reading.findings());
    String expected = "sequence dawn {\n  pulse high { ratio = 1/2 }\n}\n";
    assertEquals(expected, Language.canonical(reading.source()));
    assertEquals(expected, TunedCanonical.canonical(reading.source()).text());
  }

  @Test
  void aCarriageReturnBeforeALineFeedEndsALineAndCanonicalFormDropsIt() {
    Language.Reading reading = language.read("a.ae", utf8("cells a {\r\n  # note\r\n}\r\n"));

    assertEquals(List.of(), reading.findings());
    assertEquals("cells a {\n  # note\n}\n", Language.canonical(reading.source()));
  }

  @Test
  void aCarriageReturnIsAColumnOfItsOwnAndALoneOneIsRefused() {
    Language.Reading reading = language.read("a.ae", utf8("cells a {\r\n  b = 1\r\r\n}\n"));

    assertEquals(
        List.of(new Language.Syntax("a.ae", 2, 9, "unexpected_character")), reading.findings());
  }

  @Test
  void aByteThatIsNotUtf8IsPlacedAfterTheCharactersBeforeIt() {
    var findings = new ArrayList<Language.Syntax>();

    Language.Reading first = language.read("a.ae", bytes(utf8("cells a {}\n# é"), 0xFF, '\n'));
    findings.addAll(first.findings());
    findings.addAll(language.read("b.ae", bytes(utf8("cells b {}\n#"), 0xE2, 0x82)).findings());

    assertEquals(
        "cells a {}\n# é", new String(first.source().text(), 0, first.source().text().length));
    assertTrue(first.source().tree().isEmpty());
    assertEquals(
        List.of(
            new Language.Syntax("a.ae", 2, 4, "invalid_encoding"),
            new Language.Syntax("b.ae", 2, 2, "invalid_encoding")),
        findings);
  }

  @Test
  void aFileThatIsNotUtf8GetsNoOtherFinding() {
    Language.Reading reading =
        language.read("a.ae", bytes(utf8("cells a { b = 99999999999999999999 }\n'"), 0xC0));

    assertEquals(
        List.of(new Language.Syntax("a.ae", 2, 2, "invalid_encoding")), reading.findings());
  }

  @Test
  void theDesignFilesSkipTheSiteFileDataAndDotDirectories() {
    List<String> paths =
        List.of(
            "z/site.ae",
            "notes.txt",
            "plots/.y/e.ae",
            ".x/d.ae",
            "plots/data/c.ae",
            "data/b.ae",
            "a.ae",
            "._a.ae",
            "site.ae");

    // A dot file is a design file: only a dot directory is skipped.
    assertEquals(
        List.of("site.ae", "._a.ae", "a.ae", "plots/data/c.ae", "z/site.ae"),
        Language.files(paths));
  }

  @Test
  void anIntegerAtEachEndOfTheRangeIsAccepted() {
    Language.Reading reading =
        language.read(
            "a.ae", utf8("cells a {\n  b = [9223372036854775807, -9223372036854775808]\n}\n"));

    assertTrue(reading.findings().isEmpty(), reading.findings().toString());
  }

  @Test
  void multipleOutOfRangeIntegersKeepTheirTreeAndFindingOrder() {
    Language.Reading reading =
        language.read(
            "a.ae", utf8("cells a {\n  b = [9223372036854775808, -9223372036854775809]\n}\n"));

    assertTrue(reading.source().tree().isPresent());
    assertEquals(
        List.of(
            new Language.Syntax("a.ae", 2, 8, "integer_out_of_range"),
            new Language.Syntax("a.ae", 2, 29, "integer_out_of_range")),
        reading.findings());
  }

  @Test
  void theSixtyFifthListOrRecordInsideOneAnotherIsTooDeep() {
    String open = "cells a { b = " + "{ c = ".repeat(63);
    String shut = " }".repeat(64);

    Language.Reading held = language.read("a.ae", utf8(open + "{ s = \"{[\" }" + shut));
    Language.Reading deep = language.read("a.ae", utf8(open + "{ c = [1] }" + shut));
    Language.Reading unreadable = language.read("a.ae", utf8("cells a {\n  b 1\n}\n" + open));

    assertEquals(List.of(), held.findings());
    assertEquals(
        List.of(new Language.Syntax("a.ae", 1, open.length() + 7, "nested_too_deep")),
        deep.findings());
    assertTrue(deep.source().tree().isEmpty());
    assertEquals(
        List.of(new Language.Syntax("a.ae", 2, 5, "unexpected_character")), unreadable.findings());
  }

  private static byte[] utf8(String text) {
    return text.getBytes(StandardCharsets.UTF_8);
  }

  private static byte[] bytes(byte[] start, int... more) {
    var out = new ByteArrayOutputStream();
    out.writeBytes(start);
    for (int b : more) {
      out.write(b);
    }

    return out.toByteArray();
  }
}
