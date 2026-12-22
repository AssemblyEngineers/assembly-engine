package org.assemblyengine.build.fixtures;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

import com.networknt.schema.Schema;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.assemblyengine.build.reference.Language;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

/// Holds the kit fixtures to the rules their README gives, with a reader that is not the engine's.
class KitFixturesTest {
  private static final ObjectMapper JSON = new ObjectMapper();
  private static final Path REPOSITORY =
      Path.of(System.getProperty("assembly.engineDir")).getParent();
  private static final Path KITS = Path.of(System.getProperty("assembly.fixtureRoot"), "kits");
  private static final Pattern ROW = Pattern.compile("(?m)^\\| `([a-z-]+)` \\| (`R-KIT-.*?) \\|");
  private static final Pattern REQUIREMENT = Pattern.compile("R-KIT-\\d+");

  @ParameterizedTest
  @MethodSource("cases")
  void aCaseHoldsWhatItsKitReadsAs(String name) throws IOException {
    Path directory = KITS.resolve(name);
    Language.Reading reading = read(directory.resolve("kit.aekit"));
    Path findings = directory.resolve("findings.txt");
    Path kit = directory.resolve("kit.json");
    assertNotEquals(Files.exists(findings), Files.exists(kit), "one of the two results");

    List<String> expected = Files.exists(findings) ? Files.readAllLines(findings) : List.of();
    List<String> syntax = KitSyntax.findings(reading);
    if (!syntax.isEmpty()) {
      assertEquals(expected, syntax);
      return;
    }

    assertEquals(
        expected,
        KitReference.findings(
            reading.source(), json(directory, "registry.json"), json(directory, "families.json")),
        "findings");
    if (Files.exists(kit)) {
      JsonNode written = JSON.readTree(Files.readString(kit));
      // The text tells the order of the members apart, which the trees do not.
      assertEquals(written.toString(), KitModel.of(reading.source()).toString(), "kit");
      assertEquals(List.of(), List.copyOf(schema().validate(written)), "schema");
    }
  }

  @ParameterizedTest
  @MethodSource("cases")
  void aCaseHoldsItsCanonicalForm(String name) throws IOException {
    Path kit = KITS.resolve(name).resolve("kit.aekit");
    Path canonical = KITS.resolve(name).resolve("canonical.aekit");
    Language.Reading reading = read(kit);
    if (reading.source().tree().isEmpty()) {
      assertFalse(Files.exists(canonical), "a kit the grammar refuses has no canonical form");
      return;
    }

    String expected = Files.readString(Files.exists(canonical) ? canonical : kit);
    assertEquals(expected, TunedCanonical.kit(reading.source()));
    if (Files.exists(canonical)) {
      assertNotEquals(expected, Files.readString(kit), "a form the kit does not already have");
      assertEquals(expected, TunedCanonical.kit(read(canonical).source()), "a fixed point");
    }
  }

  @Test
  void theReadmeListsEachCaseWithTheRequirementsItCites() throws IOException {
    var listed = new TreeMap<String, TreeSet<String>>();
    ROW.matcher(Files.readString(KITS.resolve("README.md"), StandardCharsets.UTF_8))
        .results()
        .forEach(row -> listed.put(row.group(1), requirements(row.group(2))));

    var cited = new TreeMap<String, TreeSet<String>>();
    for (String name : cases().toList()) {
      cited.put(name, requirements(Files.readString(KITS.resolve(name).resolve("case.txt"))));
    }
    assertEquals(cited, listed);
  }

  @Test
  void theSchemaRefusesWhatNoKitReadsAs() throws IOException {
    Schema schema = schema();
    var kit = (ObjectNode) JSON.readTree(Files.readString(KITS.resolve("sample/kit.json")));

    assertFalse(schema.validate(kit.deepCopy().put("version", 2)).isEmpty());
    assertFalse(schema.validate(kit.deepCopy().without("legend")).isEmpty());
    ObjectNode letter = kit.deepCopy();
    ((ObjectNode) letter.path("legend").path(0)).put("letter", "pp");
    assertFalse(schema.validate(letter).isEmpty());
    ObjectNode section = kit.deepCopy();
    ((ObjectNode) section.path("sections").path(0)).put("bay", 0);
    assertFalse(schema.validate(section).isEmpty());
  }

  static Stream<String> cases() throws IOException {
    try (Stream<Path> entries = Files.list(KITS)) {
      return entries
          .filter(Files::isDirectory)
          .map(directory -> directory.getFileName().toString())
          .sorted()
          .toList()
          .stream();
    }
  }

  private static TreeSet<String> requirements(String text) {
    var found = new TreeSet<String>();
    REQUIREMENT.matcher(text).results().forEach(match -> found.add(match.group()));
    return found;
  }

  private static Language.Reading read(Path file) throws IOException {
    return LspFixtures.language(REPOSITORY)
        .read(file.getFileName().toString(), Files.readAllBytes(file));
  }

  private static Optional<JsonNode> json(Path directory, String name) throws IOException {
    Path file = directory.resolve(name);
    return Files.exists(file)
        ? Optional.of(JSON.readTree(Files.readString(file)))
        : Optional.empty();
  }

  private static Schema schema() throws IOException {
    var reading = ContractSchemas.load(REPOSITORY, "kit.schema.json");
    assertEquals(List.of(), reading.findings());
    return reading.loaded().orElseThrow().schema();
  }
}
