package org.assemblyengine.lsp;

import java.nio.file.Path;
import java.util.stream.Stream;
import org.assemblyengine.build.fixtures.LspRuntimeConformance;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;

/// Replays the runtime corpus against the packaged server, one test per case.
class LspRuntimeConformanceTest {
  @TestFactory
  Stream<DynamicTest> replaysPackagedServer() throws Exception {
    return LspRuntimeConformance.tests(Path.of(System.getProperty("assembly.engineDir")));
  }
}
