package org.assemblyengine.build.fixtures;

import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.Stream;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;
import tools.jackson.databind.ObjectMapper;

class SolverStoreAcceptanceModelTest {
  private static final ObjectMapper JSON = new ObjectMapper();
  private static final Path REPOSITORY =
      Path.of(System.getProperty("assembly.engineDir")).getParent();

  @TestFactory
  Stream<DynamicTest> acceptanceTraces() throws IOException {
    Path fixtures =
        FixtureRoots.resolve(REPOSITORY, "engine/conformance/fixtures/solver-private-store");
    var schemas = new OfferSchemas(REPOSITORY);
    var context = JSON.readTree(Files.readString(fixtures.resolve("acceptance-context.json")));
    return Files.readAllLines(fixtures.resolve("acceptance.jsonl")).stream()
        .map(JSON::readTree)
        .map(row ->
            dynamicTest(
                row.path("id").asString(),
                () -> SolverStoreAcceptanceModel.check(row, context, schemas)));
  }
}
