package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Collectors;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Checks what a broken kit does to the commands and the editor of a site that names one.
class KitRefusalTest {
  private static final String BROKEN =
      """
      kit plain {
        version = 1
        roles = { deck = "minecraft:stone" }
        legend = { d = dekc }
      }
      """;
  private static final String SOUND =
      """
      kit plain {
        version = 1
        roles = { deck = "minecraft:stone" }
        legend = { d = deck }
      }
      """;
  private static final List<String> SOLVE =
      List.of("--json", "solve", "track", "--component", "fixture.transport", "--solver", "route");
  private static final List<String> STALE = List.of("--json", "solve", "--stale");
  private static final String REGISTRY = "0fd2";

  @TempDir Path site;

  @Test
  void solveIsRefusedByABrokenKitWithNoJobStarted() throws Exception {
    install(BROKEN);
    refused(SOLVE);

    // The same command runs its solver once the kit is repaired, so the kit alone refused it.
    Files.writeString(kit(), SOUND);
    Files.writeString(site.resolve("solve-done"), "");
    var out = new ByteArrayOutputStream();
    assertEquals(0, run(SOLVE, out), out.toString(StandardCharsets.UTF_8));
    assertTrue(Files.exists(site.resolve(".ae/jobs")));
  }

  @Test
  void solvingWhatIsStaleIsRefusedByABrokenKitWithNoJobStarted() throws Exception {
    install(BROKEN);
    refused(STALE);

    Files.writeString(kit(), SOUND);
    var out = new ByteArrayOutputStream();
    assertEquals(0, run(STALE, out), out.toString(StandardCharsets.UTF_8));
  }

  @Test
  void anEditorClearsAKitsFindingsWhenTheKitIsRepaired() throws Exception {
    install(BROKEN);
    String design = site.resolve("track.ae").toUri().toString();
    String kit = kit().toUri().toString();

    try (var session = LspContextProcessTest.Session.start(site, List.of())) {
      session.initialize(false);
      JsonObject inKit = publication(session, kit, "AE2602");
      // The word `dekc`, from its first character to the one past its last.
      assertTrue(
          text(inKit)
              .contains(
                  "\"range\":{\"end\":{\"character\":21,\"line\":3},"
                      + "\"start\":{\"character\":17,\"line\":3}}"),
          text(inKit));
      JsonObject atMember = publication(session, design, "AE2340");
      assertTrue(text(atMember).contains("\"relatedInformation\""), text(atMember));
      assertTrue(text(atMember).contains(kit), text(atMember));

      Files.writeString(kit(), SOUND);
      session.send(
          "{\"jsonrpc\":\"2.0\",\"method\":\"workspace/didChangeWatchedFiles\",\"params\":"
              + "{\"changes\":[{\"uri\":\""
              + kit
              + "\",\"type\":2}]}}");
      publication(session, kit, "\"diagnostics\":[]");
      session.shutdown();
    }
  }

  @Test
  void anOpenKitsTextIsJudgedInPlaceOfItsSavedFileUntilItCloses() throws Exception {
    install(BROKEN);
    String kit = kit().toUri().toString();

    try (var session = LspContextProcessTest.Session.start(site, List.of())) {
      session.initialize(false);
      publication(session, kit, "AE2602");
      session.send(open(kit, 7, SOUND));
      JsonObject opened = publication(session, kit, "\"diagnostics\":[]");
      assertTrue(text(opened).contains("\"version\":7"), text(opened));
      // The request shows that the server holds the open text, which has no mistake.
      String formatted =
          text(
              session.request(
                  "textDocument/formatting",
                  "{\"textDocument\":{\"uri\":\""
                      + kit
                      + "\"},\"options\":{\"tabSize\":2,\"insertSpaces\":true}}"));
      assertTrue(formatted.contains("legend = { d = deck }"), formatted);

      session.send(
          "{\"jsonrpc\":\"2.0\",\"method\":\"textDocument/didClose\",\"params\":{\"textDocument\":"
              + "{\"uri\":\""
              + kit
              + "\"}}}");
      JsonObject closed = publication(session, kit, "AE2602");

      assertFalse(closed.members().containsKey("version"), text(closed));
      session.shutdown();
    }
  }

