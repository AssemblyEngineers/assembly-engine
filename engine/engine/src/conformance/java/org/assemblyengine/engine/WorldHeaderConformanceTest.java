package org.assemblyengine.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.language.Kinds;
import org.assemblyengine.engine.language.SiteCheck;
import org.assemblyengine.engine.layout.WorldView;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.api.io.TempDir;

/// A mistake in a buffer and the same mistake on disk identify the same source point.
class WorldHeaderConformanceTest {
  private static final Path FIXTURES =
      Path.of(System.getProperty("assembly.fixtureRoot"), "worlds", "headers");
  @TempDir Path directory;

  @TestFactory
  Stream<DynamicTest> headerFindings() throws IOException {
    var cases = Files.readAllLines(FIXTURES.resolve("findings.txt"));
    assertTrue(!cases.isEmpty());
    return cases.stream().map(line -> dynamicTest(line, () -> check(line)));
  }

  private void check(String expected) throws IOException {
    String[] fields = expected.split(" ", -1);
    String cause = fields[1];
    String path = fields[2];
    Path root = Files.createDirectory(directory.resolve(cause));
    Files.createDirectory(root.resolve("bay"));
    Files.createDirectory(root.resolve(".ae-world"));
    Files.writeString(
        root.resolve(".ae-world/format.json"), "{\"features\":[],\"format\":2,\"world\":\"hall\"}");
    Files.writeString(root.resolve("world.ae"), "world hall { format = 2 language = 1 }");
    Files.writeString(
        root.resolve("bay/assembly.ae"),
        "assembly bay { dimension = \"minecraft:overworld\" bounds = { min = [0,0,0] max = [1,1,1] } }");
    var layout = WorldLayout.open(root);
    // These inputs replace individual headers in a valid world. They are not standalone sites.
    byte[] bytes = Files.readAllBytes(FIXTURES.resolve(cause).resolve("source.txt"));
    Files.write(root.resolve(path), bytes);
    var invalid = assertThrows(WorldView.Invalid.class, () -> WorldLayout.open(root));
    var finding = invalid.finding().orElseThrow();
    var point = assertInstanceOf(Place.Position.class, finding.place());
    assertEquals(
        expected,
        finding.code().text()
            + " "
            + finding.cause().text()
            + " "
            + point.path()
            + " "
            + point.line()
            + ":"
            + point.column());
    var captured =
        SiteCheck.inspect(layout, Map.of(path, bytes), Kinds.NONE, file -> false, List.of());
    assertEquals(List.of(finding), captured.findings());
  }
}
