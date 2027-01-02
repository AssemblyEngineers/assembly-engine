package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.canonical.json.ReadResult;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;

/// Runs every case of `engine/conformance/fixtures/guide`: `ae guide` and `ae validate`, each in
/// the world that the case names or in an empty folder. Both commands only read, so each run must
/// leave every file as it was and ask for no connection. It enumerates the directory, so a new case
/// is run without being listed, and it fails when the directory holds none.
class GuideConformanceTest {
  private static final Path FIXTURES = Path.of(System.getProperty("assembly.fixtureRoot"));
  private static final Path GUIDE = FIXTURES.resolve("guide");

  @TestFactory
  Stream<DynamicTest> everyCase() throws IOException {
    List<Path> cases;
    try (Stream<Path> entries = Files.list(GUIDE.resolve("cases"))) {
      cases = entries.filter(Files::isDirectory).sorted().toList();
    }

    assertFalse(cases.isEmpty(), "the guide fixtures hold no case");
    return cases.stream()
        .map(directory -> dynamicTest(directory.getFileName().toString(), () -> run(directory)));
  }

  private static void run(Path directory) throws IOException {
    Path work = Files.createTempDirectory("guide-case");
    try {
      for (String world : CaseFiles.text(directory.resolve("world.txt")).lines().toList()) {
        lay(GUIDE.resolve("worlds").resolve(world), work);
      }
      var before = CaseFiles.read(work);

      List<String> arguments = CaseFiles.lines(directory.resolve("command.txt"));
      var watch = new ConnectionWatch();
      CaseFiles.Run run = watch.run(arguments, work);

      assertEquals(expected(directory, "stdout.txt"), run.out(), "stdout");
      assertEquals(expected(directory, "stderr.txt"), run.err(), "stderr");
      assertEquals(
          CaseFiles.text(directory.resolve("exit.txt")).strip(),
          Integer.toString(run.status()),
          "exit status");
      assertTrue(watch.requests().isEmpty(), "requests sent: " + watch.requests());
      // Help does not go with --json and finds nothing.
      if (!arguments.getFirst().equals("--json") && !arguments.contains("--help")) {
        assertEquals(
            CaseFiles.text(directory.resolve("findings.txt")).lines().toList(),
            findings(arguments, work),
            "findings");
      }
      CaseFiles.assertSameFiles(before, CaseFiles.read(work));
    } finally {
      CaseFiles.delete(work);
    }
  }

  /// The findings of a case that prints text, read from the events of the same command. The text
  /// explains a finding without naming its cause, so it cannot show that the cause is right. A
  /// refused command line has no events, only one line that starts with the code and the cause.
  private static List<String> findings(List<String> arguments, Path work) {
    var command = new ArrayList<>(arguments);
    command.remove("--short");
    command.addFirst("--json");
    CaseFiles.Run run = CaseFiles.run(command, work);
    if (run.status() == ExitCode.USAGE.status()) {
      return List.of(run.err().substring(0, run.err().indexOf(':')) + " - -");
    }

    var found = new ArrayList<String>();
    for (String line : run.printed().lines().toList()) {
      JsonObject event = object(line);
      JsonValue holder = event.members().getOrDefault("result", event);
      if (holder instanceof JsonObject(Map<String, JsonValue> members)
          && members.get("findings") instanceof JsonArray(List<JsonValue> findings)) {
        findings.forEach(finding -> found.add(stated((JsonObject) finding)));
      }
    }
    return found;
  }

  private static JsonObject object(String line) {
    ReadResult read = CanonicalJson.readValue(line.getBytes(StandardCharsets.UTF_8));
    return (JsonObject) assertInstanceOf(ReadResult.Accepted.class, read, line).value();
  }

  /// Writes a finding as `findings.txt` does: code, cause, path or `-`, line:column or `-`.
  private static String stated(JsonObject finding) {
    String line = member(finding, "line");
    String position = line.equals("-") ? line : line + ":" + member(finding, "column");
    return String.join(
        " ", member(finding, "code"), member(finding, "cause"), member(finding, "path"), position);
  }

  private static String member(JsonObject finding, String name) {
    JsonValue value = finding.members().get(name);
    if (value instanceof JsonString(String text)) {
      return text;
    }
    return value instanceof JsonInteger(long number) ? Long.toString(number) : "-";
  }

  private static String expected(Path directory, String name) throws IOException {
    return CaseFiles.text(directory.resolve(name)).replace("{version}", ToolVersion.current());
  }

  /// Lays out a world. Its `store.txt` names the stores of other fixtures whose extensions, world
  /// snapshots and block lists it uses, so that no second copy of them is kept. A world may hold
  /// files, stores or both.
  private static void lay(Path world, Path work) throws IOException {
    assertTrue(Files.isDirectory(world), "no world " + world);
    if (Files.isDirectory(world.resolve("files"))) {
      CaseFiles.copy(world.resolve("files"), work);
    }
    for (String store : CaseFiles.text(world.resolve("store.txt")).lines().toList()) {
      CaseFiles.copy(FIXTURES.resolve(store), work.resolve(".ae-world"));
    }
  }
}
