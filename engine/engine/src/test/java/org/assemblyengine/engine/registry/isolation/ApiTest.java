package org.assemblyengine.engine.registry.isolation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.junit.jupiter.api.Test;

/// Pins the API's constants to their sources: the API packages to what the API's module exports,
/// and the allow-list and the API level to the components contract, which this test reads. The
/// engine runs on the class path too, where no module descriptor says what the API exports, so the
/// packages are a constant this test holds to the modules.
class ApiTest {
  private static final Path API_LEVEL = Path.of("src", "test", "resources", "extension-level.txt");
  private static final Path ALLOW_LIST =
      Path.of("src", "test", "resources", "platform-allow-list.txt");
  private static final List<Path> MODULES =
      List.of(Path.of("..", "extension-api", "src", "main", "java", "module-info.java"));
  private static final Pattern EXPORTS =
      Pattern.compile("^\\s*exports\\s+([A-Za-z0-9_.]+)\\s*;", Pattern.MULTILINE);
  private static final Pattern SPAN = Pattern.compile("`([^`]+)`");

  @Test
  void theApiPackagesAreWhatTheApiModulesExport() throws IOException {
    var exported = new TreeSet<String>();
    for (Path module : MODULES) {
      Matcher exports = EXPORTS.matcher(Files.readString(module, StandardCharsets.UTF_8));
      while (exports.find()) {
        exported.add(exports.group(1));
      }
    }

    assertEquals(exported, new TreeSet<>(Api.PACKAGES));
  }

  @Test
  void theApiLevelIsTheContracts() throws IOException {
    Matcher level =
        Pattern.compile("(\\d+)\\.(\\d+)\\.(\\d+)")
            .matcher(Files.readString(API_LEVEL, StandardCharsets.UTF_8).strip());

    assertTrue(level.matches(), "the expected API level has three parts");
    assertEquals(
        List.of(level.group(1), level.group(2), level.group(3)),
        List.of(String.valueOf(Api.MAJOR), String.valueOf(Api.MINOR), String.valueOf(Api.PATCH)));
  }

  // Each class in the allow-list must also be available to the platform class loader.
  @Test
  void theAllowListIsTheContracts() throws IOException {
    String text = Files.readString(ALLOW_LIST, StandardCharsets.UTF_8);
    var table = new TreeMap<String, Api.Allowed>(CodePointOrder.INSTANCE);
    Matcher row = Pattern.compile("^\\| `([^`]+)` \\| (.+) \\|$", Pattern.MULTILINE).matcher(text);
    while (row.find()) {
      String members = row.group(2);
      var listed = new TreeSet<String>();
      Matcher span = SPAN.matcher(members);
      while (span.find()) {
        listed.add(span.group(1));
      }
      table.put(
          row.group(1),
          members.startsWith("every member but ") ? new Api.Every(listed) : new Api.Listed(listed));
    }

    assertEquals(table, Api.ALLOWED);

    for (String name : Api.ALLOWED.keySet()) {
      assertTrue(Reach.platformClass(name).isPresent(), name);
    }
  }

  // A class in the unnamed package is in the package of no name, which every such class shares.
  @Test
  void thePackageOfAClassIsWhatPrecedesItsLastDot() {
    assertEquals("", Api.packageOf("First"));
    assertEquals("", Api.packageOf("Second"));
    assertEquals("fixture", Api.packageOf("fixture.Entry"));
    assertEquals("fixture.common", Api.packageOf("fixture.common.Left"));
  }

  @Test
  void anEngineAtTheTemplateLevelRefusesTheNamedRowLevel() {
    assertTrue(Api.accepts(0, 5, 36, 36));
    assertFalse(Api.accepts(0, 5, 37, 36));
    assertTrue(Api.accepts(0, 5, 37));
  }

  @Test
  void anEngineAtTheNamedRowLevelRefusesTheSocketLevel() {
    assertTrue(Api.accepts(0, 5, 37, 37));
    assertFalse(Api.accepts(0, 5, 38, 37));
    assertTrue(Api.accepts(0, 5, 38));
    assertFalse(Api.accepts(0, 5, 41, 40));
    assertTrue(Api.accepts(0, 5, 41));
  }

  // The same major and minor, and a patch at most the engine's.
  @Test
  void aLevelIsAcceptedOnlyWithTheSameMajorAndMinorAndNoLaterPatch() {
    assertTrue(Api.accepts(Api.MAJOR, Api.MINOR, Api.PATCH));
    for (long[] level :
        List.of(
            new long[] {Api.MAJOR, Api.MINOR, Api.PATCH + 1},
            new long[] {Api.MAJOR, Api.MINOR + 1, Api.PATCH},
            new long[] {Api.MAJOR, Api.MINOR - 1, Api.PATCH},
            new long[] {Api.MAJOR + 1, Api.MINOR, Api.PATCH},
            new long[] {Api.MAJOR, Api.MINOR + 1, 0})) {
      assertFalse(Api.accepts(level[0], level[1], level[2]), Arrays.toString(level));
    }
  }
}
