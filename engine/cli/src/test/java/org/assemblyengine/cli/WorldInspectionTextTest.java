package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.WorldInspection;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/// What a person reads about a world, for every verdict the handshake can give.
class WorldInspectionTextTest {
  private static final String HEADER = "world hall { language = 1 format = 2 }";
  private static final String FORMAT = "{\"features\":[],\"format\":2,\"world\":\"hall\"}";
  private static final String HALL =
      """
      This is the world `hall`.

      Assembly `bay` in minecraft:overworld, from 0,-1,0 to 15,15,15
      """;
  private static final String NO_WORLD =
      "There is no world in this folder or above it. Go to the folder of your world, or start one"
          + " with `ae world create`.\n";

  @TempDir Path temporary;
  private Path root;

  @BeforeEach
  void createFolder() throws IOException {
    root = Files.createDirectory(temporary.resolve("hall"));
  }

  @Test
  void namesTheWorldAndItsAssemblyFromAnyFolderInside() throws IOException {
    createWorld();

    assertEquals(HALL, inspect(root));
    assertEquals(HALL + goThere(), inspect(root.resolve("bay")));
    assertTrue(run(root.resolve("bay"), "world", "inspect", "--json").contains("\"invalid\""));
  }

  @Test
  void saysThatThereIsNoWorld() throws IOException {
    assertEquals(NO_WORLD, inspect(root));
    assertTrue(run(root, "world", "inspect", "--json").contains("\"invalid\""));
  }

  @Test
  void saysWhatUnfinishedWorkHoldsUp() throws IOException {
    createWorld();
    write(".ae-world/ownership/pending.json", "{}");

    assertEquals(
        HALL
            + """

            Unfinished work: index, in .ae-world/ownership/pending.json
            Planning, applying, rolling back and converting have to wait. Run `ae world settle` to settle it.
            """
            + goThere(),
        inspect(root.resolve("bay")));
  }

