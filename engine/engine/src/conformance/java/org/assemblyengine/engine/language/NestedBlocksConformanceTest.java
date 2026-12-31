package org.assemblyengine.engine.language;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.NestedBlock;
import org.junit.jupiter.api.Test;

/// The nested spelling keeps its own layout, while the equivalent rows stay a list.
class NestedBlocksConformanceTest {
  private static final Path FIXTURES =
      Path.of(System.getProperty("assembly.fixtureRoot"), "nested-blocks");
  private static final String COMPONENT = "example.pulses";
  private static final Name SCOPE = new Name("tempo");
  private static final Name PULSE = new Name("pulse");
  private static final NestedBlock BLOCK =
      new NestedBlock(
          new Name("sequence"),
          new Name("steps"),
          PULSE,
          new Name("key"),
          true,
          Map.of(PULSE, new Name("parent")));
  private static final Kinds.Declared STEPS =
      new Kinds.Declared(
          Kinds.Type.RECORDS,
          false,
          List.of(),
          List.of(
              field(Member.definesName(new Name("key"), SCOPE)),
              field(Member.optional(Member.refersToName(new Name("parent"), SCOPE))),
              new Kinds.Field("beats", Kinds.Type.INTEGER, List.of())),
          false);
  private static final Kinds KINDS =
      new Kinds(
          Map.of(COMPONENT, Map.of("sequence", Map.of("steps", STEPS))),
          Map.of(),
          Map.of(),
          Map.of(),
          Map.of(),
          Map.of(COMPONENT, List.of(BLOCK)));

  private static Kinds.Field field(Member declaration) {
    return new Kinds.Field(
        declaration.name().text(),
        Kinds.Type.NAME,
        declaration.presence() == Member.Presence.OPTIONAL,
        List.of(),
        declaration.names());
  }

  private static Map<String, byte[]> files(byte[] design) {
    String site =
        "site test { language = 1 dimension = \"minecraft:overworld\" "
            + "bounds = { min = [0, 0, 0] max = [9, 9, 9] } uses = [\"example.pulses\"] }";
    return Map.of("site.ae", site.getBytes(StandardCharsets.UTF_8), "design.ae", design);
  }

  private static Site.Extension element(byte[] design) {
    var result = TestSites.compile(files(design), KINDS);
    var site = (Site) assertInstanceOf(Outcome.Done.class, result, result.toString()).value();
    return site.extensions().getFirst();
  }

  private static byte[] fixture(String name) throws IOException {
    return Files.readAllBytes(FIXTURES.resolve(name));
  }

  private static byte[] format(byte[] input) {
    var result = Formatter.formatDesign("design.ae", input);
    return ((CanonicalText) assertInstanceOf(Outcome.Done.class, result, result.toString()).value())
        .bytes();
  }

  @Test
  void formatsParentsAndLeavesWithoutFlattening() throws IOException {
    byte[] canonical = fixture("canonical.ae");
    assertArrayEquals(canonical, format(fixture("nested.ae")));
    assertArrayEquals(canonical, format(canonical));
  }

  @Test
  void preservesTheFlatSpelling() throws IOException {
    byte[] flat = fixture("flat.ae");
    assertArrayEquals(flat, format(flat));
  }

  @Test
  void expandedRowsAndSolverTextsMatchTheFlatSpelling() throws IOException {
    var flat = element(fixture("flat.ae"));
    var nested = element(fixture("canonical.ae"));
    assertEquals(flat.members(), nested.members());
    assertEquals(flat.texts(), nested.texts());
    var origins = nested.rowSources().get("steps");
    assertEquals(List.of(2, 4, 6), origins.stream().map(row -> row.block().line()).toList());
    var echo = origins.get(1);
    assertEquals(new Place.Position("design.ae", 4, 11), echo.fields().get("key"));
    assertEquals(new Place.Position("design.ae", 4, 5), echo.fields().get("parent"));
    assertEquals(new Place.Position("design.ae", 4, 26), echo.fields().get("beats"));
  }

  @Test
  void sameNamesUnderDifferentParentsGiveDifferentPaths() {
    var source =
        "sequence dawn { pulse high { beats = 4 pulse sub { beats = 2 } } "
            + "pulse low { beats = 3 pulse sub { beats = 1 } } }";
    var rows =
        (Site.MemberValue.RecordsValue)
            element(source.getBytes(StandardCharsets.UTF_8)).members().get("steps");
    assertEquals(new Site.MemberValue.NameValue("dawn_high_sub"), rows.records().get(1).get("key"));
    assertEquals(new Site.MemberValue.NameValue("dawn_low_sub"), rows.records().get(3).get("key"));
  }

  @Test
  void refusesTheLaterEntryAndPointsAtTheOriginalToken() {
    var first = "pulse high { beats = 4 }";
    refused(first + " pulse high { beats = 2 }", Cause.DUPLICATE_NAME, "high");
    refused(
        "pulse high { beats = 4 pulse sub { beats = 2 } } pulse high_sub { beats = 3 }",
        Cause.DUPLICATE_NAME,
        "high_sub");
    refused(first + " steps = []", Cause.DUPLICATE, "steps");
    refused("steps = [] " + first, Cause.DUPLICATE, "pulse");
    refused("pulse high { key = manual beats = 3 }", Cause.DUPLICATE, "key");
    refused("pulse high { beats = bad }", Cause.WRONG_TYPE, "bad");
    refused("pulse high {}", Cause.MISSING, "pulse");
    refused("pulse high { beats = 2 echo sub {} }", Cause.UNKNOWN, "echo");
    refused("steps = [{ key = mark beats = 1 pulse high {} }]", Cause.UNKNOWN, "pulse");
  }

  private static void refused(String body, Cause cause, String token) {
    String source = "sequence dawn { " + body + " }";
    var findings = TestSites.check(files(source.getBytes(StandardCharsets.UTF_8)), KINDS);
    assertEquals(1, findings.size(), findings.toString());
    assertEquals(cause, findings.getFirst().cause());
    int column = source.lastIndexOf(token) + 1;
    assertEquals(new Place.Position("design.ae", 1, column), findings.getFirst().place());
  }
}
