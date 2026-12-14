package org.assemblyengine.engine.registry;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.Stream;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;

/// Runs the site cases under `engine/conformance/fixtures/authoring` through the component
/// registry, with the checks of the components fixtures: the load of a site gives its findings, its
/// registrations or the chain of causes of what it throws. This is the registry's half of the
/// contract, the parts a jar holds and a `component.json` declares. The worker's half, in the
/// `worker` directory of a case and in the session, settings and job cases, has no reader yet. The
/// site cases are the directories with an `ae.lock`, so the other cases and the stub of the
/// authoring API are not run here.
class AuthoringPartsConformanceTest {
  private static final Path FIXTURES =
      Path.of(System.getProperty("assembly.fixtureRoot"), "authoring");

  @TestFactory
  Stream<DynamicTest> everySiteCase() throws IOException {
    return ComponentsConformanceTest.cases(
        FIXTURES, directory -> Files.isRegularFile(directory.resolve("ae.lock")));
  }
}
