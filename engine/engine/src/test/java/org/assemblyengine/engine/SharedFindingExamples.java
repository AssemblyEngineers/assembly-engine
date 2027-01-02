package org.assemblyengine.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.ReadResult;

/// Compare a case that actually raised the finding with the example an operator can read.
public final class SharedFindingExamples {
  private SharedFindingExamples() {}

  /// Match a case to both the golden finding and the catalog using its observed code.
  public static void check(String code, String example) throws IOException {
    var fixture =
        Path.of(System.getProperty("assembly.fixtureRoot"), "shared-claims", "findings.txt");
    var expected =
        Files.readAllLines(fixture).stream()
            .filter(line -> line.startsWith(code + " "))
            .map(line -> line.split(" ", 3)[2])
            .toList();
    assertEquals(List.of(example), expected, code);
    var bytes = Files.readAllBytes(Path.of("..", "..", "contracts", "findings.json"));
    var catalog = (JsonObject) ((ReadResult.Accepted) CanonicalJson.readValue(bytes)).value();
    var entry = (JsonObject) catalog.members().get(code);
    assertEquals(new JsonString(example + "\n"), entry.members().get("example"), code);
    var remedy = ((JsonString) entry.members().get("remedy")).value();
    assertTrue(remedy.contains("ae "), code);
  }
}
