package org.assemblyengine.engine.registry;

import java.io.IOException;
import java.nio.file.Path;
import java.util.stream.Stream;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;

/// Runs every case under `engine/conformance/fixtures/transitive-requires` through the component
/// registry, with the checks of the components fixtures: a case gives its findings, its
/// registrations or the chain of causes of what it throws. A component that cannot reach a class it
/// names throws a `NoClassDefFoundError` and ends the load, and a component that registers a kind
/// only when it reaches a class registers it exactly when the class loader finds that class. The
/// cases are found by listing the directory, so a new case runs without a change here and an empty
/// directory fails.
class TransitiveRequiresConformanceTest {
  private static final Path FIXTURES =
      Path.of(System.getProperty("assembly.fixtureRoot"), "transitive-requires");

  @TestFactory
  Stream<DynamicTest> everyCase() throws IOException {
    return ComponentsConformanceTest.cases(FIXTURES);
  }
}
