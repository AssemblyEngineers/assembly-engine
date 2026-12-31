package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.PrintStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.engine.command.DigestPrefix;
import org.assemblyengine.engine.editor.EditorInputs;
import org.assemblyengine.extension.api.Name;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.api.io.TempDir;
import picocli.CommandLine.Help.Ansi;

/// Applies actual accepted job edits and checks the file from a fresh planner.
class JobsAcceptanceConformanceTest {
  private static final int START = 1;
  private static final int RESULT = 2;
  private static final int DISCARD = 3;
  private static final int SUCCESS_EXIT_CODE = 0;
  private static final String TRACK = "transport rail { width = 7 }\n";
  private static final String SNAPSHOT =
      "4c3c582c31ddd8eeb58d32e26e09d9151478c98a83e5f7f1b69e8be1dac251ae";
  private static final String REGISTRY =
      "505d56eea4246a5ab8b6fb623310d59831a0f8549a4e77ba69b3b663aab5e977";
  @TempDir Path site;

  /// The review client's three traces share the same worker offer.
  private enum AcceptanceCase {
    ORDER("accept-order", "result|valid|rail|answer|replace:data/solved/rail.answer,discard"),
    COLLISION("accept-collision", "collision|ff|expected_absent|ff,refuse,discard"),
    RESTART("accepted-restart", "restart|valid|a|replace,discard,restart|accept|payload");

    private final String fixture;
    private final String expected;

    AcceptanceCase(String fixture, String expected) {
      this.fixture = fixture;
      this.expected = expected;
    }

    void checkFixture() throws IOException {
      String line =
          Files.readString(TransportJobSite.FIXTURES.resolve(fixture).resolve("case.txt")).trim();
      assertEquals(expected, line, fixture);
    }
  }

  @AfterEach
  void clearSolver() {
    System.clearProperty("assembly.solveFixtureResult");
  }

  @TestFactory
  Stream<DynamicTest> acceptance() {
    return Stream.of(AcceptanceCase.values())
        .map(row -> dynamicTest(row.fixture, () -> accept(row)));
  }

  private void accept(AcceptanceCase row) throws Exception {
    row.checkFixture();
    Path root = Files.createDirectory(site.resolve(row.fixture)).toRealPath();
    var transport =
        TransportJobSite.installWorld(root, WorkerListFixtures.Variant.ACCEPTANCE, TRACK);
    installStoredInputs(root);
    var checkpoint = WorkerListFixtures.checkpoint(root, editorInputs());
    assertTrue(WorkerSolve.capture(checkpoint).isPresent());
    System.setProperty("assembly.solveFixtureResult", "route.bin");
    try (var job = transport.worker(transport.retained(checkpoint), "route", "bay.rail")) {
      job.start(START);
      job.awaitIdle();
      assertEquals(List.of(job.id()), job.registered());
      job.request(RESULT, "result");
      var result = job.response(RESULT);
      var offer = reviewedOffer(root, job.id(), result);
      checkSolve(root, result);
      byte[] envelope = Files.readAllBytes(offer.source());
      assertEquals(new JsonString(Fingerprint.of(envelope).text()), offer.solutionFingerprint());

      Files.createDirectory(offer.destination().getParent());
      Path table = root.resolve(".ae-world/bindings/bay.json");
      byte[] bindings = Files.readAllBytes(offer.source().resolveSibling("bindings.json"));
      byte[] expected;
      if (row == AcceptanceCase.COLLISION) {
        expected = new byte[] {(byte) 0xff};
        Files.write(offer.destination(), expected);
        assertThrows(
            FileAlreadyExistsException.class,
            () -> Files.copy(offer.source(), offer.destination()));
      } else {
        expected = envelope;
        Files.copy(offer.source(), offer.destination());
        Files.createDirectory(table.getParent());
        Files.copy(offer.source().resolveSibling("bindings.json"), table);
      }
      assertEquals(TRACK, Files.readString(root.resolve("bay/track.ae")));
      job.request(DISCARD, "discard");
      assertTrue(Files.notExists(offer.source().getParent()));
      assertArrayEquals(expected, Files.readAllBytes(offer.destination()));
      if (row == AcceptanceCase.COLLISION) assertTrue(Files.notExists(table));
      else assertArrayEquals(bindings, Files.readAllBytes(table));
      if (row == AcceptanceCase.RESTART) planAccepted(root, offer.destination());
    }
  }

