package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/// A component that gives blocks no plan can hold costs each element its own cells and a finding.
/// The command and both servers go on with the rest of the site.
class BadBlockSiteTest {
  private static final Path FIXTURES =
      Path.of(System.getProperty("assembly.fixtureRoot"), "lowering");
  private static final Path STORED = FIXTURES.resolve("base").resolve("site").resolve(".ae");
  private static final Path CASE = FIXTURES.resolve("bad-blocks").resolve("site");
  private static final List<String> INPUTS = List.of("--snapshot", "bda5", "--registry", "9e13");
  // As many elements as the case's findings file has lines.
  private static final int BAD_ELEMENTS = 10;

  @TempDir Path site;

  @BeforeEach
  void copySite() throws IOException {
    copy(STORED, site.resolve(".ae"));
    copy(CASE, site);
  }

  @Test
  void aPlanReportsEachBadBlockAndKeepsTheOtherElements() throws IOException {
    var out = new ByteArrayOutputStream();
    var err = new ByteArrayOutputStream();

    int status =
        Ae.run(
            Stream.concat(Stream.of("plan"), INPUTS.stream()).toList(),
            site,
            new PrintStream(out, true, StandardCharsets.UTF_8),
            new PrintStream(err, true, StandardCharsets.UTF_8));

    String printed = out.toString(StandardCharsets.UTF_8) + err.toString(StandardCharsets.UTF_8);
    assertEquals(0, status, printed);
    assertEquals(BAD_ELEMENTS, printed.split("AE3003", -1).length - 1, printed);

    String order;
    try (Stream<Path> made = Files.list(site.resolve(".ae").resolve("plans"))) {
      order = Files.readString(made.findFirst().orElseThrow().resolve("order.json"));
    }
    // `good`, and the two cells of `host`.
    assertEquals("{\"units\":[[[0,0,2]],[[0,0,4]],[[1,0,4]]]}", order.strip());
  }

  @ParameterizedTest
  @ValueSource(strings = {"lsp", "serve"})
  void aServerPublishesEachBadBlockAndStaysUp(String protocol) throws Exception {
    Path design = site.resolve("bad.ae");

    try (var session = LspContextProcessTest.Session.start(site, protocol, INPUTS)) {
      session.initialize(false);
      session.send(
          "{\"jsonrpc\":\"2.0\",\"method\":\"textDocument/didOpen\",\"params\":{\"textDocument\":"
              + "{\"uri\":\""
              + design.toUri()
              + "\",\"languageId\":\"ae\",\"version\":1,\"text\":"
              + text(new JsonString(Files.readString(design)))
              + "}}}");

      JsonObject published =
          session.notification(
              "textDocument/publishDiagnostics",
              value -> text(value).contains("\"AE3003\"") && text(value).contains("bad.ae"));
      assertEquals(
          BAD_ELEMENTS, text(published).split("\"AE3003\"", -1).length - 1, text(published));

      JsonObject elements = session.request("ae/elements", null);
      assertTrue(text(elements).contains("\"lowered\":true"), text(elements));
      session.shutdown();
      assertTrue(
          session.received().stream().noneMatch(message -> text(message).contains("stopped")),
          () -> "the compile process went on: " + session.received());
    }
  }

  private static String text(JsonValue value) {
    return new String(CanonicalJson.write(value), StandardCharsets.UTF_8);
  }

  private static void copy(Path from, Path to) throws IOException {
    try (Stream<Path> files = Files.walk(from)) {
      for (Path file : files.filter(Files::isRegularFile).sorted().toList()) {
        Path target = to.resolve(from.relativize(file).toString());
        Files.createDirectories(target.getParent());
        Files.copy(file, target);
      }
    }
  }
}