  /// An open kit that no file can be read at is one that is not saved yet, so the server goes on
  /// and judges its text.
  @Test
  void anEditorJudgesAnOpenKitAtAPathThatHoldsNoFile() throws Exception {
    install(SOUND);
    Path below = Files.createDirectories(site.resolve("data/kits/sub"));
    Files.writeString(below.resolve("a.aekit"), SOUND);
    List<String> unsaved =
        List.of(
            kit().resolve("y.aekit").toUri().toString(),
            site.resolve("data/kits/" + "n".repeat(300) + ".aekit").toUri().toString(),
            below.resolve("a.aekit").toUri().toString());

    try (var session = LspContextProcessTest.Session.start(site, List.of())) {
      session.initialize(false);
      for (String kit : unsaved.subList(0, 2)) {
        session.send(open(kit, 1, BROKEN));
        publication(session, kit, "AE2602");
      }
      String moved = unsaved.get(2);
      session.send(open(moved, 1, "section deck {}\n"));
      publication(session, moved, "AE2600");

      // The folder of the open kit gives way to a file of its name.
      Files.delete(below.resolve("a.aekit"));
      Files.delete(below);
      Files.writeString(below, "");
      session.send(
          "{\"jsonrpc\":\"2.0\",\"method\":\"textDocument/didChange\",\"params\":{\"textDocument\":"
              + "{\"uri\":\""
              + moved
              + "\",\"version\":2},\"contentChanges\":[{\"text\":"
              + quoted(BROKEN)
              + "}]}}");

      publication(session, moved, "AE2602");
      session.shutdown();
    }
  }

  private static String open(String uri, int version, String text) {
    return "{\"jsonrpc\":\"2.0\",\"method\":\"textDocument/didOpen\",\"params\":{\"textDocument\":"
        + "{\"uri\":\""
        + uri
        + "\",\"languageId\":\"aekit\",\"version\":"
        + version
        + ",\"text\":"
        + quoted(text)
        + "}}}";
  }

  private static String quoted(String text) {
    return new String(CanonicalJson.write(new JsonString(text)), StandardCharsets.UTF_8);
  }

  @Test
  void anEditorWithARegistryAndNoSnapshotJudgesTheBlocksOfAKit() throws Exception {
    install(SOUND.replace("minecraft:stone", "fixture:unlisted"));
    copyRegistry();
    String kit = kit().toUri().toString();

    try (var session = LspContextProcessTest.Session.start(site, List.of("--registry", REGISTRY))) {
      session.initialize(false);
      JsonObject inKit = publication(session, kit, "AE2601");
      assertTrue(text(inKit).contains("unlisted_block"), text(inKit));
      session.shutdown();
    }
  }

  private void copyRegistry() throws IOException {
    Path stored =
        Path.of(System.getProperty("assembly.fixtureRoot"), "plan-directory/one-box/.ae/registry");
    Path destination = Files.createDirectories(site.resolve(".ae/registry"));
    try (var files = Files.list(stored)) {
      for (Path file : files.toList()) {
        Files.copy(file, destination.resolve(file.getFileName()));
      }
    }
  }

  /// Waits for the diagnostics of one document that hold a given text.
  private static JsonObject publication(
      LspContextProcessTest.Session session, String uri, String holding) throws Exception {
    return session.notification(
        "textDocument/publishDiagnostics",
        value -> text(value).contains("\"uri\":\"" + uri + "\"") && text(value).contains(holding));
  }

  private static String text(JsonObject value) {
    return new String(CanonicalJson.write(value), StandardCharsets.UTF_8);
  }

  private void refused(List<String> command) throws IOException {
    var out = new ByteArrayOutputStream();
    assertEquals(1, run(command, out));
    String events = out.toString(StandardCharsets.UTF_8);
    assertTrue(events.contains("\"event\":\"refused\""), events);
    assertTrue(events.contains("unreadable_kit"), events);
    assertTrue(events.contains("undeclared_role"), events);
    assertTrue(Files.notExists(site.resolve(".ae/jobs")), "no job");
  }

  private int run(List<String> command, ByteArrayOutputStream out) {
    var err = new ByteArrayOutputStream();
    return Ae.run(command, site, new PrintStream(out), new PrintStream(err));
  }

  private Path kit() {
    return site.resolve("data/kits/lamp.aekit");
  }

  /// A site whose one element has a solver and names a kit by its raw data member.
  private void install(String kit) throws Exception {
    var mapping = WorkerListFixtures.install(site, WorkerListFixtures.Variant.SOLVE);
    String components =
        mapping.entrySet().stream()
            .filter(entry -> !entry.getKey().equals("fixture.roads"))
            .map(entry -> "\"" + entry.getKey() + "\":\"" + entry.getValue() + "\"")
            .collect(Collectors.joining(","));
    Files.writeString(
        site.resolve("ae.lock"), "{\"components\":{" + components + "},\"libraries\":{}}");
    Files.writeString(
        site.resolve("site.ae"),
        """
        site town {
          language = 1
          dimension = "minecraft:overworld"
          bounds = { min = [0, 0, 0] max = [9, 9, 9] }
          uses = ["fixture.transport"]
        }
        """);
    Files.writeString(
        site.resolve("track.ae"), "transport track {\n  raw = \"kits/lamp.aekit\"\n}\n");
    Files.createDirectories(kit().getParent());
    Files.writeString(kit(), kit);
  }
}
