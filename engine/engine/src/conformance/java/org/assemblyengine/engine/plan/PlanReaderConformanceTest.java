package org.assemblyengine.engine.plan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;
import org.assemblyengine.engine.plan.directory.PlanReader;
import org.assemblyengine.engine.plan.directory.PlanReading;
import org.assemblyengine.engine.reader.Reading;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;

/// Runs every case under `engine/conformance/fixtures/plan-directory` through the plan reader: the
/// reader accepts the plan directory of each case, whose plan is not blocking. The cases are found
/// by listing the directory, so a new case runs without a change here, and an empty directory
/// fails. What `ae plan` writes is checked by the conformance tests of `cli`.
class PlanReaderConformanceTest {
  private static final Path FIXTURES =
      Path.of(System.getProperty("assembly.fixtureRoot"), "plan-directory");

  @TestFactory
  Stream<DynamicTest> everyCase() throws IOException {
    List<Path> cases;
    try (Stream<Path> entries = Files.list(FIXTURES)) {
      cases = entries.filter(Files::isDirectory).sorted().toList();
    }

    assertFalse(cases.isEmpty(), "the plan directory fixtures hold no case");
    return cases.stream()
        .map(directory -> dynamicTest(directory.getFileName().toString(), () -> read(directory)));
  }

  private void read(Path site) throws IOException {
    String planId;
    try (Stream<Path> plans = Files.list(site.resolve(".ae/plans"))) {
      List<Path> directories = plans.toList();
      assertEquals(1, directories.size(), "one plan in the case");
      planId = directories.getFirst().getFileName().toString();
    }

    Reading<PlanReading.Accepted> reading = PlanReader.read(site, planId);

    PlanReading.Accepted accepted =
        (PlanReading.Accepted)
            assertInstanceOf(Reading.Accepted.class, reading, reading.toString()).value();
    assertEquals(planId, accepted.planId());
    assertFalse(accepted.blocking());
  }
}
