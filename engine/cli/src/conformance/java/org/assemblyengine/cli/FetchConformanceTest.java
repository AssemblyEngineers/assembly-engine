package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Stream;
import org.assemblyengine.engine.apply.JsonPaths;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.api.io.TempDir;

/// Runs every case of `engine/conformance/fixtures/fetch` through the `ae` command against a fake
/// sync mod: standard output, standard error, the exit status, the requests the mod received, the
/// files left on disk, and the findings a text run prints. It enumerates the directory, so a new
/// case is run without being listed, and it fails when the directory holds none. The requests
/// follow the sync protocol's transport rules.
class FetchConformanceTest {
  private static final Path FIXTURES = Path.of(System.getProperty("assembly.fixtureRoot"));
  private static final Path CASES = FIXTURES.resolve("fetch");

  @TestFactory
  Stream<DynamicTest> everyCase() throws IOException {
    List<Path> cases;
    try (Stream<Path> entries = Files.list(CASES)) {
      cases = entries.filter(Files::isDirectory).sorted().toList();
    }

    assertFalse(cases.isEmpty(), "the fetch fixtures hold no case");
    return cases.stream()
        .map(
            directory ->
                dynamicTest(directory.getFileName().toString(), () -> run(directory, false)));
  }

  @Test
  void sharedFetchesUseTheWorldStoreFromAnotherDimension() throws IOException {
    run(CASES.resolve("snapshot-json"), true);
    run(CASES.resolve("registry-json"), true);
  }

  @Test
  void pendingPublicationBlocksFetchBeforeServerAccess(@TempDir Path root) throws IOException {
    CaseFiles.world(root, "minecraft:overworld");
    addSibling(root);
    var marker = ".ae-world/.protection-shares-pending";
    Files.writeString(root.resolve(marker), "pending");
    for (var name : List.of("snapshot-json", "registry-json")) {
      var arguments = CaseFiles.lines(CASES.resolve(name).resolve("command.txt"));
      var run = CaseFiles.run(arguments, root);
      assertEquals(ExitCode.REFUSED.status(), run.status(), run::printed);
      assertTrue(run.printed().contains(marker), run::printed);
      assertEquals("pending", Files.readString(root.resolve(marker)));
      assertFalse(Files.exists(root.resolve(".ae-world/snapshots")));
      assertFalse(Files.exists(root.resolve(".ae-world/registry")));
    }
  }

  /// Sort the sibling first and invoke fetch from its directory. Only the other assembly
  /// declares the requested dimension.
  static void addSibling(Path root) throws IOException {
    var sibling = Files.createDirectory(root.resolve("amber"));
    Files.writeString(
        sibling.resolve("assembly.ae"),
        "assembly amber { dimension = \"minecraft:the_nether\" "
            + "bounds = { min = [0,0,0] max = [15,15,15] } }");
    Files.writeString(
        root.resolve(".ae-world/format.json"),
        "{\"features\":[\"shared_claims\"],\"format\":2,\"world\":\"hall\"}");
  }

  private void run(Path directory, boolean shared) throws IOException {
    Path work = Files.createTempDirectory("fetch-case");
    byte[] answer = answerBody(directory);
    try (var server =
            new FakeServer(
                answerStatus(directory), answer, infoStatus(directory), infoBody(directory));
        var closed = new ClosedPort()) {
      Map<String, String> placeholders =
          Map.of(
              "{port}",
              Integer.toString(server.port()),
              "{closed}",
              Integer.toString(closed.port()),
              "{site}",
              JsonPaths.inString(work.toString()),
              "{version}",
              ToolVersion.current());
      Map<String, byte[]> expectedFiles =
          new TreeMap<>(CaseFiles.world(work, "minecraft:overworld"));
      if (shared) {
        addSibling(work);
        expectedFiles.putAll(CaseFiles.read(work));
        expectedFiles.put(".ae-world/ownership/lock", new byte[0]);
      }
      if (Files.isDirectory(directory.resolve("site"))) {
        for (Map.Entry<String, byte[]> file :
            CaseFiles.read(directory.resolve("site")).entrySet()) {
          byte[] substituted = substitute(file.getValue(), placeholders);
          Files.write(work.resolve(file.getKey()), substituted);
          expectedFiles.put(file.getKey(), substituted);
        }
      }

      // A fetch that stores names the one file it adds, which holds the answer's bytes, and the
      // empty lock files it makes with a snapshot store that was not there.
      if (Files.exists(directory.resolve("stored.txt"))) {
        expectedFiles.put(store(CaseFiles.text(directory.resolve("stored.txt")).strip()), answer);
      }
      if (Files.exists(directory.resolve("locks.txt"))) {
        CaseFiles.lines(directory.resolve("locks.txt"))
            .forEach(lock -> expectedFiles.put(store(lock), new byte[0]));
      }
      List<String> arguments = CaseFiles.lines(directory.resolve("command.txt"));

      CaseFiles.Run run = CaseFiles.run(arguments, shared ? work.resolve("amber") : work);

      CaseFiles.assertOutputs(
          directory, arguments, run, text -> store(substitute(text, placeholders)));
      assertEquals(
          CaseFiles.text(directory.resolve("request.txt")).stripTrailing(),
          String.join("\n", server.requests()),
          "requests the mod received");
      CaseFiles.assertSameFiles(expectedFiles, CaseFiles.read(work));
    } finally {
      CaseFiles.delete(work);
    }
  }

  /// Only the store prefix changes in the fetch's file and output paths.
  private static String store(String path) {
    return path.replace(".ae/", ".ae-world/");
  }

  // The answer's body: a file of the case, or a file of another fixture tree that the case names by
  // its path under `engine/conformance/fixtures`, or none.
  private byte[] answerBody(Path directory) throws IOException {
    if (Files.exists(directory.resolve("answer.json"))) {
      return Files.readAllBytes(directory.resolve("answer.json"));
    }
    if (Files.exists(directory.resolve("answer.from"))) {
      String from = CaseFiles.text(directory.resolve("answer.from")).strip();
      return Files.readAllBytes(FIXTURES.resolve(from));
    }
    return new byte[0];
  }

  // The body of the answer to the info: the file a case names by its path under
  // `engine/conformance/fixtures`, or the info of the streamed fetch fixtures, which a mod of the
  // engine's protocol answers.
  private byte[] infoBody(Path directory) throws IOException {
    Path named = directory.resolve("info.from");
    String from =
        Files.exists(named) ? CaseFiles.text(named).strip() : "streamed-fetch/info/response.json";
    return Files.readAllBytes(FIXTURES.resolve(from));
  }

  // The status of the answer to the info; a case with no `info.status` is answered 200.
  private int infoStatus(Path directory) throws IOException {
    Path status = directory.resolve("info.status");
    return Files.exists(status) ? Integer.parseInt(CaseFiles.text(status).strip()) : 200;
  }

  // The answer's status; a case with no `answer.status` is answered 200.
  private int answerStatus(Path directory) throws IOException {
    Path status = directory.resolve("answer.status");
    return Files.exists(status) ? Integer.parseInt(CaseFiles.text(status).strip()) : 200;
  }

  private String substitute(String text, Map<String, String> placeholders) {
    String result = text;
    for (Map.Entry<String, String> placeholder : placeholders.entrySet()) {
      result = result.replace(placeholder.getKey(), placeholder.getValue());
    }
    return result;
  }

  private byte[] substitute(byte[] bytes, Map<String, String> placeholders) {
    return substitute(new String(bytes, StandardCharsets.UTF_8), placeholders)
        .getBytes(StandardCharsets.UTF_8);
  }
}
