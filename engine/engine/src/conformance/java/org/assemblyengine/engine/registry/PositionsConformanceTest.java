package org.assemblyengine.engine.registry;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.language.CanonicalText;
import org.assemblyengine.engine.language.Formatter;
import org.assemblyengine.engine.language.Kinds;
import org.assemblyengine.engine.language.Site;
import org.assemblyengine.engine.language.TestSites;
import org.assemblyengine.engine.plan.core.TestBlocks;
import org.assemblyengine.engine.plan.element.ElementBlock;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;

/// Runs every position fixture against the production language and extension paths.
class PositionsConformanceTest {
  private static final Path FIXTURES =
      Path.of(System.getProperty("assembly.fixtureRoot"), "positions");
  private static final Name VALUE = new Name("value");
  private static final String SITE =
      "site example { language = 1 dimension = \"minecraft:overworld\" "
          + "bounds = { min = [0, 0, 0] max = [10, 10, 10] } uses = [\"fixture\"] }\n";

  @TestFactory
  Stream<DynamicTest> values() throws IOException {
    List<String> lines = Files.readAllLines(FIXTURES.resolve("cases.txt"), StandardCharsets.UTF_8);
    assertFalse(lines.isEmpty(), "the position fixtures are empty");
    return lines.stream().map(line -> dynamicTest(line, () -> valueCase(line.split("\\|", -1))));
  }

  @TestFactory
  Stream<DynamicTest> accessors() throws IOException {
    List<String> lines = Files.readAllLines(FIXTURES.resolve("api.txt"), StandardCharsets.UTF_8);
    assertFalse(lines.isEmpty(), "the position API fixtures are empty");
    return lines.stream().map(line -> dynamicTest(line, () -> apiCase(line.split("\\|", -1))));
  }

  private static void valueCase(String[] fields) {
    String source = source(fields[2]);
    List<Finding> findings = TestSites.check(files(source), kinds(fields[1]));
    assertEquals(fields[3], findings.isEmpty() ? "valid" : entries(findings));

    Outcome<CanonicalText> formatted = Formatter.format("case.ae", bytes(source));
    if (fields[4].equals("-")) {
      assertInstanceOf(Outcome.Refused.class, formatted);
    } else {
      String expected = "route example {\n  value = " + unescaped(fields[4]) + "\n}\n";
      String canonical =
          ((CanonicalText) assertInstanceOf(Outcome.Done.class, formatted).value()).text();
      assertEquals(expected, canonical);
      assertEquals(
          expected,
          ((CanonicalText)
                  assertInstanceOf(
                          Outcome.Done.class, Formatter.format("case.ae", bytes(canonical)))
                      .value())
              .text());
    }
  }

  /// `\n` stands for a line feed and `\\` for a backslash, read left to right, so a backslash
  /// followed by an `n` in a canonical value is written `\\n`. Any other backslash is no escape of
  /// the format, so a fixture that holds one is refused rather than read as a literal.
  private static String unescaped(String field) {
    var out = new StringBuilder();
    for (int i = 0; i < field.length(); i++) {
      char c = field.charAt(i);
      if (c != '\\') {
        out.append(c);
        continue;
      }

      boolean escape = i + 1 < field.length() && "n\\".indexOf(field.charAt(i + 1)) >= 0;
      if (!escape) {
        throw new IllegalArgumentException("not an escape of the fixture format: " + field);
      }
      out.append(field.charAt(++i) == 'n' ? '\n' : '\\');
    }
    return out.toString();
  }

  @Test
  void aBackslashThatIsNoEscapeOfTheFormatIsRefused() {
    assertEquals("a\nb\\n", unescaped("a\\nb\\\\n"));
    assertThrows(IllegalArgumentException.class, () -> unescaped("a\\qb"));
    assertThrows(IllegalArgumentException.class, () -> unescaped("ab\\"));
  }

  private static void apiCase(String[] fields) {
    Member.Type type = Member.Type.valueOf(fields[2].toUpperCase(java.util.Locale.ROOT));
    var member = new Member(VALUE, type);
    if (fields[1].equals("feature")) {
      var recorder = new Recorder("fixture");
      recorder.elementKind(
          new ElementKind(
              new Name("route"), List.of(), List.of(member), List.of(), _ -> List.of()));
      assertEquals("AE8008 " + recorder.refused().iterator().next().cause().text(), fields[5]);
      return;
    }

    Site site =
        (Site)
            assertInstanceOf(
                    Outcome.Done.class,
                    TestSites.compile(files(source(fields[4])), kinds(fields[2])))
                .value();
    var element = TestBlocks.ofRule(site.extensions().getFirst(), List.of(member), Map.of());
    Name name =
        switch (fields[3]) {
          case "null" -> null;
          case "missing" -> new Name("missing");
          default -> VALUE;
        };
    if (fields[5].equals("NullPointerException")) {
      assertThrows(NullPointerException.class, () -> element.positions(name));
    } else if (fields[5].equals("IllegalArgumentException")) {
      assertThrows(IllegalArgumentException.class, () -> access(element, fields[1], name));
    } else if (fields[5].equals("UnsupportedOperationException")) {
      assertThrows(UnsupportedOperationException.class, () -> element.positions(name).clear());
    } else {
      String actual =
          element.positions(name).stream()
              .map(p -> "[" + p.x() + ", " + p.y() + ", " + p.z() + "]")
              .collect(java.util.stream.Collectors.joining(", ", "[", "]"));
      assertEquals(fields[5], actual);
    }
  }

  private static void access(ElementBlock element, String operation, Name name) {
    switch (operation) {
      case "positions" -> element.positions(name);
      case "integer" -> element.integer(name);
      case "box" -> element.box(name);
      case "resourceId" -> element.resourceId(name);
      case "dataFile" -> element.dataFile(name);
      case "element" -> element.element(name);
      default -> throw new IllegalArgumentException(operation);
    }
  }

  private static String entries(List<Finding> findings) {
    return findings.stream()
        .map(f -> {
          var place = (Place.Position) f.place();
          return f.code().text()
              + " "
              + f.cause().text()
              + " "
              + place.path()
              + " "
              + place.line()
              + ":"
              + place.column();
        })
        .collect(java.util.stream.Collectors.joining("; "));
  }

  private static Kinds kinds(String type) {
    return TestSites.kinds(
        Map.of(
            "fixture",
            Map.of(
                "route",
                Map.of("value", Kinds.Type.valueOf(type.toUpperCase(java.util.Locale.ROOT))))));
  }

  private static Map<String, byte[]> files(String source) {
    return Map.of("site.ae", bytes(SITE), "case.ae", bytes(source));
  }

  private static String source(String value) {
    return "route example { value = " + value + " }\n";
  }

  private static byte[] bytes(String text) {
    return text.getBytes(StandardCharsets.UTF_8);
  }
}