  private static void installStoredInputs(Path root) throws IOException {
    Files.createDirectories(root.resolve("bay/data"));
    Files.copy(
        Path.of(
            System.getProperty("assembly.fixtureRoot"),
            "tiled-snapshots",
            "pool",
            "snapshots",
            SNAPSHOT + ".json"),
        Files.createDirectories(root.resolve(".ae-world/snapshots")).resolve(SNAPSHOT + ".json"));
    Files.copy(
        Path.of(
            System.getProperty("assembly.fixtureRoot"),
            "snapshot-store",
            "registry-vanilla-physics",
            ".ae",
            "registry",
            REGISTRY + ".json"),
        Files.createDirectories(root.resolve(".ae-world/registry")).resolve(REGISTRY + ".json"));
  }

  /// Keeps the advertised file identity available while the review client applies the trace.
  private record ReviewedOffer(Path source, Path destination, JsonString solutionFingerprint) {}

  private static ReviewedOffer reviewedOffer(Path root, String job, JsonObject result)
      throws IOException {
    assertEquals(new JsonString("done"), result.members().get("outcome"));
    var changes =
        ((JsonArray) ((JsonObject) result.members().get("edit")).members().get("documentChanges"))
            .elements();
    assertEquals(3, changes.size());
    SolveCommandTest.assertWorldOffer(root, result, "rail");
    var offer = ((JsonObject) changes.getFirst()).members();
    assertEquals(new JsonString("solvedFile"), offer.get("kind"));
    Path source = Path.of(URI.create(((JsonString) offer.get("oldUri")).value()));
    Path destination = Path.of(URI.create(((JsonString) offer.get("newUri")).value()));
    assertEquals(root.resolve(".ae-world/jobs/" + job + "/solution"), source);
    assertEquals(root.resolve("bay/data/solved/rail.answer"), destination);
    Path design = root.resolve("bay/track.ae");
    assertEquals(new JsonString(design.toUri().toString()), offer.get("designUri"));
    assertEquals(JsonNull.NULL, offer.get("version"));
    assertEquals(
        new JsonString(Fingerprint.of(Files.readAllBytes(design)).text()),
        offer.get("designFingerprint"));
    assertEquals(JsonNull.NULL, offer.get("previousFingerprint"));
    assertTrue(Files.notExists(destination.getParent()), "offering must not publish solved data");
    return new ReviewedOffer(source, destination, (JsonString) offer.get("solutionFingerprint"));
  }

  private static void checkSolve(Path root, JsonObject result) {
    var review =
        new JsonObject(
            Map.of("offers", new JsonArray(List.of(result)), "open", new JsonObject(Map.of())));
    run(
        root,
        List.of("--json", "check-solve", "--snapshot", SNAPSHOT, "--registry", REGISTRY),
        new ByteArrayInputStream(CanonicalJson.write(review)));
  }

  private static String run(Path root, List<String> arguments, InputStream input) {
    var stdout = new ByteArrayOutputStream();
    var stderr = new ByteArrayOutputStream();
    int code =
        Ae.run(
            arguments,
            root,
            input,
            new Ae.Output(new PrintStream(stdout), new PrintStream(stderr), Ansi.OFF));
    assertEquals(
        SUCCESS_EXIT_CODE,
        code,
        stderr.toString(StandardCharsets.UTF_8) + stdout.toString(StandardCharsets.UTF_8));
    return stdout.toString(StandardCharsets.UTF_8);
  }

  private static void planAccepted(Path root, Path destination) throws Exception {
    String output =
        run(
            root,
            List.of(
                "--json",
                "plan",
                "--assembly",
                "bay",
                "--snapshot",
                SNAPSHOT,
                "--registry",
                REGISTRY),
            InputStream.nullInputStream());
    assertFalse(output.contains("AE3005"));
    assertTrue(Files.exists(destination));
    var checkpoint = WorkerListFixtures.checkpoint(root, editorInputs());
    var problem =
        WorkerSolve.prepare(checkpoint, "bay.rail", new Name("route")).orElseThrow().problem();
    var bytes = problem.element().dataFile(new Name("answer"));
    byte[] payload = new byte[bytes.remaining()];
    bytes.get(payload);
    assertArrayEquals(new byte[] {1, 2, 3}, payload);
  }

  private static EditorInputs editorInputs() {
    return new EditorInputs(
        Optional.of(new DigestPrefix(SNAPSHOT)), Optional.of(new DigestPrefix(REGISTRY)));
  }
}
