package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Runs the two commands that a newcomer needs before any server or snapshot exists: the one that
/// explains a design and the one that checks it. Neither may change a byte of the world.
class GuideAndValidateTest {
  private static final String FLOOR =
      "cells floor { box = { min = [0, 64, 0] max = [3, 64, 3] } block = \"minecraft:stone\" }\n";

  @TempDir Path folder;
  private Path world;

  @BeforeEach
  void createWorld() throws IOException {
    folder = folder.toRealPath();
    world = folder.resolve("hall");
    write("world.ae", "world hall { format = 2 language = 1 }\n");
    write("world.lock", "{\"components\":{},\"libraries\":{}}\n");
    write(".ae-world/format.json", "{\"features\":[],\"format\":2,\"world\":\"hall\"}");
    write(
        "bay/assembly.ae",
        """
        assembly bay {
          dimension = "minecraft:overworld"
          bounds = { min = [0, 60, 0] max = [31, 90, 31] }
        }
        """);
    write("bay/floor.ae", FLOOR);
  }

  @Test
  void neitherCommandChangesTheWorld() throws IOException {
    var before = files();
    run(0, "guide");
    run(0, "guide", "--all");
    run(0, "validate");
    write("bay/broken.ae", "cells {");
    var broken = files();
    run(0, "guide", "cells");
    run(1, "validate");

    assertEquals(broken, files());
    Files.delete(world.resolve("bay/broken.ae"));
    assertEquals(before, files());
  }

  @Test
  void theGuideWorksWithoutAWorld() throws IOException {
    var empty = Files.createDirectory(folder.resolve("empty"));
    var result = invoke(empty, "guide");

    assertEquals(0, result.status(), result.text());
    assertTrue(result.text().contains("ae world create"), result.text());
    try (var entries = Files.list(empty)) {
      assertEquals(List.of(), entries.toList());
    }
  }

  @Test
  void theGuideIgnoresABrokenDesignButNotABrokenLock() throws IOException {
    write("bay/floor.ae", "cells {");
    run(0, "guide");
    write("world.lock", "{");

    assertTrue(run(1, "guide").contains("error[AE"));
  }

  @Test
  void anUnknownKindPrintsNothingOfTheGuide() {
    String text = run(1, "guide", "cells", "nosuch");

    assertTrue(text.contains("error[AE8032]: No element kind here is named nosuch."), text);
    assertFalse(text.contains("# cells"), text);
  }

  @Test
  void allAndNamedKindsExcludeEachOther() {
    run(2, "guide", "--all", "cells");
  }

  @Test
  void aCorrectDesignSaysWhatWasNotChecked() {
    String text = run(0, "validate");

    assertTrue(text.contains("Checked: "), text);
    assertTrue(text.contains("Not checked:"), text);
    assertTrue(text.contains("--registry"), text);
    assertTrue(text.contains("--snapshot"), text);
  }

  @Test
  void aProblemInADesignIsShownAtItsPlace() throws IOException {
    write("bay/floor.ae", FLOOR.replace("block", "blok"));
    String text = run(1, "validate");

    assertTrue(text.contains("bay/floor.ae:1:"), text);
    assertTrue(text.contains("blok"), text);
    assertTrue(text.contains("after the problems above are fixed"), text);
  }

  @Test
  void aProgramReadsTheVerdictAndEveryCheck() throws IOException {
    String correct = run(0, "--json", "validate");
    write("bay/floor.ae", FLOOR.replace("block", "blok"));
    String wrong = run(1, "--json", "validate");

    assertTrue(correct.contains("\"valid\":true"), correct);
    assertTrue(wrong.contains("\"valid\":false"), wrong);
    assertTrue(wrong.contains("\"standing\":\"error\""), wrong);
    assertTrue(wrong.contains("\"name\":\"source\""), wrong);
  }

  @Test
  void anUnknownAssemblyIsRefusedWithTheOnesThatExist() {
    assertTrue(run(1, "validate", "--assembly", "nave").contains("`bay`"));
  }

  @Test
  void aSelectorThatMatchesNoStoredFileIsAProblem() {
    run(1, "validate", "--snapshot", "0123");
    run(1, "validate", "--registry", "0123");
  }

  private String run(int expected, String... args) {
    var result = invoke(world, args);
    assertEquals(expected, result.status(), result.text());
    return result.text();
  }

  /// The exit status and combined output of one invocation.
  private record Result(int status, String text) {}

  /// Keeps both output streams, so that a failed assertion shows all of it.
  private static Result invoke(Path root, String... args) {
    var bytes = new ByteArrayOutputStream();
    var output = new PrintStream(bytes, true, StandardCharsets.UTF_8);
    int status = Ae.run(List.of(args), root, output, output);
    return new Result(status, bytes.toString(StandardCharsets.UTF_8));
  }

  /// Every path below the world with its bytes. A folder has none.
  private Map<String, String> files() throws IOException {
    var files = new TreeMap<String, String>();
    try (var paths = Files.walk(world)) {
      for (Path path : paths.toList()) {
        files.put(
            world.relativize(path).toString(),
            Files.isDirectory(path) ? "" : HexFormat.of().formatHex(Files.readAllBytes(path)));
      }
    }
    return files;
  }

  private void write(String path, String text) throws IOException {
    Path file = world.resolve(path);
    Files.createDirectories(file.getParent());
    Files.writeString(file, text);
  }
}
