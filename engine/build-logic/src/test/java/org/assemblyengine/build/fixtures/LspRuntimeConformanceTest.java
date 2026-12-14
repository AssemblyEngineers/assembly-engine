package org.assemblyengine.build.fixtures;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Exercises how the replay suite is assembled, without a packaged server.
class LspRuntimeConformanceTest {
  @TempDir Path engine;

  @Test
  void listsTheControlsThenTheRunningCompilesThenEachCaseByName() throws Exception {
    Files.createDirectories(engine.resolve("conformance/fixtures/lsp/second"));
    Files.createDirectories(engine.resolve("conformance/fixtures/lsp/first"));

    List<String> names =
        LspRuntimeConformance.tests(engine).map(DynamicTest::getDisplayName).toList();

    assertEquals(
        List.of("forbidden-operation controls", "superseded running compiles", "first", "second"),
        names);
  }

  @Test
  void refusesAnEmptyCorpus() throws Exception {
    Files.createDirectories(engine.resolve("conformance/fixtures/lsp"));

    assertThrows(IOException.class, () -> LspRuntimeConformance.tests(engine));
  }

  @Test
  void aCaseWithoutAScenarioFailsItsTest() throws Exception {
    Files.createDirectories(engine.resolve("conformance/fixtures/lsp/missing"));
    DynamicTest test =
        LspRuntimeConformance.tests(engine)
            .filter(candidate -> candidate.getDisplayName().equals("missing"))
            .findFirst()
            .orElseThrow();

    assertThrows(IOException.class, test.getExecutable()::execute);
  }

  @Test
  void checkoutEnumeratesThePreparedViewInsteadOfTheSourceTree() throws Exception {
    Path checkout = Path.of(System.getProperty("assembly.engineDir"));
    Path prepared = Path.of(System.getProperty("assembly.fixtureRoot"));
    assertEquals(
        prepared.toAbsolutePath().normalize(),
        FixtureRoots.fromEngine(checkout).toAbsolutePath().normalize());
    List<String> expected =
        LspRuntimeCases.enumerate(prepared).stream()
            .map(path -> path.getFileName().toString())
            .toList();
    List<String> actual =
        LspRuntimeConformance.tests(checkout).skip(2).map(DynamicTest::getDisplayName).toList();
    assertFalse(expected.isEmpty());
    assertEquals(expected, actual);
    Path generated = prepared.resolve("components/registered/.ae/components");
    try (var jars = Files.list(generated)) {
      Path jar = jars.filter(path -> path.toString().endsWith(".jar")).findFirst().orElseThrow();
      assertTrue(Files.isRegularFile(jar));
      Path source = checkout.resolve("conformance/fixtures").resolve(prepared.relativize(jar));
      assertFalse(Files.exists(source));
    }
  }
}