  @Test
  void passesOnHowToConvertASite() throws IOException {
    write(
        "site.ae",
        "site hall { language = 1 dimension = \"minecraft:overworld\" "
            + "bounds = { min = [0,0,0] max = [1,1,1] } }");

    String site =
        """
        This is the site `hall`.

        This folder is a site from ae 0.5. This version works with worlds. Run ae world convert \
        --assembly <name> --preview to see what would change; <name> is a name you choose for the \
        design.
        """;
    assertEquals(site, inspect(root));
    assertEquals(site + goThere(), inspect(Files.createDirectory(root.resolve("notes"))));
  }

  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      textBlock =
          """
          {"direction":"convert"} | A conversion
          {"direction":"undo"}    | The undo of a conversion
          {}                      | A conversion or its undo
          """)
  void saysHowToGoOnAfterAnInterruption(String journal, String operation) throws IOException {
    write(".ae-conversion", ".hall.ae-conversion");
    write("../.hall.ae-conversion/journal.json", journal);

    String interrupted =
        "There is a world here that `ae` cannot open.\n"
            + operation
            + " was interrupted: .ae-conversion\nRun `ae world recover` to go on.\n";
    assertEquals(interrupted, inspect(root));
    assertEquals(interrupted + goThere(), inspect(Files.createDirectory(root.resolve("notes"))));
  }

  @Test
  void findsAnInterruptionThatLeftNoHeader() throws IOException {
    Files.createDirectory(temporary.resolve(".hall.ae-conversion"));

    assertTrue(inspect(root).endsWith("\nRun `ae world recover` to go on.\n"));
  }

  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      textBlock =
          """
          world.ae              | world hall { language = 1 format = 3 }         | Expected format 2.
          .ae-world/format.json | {"features":[],"format":3,"world":"hall"}      | Expected format 2.
          .ae-world/format.json | {"features":["tall"],"format":2,"world":"hall"} | Expected an empty list of supported features.
          .ae-world/format.json | {}                                             | Expected format 2.
          """)
  void leavesOpenWhetherAnUnknownFormatOrFeatureIsNewerOrDamaged(
      String path, String text, String reason) throws IOException {
    createWorld();
    write(path, text);

    assertEquals(
        "There is a world here that `ae` cannot open.\n"
            + path
            + ": "
            + reason
            + "\nEither this world needs a newer `ae`, or the file is damaged.\n",
        inspect(root));
  }

  @Test
  void givesThePlaceAndReasonOfAnyOtherFault() throws IOException {
    createWorld();
    write(".ae-world/format.json", "{\"features\":[],\"format\":2,\"world\":\"barn\"}");

    assertEquals(
        """
        There is a world here that `ae` cannot open.
        .ae-world/format.json: The world name differs from world.ae.
        """,
        inspect(root));
  }

  @Test
  void listsEveryAssemblyAndTheReasonOfAWorldThatOpens() {
    assertEquals(
        """
        This is the world `hall`.

        Assembly `bay` in minecraft:overworld, from 0,0,0 to 1,1,1
        Assembly `wing` in minecraft:the_end, from -9,0,2 to 1,64,3

        Only for reading.
        """,
        draw(
            object(
                """
                {"kind":"world","world":"hall","reason":"Only for reading.","assemblies":[
                {"name":"bay","dimension":"minecraft:overworld",
                "bounds":{"min":[0,0,0],"max":[1,1,1]}},
                {"name":"wing","dimension":"minecraft:the_end",
                "bounds":{"min":[-9,0,2],"max":[1,64,3]}}]}
                """)));
  }

  @Test
  @DisabledOnOs(
      value = OS.WINDOWS,
      disabledReason = "Windows allows no control characters in the name of a folder.")
  void escapesControlCharactersFromFilesAndFolders() {
    JsonObject verdict =
        object(
            """
            {"kind":"invalid","path":"bay/\\u001b[2J","reason":"Unexpected \\u0007."}
            """);
    String text =
        WorldInspectionText.of(
            new WorldInspection.Enclosing(verdict, Optional.of(Path.of("hall\u001b[2J"))));

    assertTrue(text.contains("\nIts folder is hall"), text);
    assertTrue(text.chars().noneMatch(letter -> letter < ' ' && letter != '\n'), text);
  }

  private void createWorld() throws IOException {
    write("world.ae", HEADER);
    write(
        "bay/assembly.ae",
        "assembly bay { dimension = \"minecraft:overworld\" "
            + "bounds = { min = [0,-1,0] max = [15,15,15] } }");
    write(".ae-world/format.json", FORMAT);
  }

  private void write(String path, String text) throws IOException {
    Path target = root.resolve(path).normalize();
    Files.createDirectories(target.getParent());
    Files.writeString(target, text);
  }

  private String goThere() {
    return "\nIts folder is " + root + "\nGo there to work on it.\n";
  }

  private static String draw(JsonObject verdict) {
    return WorldInspectionText.of(new WorldInspection.Enclosing(verdict, Optional.empty()));
  }

  private static JsonObject object(String json) {
    var read =
        assertInstanceOf(
            ReadResult.Accepted.class,
            CanonicalJson.readValue(json.getBytes(StandardCharsets.UTF_8)));
    return (JsonObject) read.value();
  }

  private static String inspect(Path folder) {
    return run(folder, "world", "inspect");
  }

  /// Runs `ae`, which finishes with status 0 and a silent error stream whatever the verdict is.
  private static String run(Path folder, String... arguments) {
    var output = new ByteArrayOutputStream();
    var errors = new ByteArrayOutputStream();
    int status =
        Ae.run(
            List.of(arguments),
            folder,
            new PrintStream(output, true, StandardCharsets.UTF_8),
            new PrintStream(errors, true, StandardCharsets.UTF_8));
    assertEquals("", errors.toString(StandardCharsets.UTF_8));
    assertEquals(0, status);
    return output.toString(StandardCharsets.UTF_8);
  }
}
