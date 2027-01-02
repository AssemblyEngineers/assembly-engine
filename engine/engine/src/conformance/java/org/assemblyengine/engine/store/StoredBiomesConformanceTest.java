package org.assemblyengine.engine.store;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.Locale;
import java.util.stream.Stream;
import org.assemblyengine.engine.apply.JsonPaths;
import org.assemblyengine.engine.command.FetchedSnapshot;
import org.assemblyengine.engine.command.SnapshotBox;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.reader.Reading;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;

/// Holds the reader of stored files to the stored cases of the streamed fetch fixtures: a snapshot
/// or a registry dump stored before biomes existed is accepted, one that holds biomes is accepted
/// when they follow the rules, and a snapshot that holds them on some `ok` chunks and not all, runs
/// that do not cover the biome cells, or a color past 24 bits is refused with the case's finding.
class StoredBiomesConformanceTest {
  private static final Path FIXTURES =
      Path.of(System.getProperty("assembly.fixtureRoot"), "streamed-fetch");

  @TestFactory
  Stream<DynamicTest> everyStoredCaseIsReadAsTheCaseSays() throws IOException {
    try (Stream<Path> children = Files.list(FIXTURES)) {
      return children
          .filter(directory -> directory.getFileName().toString().startsWith("stored-"))
          .sorted()
          .map(directory ->
              dynamicTest(directory.getFileName().toString(), () -> assertRead(directory)))
          .toList()
          .stream();
    }
  }

  private static void assertRead(Path directory) throws IOException {
    boolean snapshot = directory.getFileName().toString().startsWith("stored-snapshot");
    StoredKind kind = snapshot ? StoredKind.SNAPSHOT : StoredKind.REGISTRY;
    byte[] file = Files.readAllBytes(directory.resolve("stored.json"));
    Path findings = directory.resolve("findings.txt");

    Reading<String> reading = StoreReader.read(kind, kind.fileName(StoreReader.digest(file)), file);

    if (!Files.exists(findings)) {
      assertInstanceOf(Reading.Accepted.class, reading);
      return;
    }
    // The finding is `AE8003 invalid_chunks - -`: the code, the cause, a path and a position.
    String cause = Files.readString(findings, StandardCharsets.UTF_8).split(" ", -1)[1];
    var refused = assertInstanceOf(Reading.Refused.class, reading);
    assertEquals(cause, refused.refusal().cause().name().toLowerCase(Locale.ROOT));
  }

  /// What `ae fetch registry` and `ae fetch snapshot` do with the answers of a mod of protocol
  /// 0.2.0, which give every `ok` chunk and the registry their biomes: they store the answer byte
  /// for byte. The answers are those the mod writes in the cases of the streamed fetch, which its
  /// own conformance test holds the mod to, and a server that answers them stands for the mod,
  /// because the engine does not depend on the sync modules.
  @TestFactory
  Stream<DynamicTest> aFetchStoresTheAnswerOfAModThatGivesBiomes() {
    return Stream.of("registry", "snapshot-get")
        .map(name ->
            dynamicTest(
                name,
                () -> {
                  byte[] answer =
                      Files.readAllBytes(FIXTURES.resolve(name).resolve("response.json"));
                  Path site = Files.createTempDirectory("store-biomes");
                  try (var server = new FakeServer(200, answer)) {
                    Files.writeString(
                        site.resolve("servers.json"),
                        "{\"main\": {\"key\": \"c3RvcmUta2V5LWZvci1maXh0dXJlcw==\", \"port\": "
                            + server.port()
                            + ", \"sandbox\": false, \"sites\": [\""
                            + JsonPaths.inString(site.toString())
                            + "\"]}}",
                        StandardCharsets.UTF_8);
                    var store = new SnapshotStore(site);

                    Outcome<String> stored =
                        name.equals("registry")
                            ? store.fetchRegistry("servers.json", "main")
                            : store
                                .fetchSnapshot(
                                    "servers.json",
                                    "main",
                                    new SnapshotBox("minecraft:overworld", 0, 0, 2, 1))
                                .map(FetchedSnapshot::path);

                    String path = ((Outcome.Done<String>) stored).value();
                    assertArrayEquals(answer, Files.readAllBytes(site.resolve(path)));
                  } finally {
                    delete(site);
                  }
                }));
  }

  private static void delete(Path directory) throws IOException {
    try (Stream<Path> walk = Files.walk(directory)) {
      for (Path path : walk.sorted(Comparator.reverseOrder()).toList()) {
        Files.delete(path);
      }
    }
  }

  @Test
  void theStoredCasesAreThereToRun() throws IOException {
    try (Stream<Path> children = Files.list(FIXTURES)) {
      assertTrue(
          children.filter(path -> path.getFileName().toString().startsWith("stored-")).count()
              >= 6);
    }
  }
}
