package org.assemblyengine.engine.plan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.reader.Reading;
import org.assemblyengine.engine.reader.Refusal;
import org.assemblyengine.sync.protocol.Box;
import org.assemblyengine.sync.protocol.Position;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Pins the site's protections reader's accepted values and refusal boundaries.
class ProtectionsFileTest {
  private static final String DIMENSION = "minecraft:overworld";

  @TempDir Path site;

  @Test
  void acceptsBoxesInTheirOrderAndReturnsAnImmutableCopy() throws IOException {
    var expected =
        List.of(
            new Box(DIMENSION, new Position(2, 0, 0), new Position(4, 0, 0)),
            new Box("minecraft:the_nether", new Position(3, 0, 0), new Position(3, 0, 0)));

    write(
        protections(
            box(DIMENSION, "[2,0,0]", "[4,0,0]"),
            box("minecraft:the_nether", "[3,0,0]", "[3,0,0]")));

    List<Box> actual = accepted(ProtectionsFile.read(site)).boxes();

    assertEquals(expected, actual);
    assertThrows(UnsupportedOperationException.class, () -> actual.add(expected.getFirst()));
  }

  @Test
  void acceptsAnEmptyProtectionListAndReturnsTheNameOfItsSite() throws IOException {
    write("{\"protections\":[],\"site\":\"harbor_2\"}");

    assertEquals(
        new ProtectionsFile.Content("harbor_2", List.of()), accepted(ProtectionsFile.read(site)));
  }

  @Test
  void writesTheNameOfTheSiteBlockAndTheBoxesOfItsProtections() {
    var compiled =
        new org.assemblyengine.engine.language.Site(
            "harbor",
            DIMENSION,
            PlanData.BOUNDS,
            List.of(),
            List.of(),
            List.of(PlanData.BOUNDS),
            List.of(),
            Map.of(),
            List.of(),
            List.of());

    assertEquals(
        "{\"protections\":[{\"dimension\":\"minecraft:overworld\",\"max\":[63,319,63],"
            + "\"min\":[-64,-64,-64]}],\"site\":\"harbor\"}",
        new String(ProtectionsFile.of(compiled), StandardCharsets.UTF_8));
  }

  @Test
  void refusesASiteThatIsNotTheNameOfASiteBlockOfAtMost4096Characters() throws IOException {
    var invalid =
        new Refusal(
            Cause.INVALID_MEMBERS,
            ".ae/protections.json /site must be a name of 1 to 4096 lowercase letters, digits and"
                + " underscores that starts with a letter");

    for (String name :
        List.of("", "Hall", "1hall", "_hall", "ha-ll", "/work/hall", "a".repeat(4097))) {
      write("{\"protections\":[],\"site\":\"" + name + "\"}");

      assertEquals(invalid, refused(ProtectionsFile.read(site)), name);
    }

    write("{\"protections\":[],\"site\":\"" + "a".repeat(4096) + "\"}");

    assertEquals("a".repeat(4096), accepted(ProtectionsFile.read(site)).site());
  }

  @Test
  void refusesAFileWithoutASiteOrWithAnotherMember() throws IOException {
    write("{\"protections\":[]}");

    assertEquals(
        new Refusal(
            Cause.INVALID_MEMBERS, ".ae/protections.json the file must have the member site"),
        refused(ProtectionsFile.read(site)));

    write("{\"protections\":[],\"site\":\"hall\",\"version\":1}");

    assertEquals(
        new Refusal(
            Cause.INVALID_MEMBERS, ".ae/protections.json /version is not a member of its object"),
        refused(ProtectionsFile.read(site)));
  }

  @Test
  void preservesFullRefusalsForMissingNoncanonicalAndMalformedFiles() throws IOException {
    var missing = refused(ProtectionsFile.read(site));

    assertEquals(new Refusal(Cause.MISSING, ".ae/protections.json does not exist"), missing);

    write("{ \"protections\": [] }");
    var noncanonical = refused(ProtectionsFile.read(site));

    assertEquals(
        new Refusal(Cause.NOT_CANONICAL, ".ae/protections.json is not canonical JSON"),
        noncanonical);

    write("{\"protections\":[{}],\"site\":\"hall\"}");

    assertEquals(
        new Refusal(
            Cause.INVALID_MEMBERS,
            ".ae/protections.json /protections/0 must have the member dimension"),
        refused(ProtectionsFile.read(site)));
  }

  @Test
  void reportsTheFirstFailureAmongCompetingBoxErrors() throws IOException {
    write(
        protections(
            box(DIMENSION, "[0,100,0]", "[2,100,0]"), box(DIMENSION, "[1,100,0]", "[0,100,0]")));

    assertEquals(
        new Refusal(
            Cause.INVALID_MEMBERS,
            ".ae/protections.json /protections/1 must have a min that exceeds its max on no axis"),
        refused(ProtectionsFile.read(site)));
  }

  @Test
  void distinguishesFilesystemFailureFromARefusal() throws IOException {
    Files.createDirectories(site.resolve(".ae/protections.json"));

    EngineIoException failure =
        assertThrows(EngineIoException.class, () -> ProtectionsFile.read(site));

    assertEquals(ProtectionsFile.PATH, failure.path());
    assertEquals(
        "reading the protections failed: " + failure.getCause().getClass().getSimpleName(),
        failure.getMessage());
    assertTrue(failure.getCause() instanceof IOException);
  }

  private void write(String value) throws IOException {
    Path file = site.resolve(ProtectionsFile.PATH);

    Files.createDirectories(file.getParent());
    Files.writeString(file, value, StandardCharsets.UTF_8);
  }

  private static String protections(String... boxes) {
    return "{\"protections\":[" + String.join(",", boxes) + "],\"site\":\"hall\"}";
  }

  private static String box(String dimension, String min, String max) {
    return "{\"dimension\":\"" + dimension + "\",\"max\":" + max + ",\"min\":" + min + "}";
  }

  private static ProtectionsFile.Content accepted(Reading<ProtectionsFile.Content> reading) {
    return switch (reading) {
      case Reading.Accepted<ProtectionsFile.Content> accepted -> accepted.value();
      case Reading.Refused<ProtectionsFile.Content> refused -> throw new AssertionError(refused);
    };
  }

  private static Refusal refused(Reading<ProtectionsFile.Content> reading) {
    return switch (reading) {
      case Reading.Refused<ProtectionsFile.Content> refused -> refused.refusal();
      case Reading.Accepted<ProtectionsFile.Content> accepted -> throw new AssertionError(accepted);
    };
  }
}
