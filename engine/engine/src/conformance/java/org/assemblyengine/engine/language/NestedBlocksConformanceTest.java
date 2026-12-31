package org.assemblyengine.engine.language;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.assemblyengine.engine.core.Outcome;
import org.junit.jupiter.api.Test;

/// The nested spelling keeps its own layout, while the equivalent rows stay a list.
class NestedBlocksConformanceTest {
  private static final Path FIXTURES =
      Path.of(System.getProperty("assembly.fixtureRoot"), "nested-blocks");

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
}
