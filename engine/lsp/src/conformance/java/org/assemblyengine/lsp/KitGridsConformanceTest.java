package org.assemblyengine.lsp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.Executors;
import java.util.stream.Stream;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.editor.EditorInputs;
import org.assemblyengine.lsp.SourcePositions.Encoding;
import org.assemblyengine.workspace.EditorContext;
import org.assemblyengine.workspace.Workspace;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.api.io.TempDir;

/// Holds `ae/workspace/kit`, `ae/workspace/paint` and `ae/workspace/section` to the kit grid
/// fixtures. The workspace is never started, so every answer comes before a first compile and no
/// snapshot is retained: the engine's conformance suite holds the cases that have one.
class KitGridsConformanceTest {
  private static final Path CASES =
      Path.of(System.getProperty("assembly.fixtureRoot"), "kit-grids");

  @TempDir Path site;

  @TestFactory
  Stream<DynamicTest> everyCaseIsAnsweredAsItSays() throws IOException {
    List<Path> directories;
    try (Stream<Path> list = Files.list(CASES)) {
      directories = list.filter(Files::isDirectory).sorted().toList();
    }
    assertFalse(directories.isEmpty(), "the fixtures have cases");

    return directories.stream()
        .map(directory ->
            DynamicTest.dynamicTest(directory.getFileName().toString(), () -> run(directory)));
  }

  private void run(Path directory) throws IOException {
    Encoding encoding =
        Files.readString(directory.resolve("case.txt")).contains("UTF-16")
            ? Encoding.UTF16
            : Encoding.UTF32;
    String text = Files.readString(directory.resolve("kit.aekit"), StandardCharsets.UTF_8);
    var timer = Executors.newSingleThreadScheduledExecutor();
    var workers = Executors.newSingleThreadExecutor();
    var config =
        new EditorWorkspace.Config(
            site,
            EditorContext.start(EditorInputs.NONE),
            encoding,
            _ -> {},
            new Workspace.Threads(timer, workers),
            EditorWorkspace.StatusNotifications.OMIT,
            false);
    try (var workspace = new EditorWorkspace(config)) {
      if (Files.exists(directory.resolve("read.json"))) {
        assertEquals(json(directory.resolve("read.json")), result(read(workspace, text)));
      }
      if (Files.exists(directory.resolve("paint.json"))) {
        paint(directory, workspace, encoding, text);
      }
      if (Files.exists(directory.resolve("section.json"))
          && !Files.exists(directory.resolve("registry.json"))) {
        section(directory, workspace, text);
      }
      if (Files.exists(directory.resolve("registry.json"))) {
        assertFalse(Files.exists(directory.resolve("error.json")), "no refusal needs a snapshot");
      }
    } finally {
      timer.shutdownNow();
      workers.shutdownNow();
    }
  }

  /// Checks a paint's edits and the text they give, or its refusal.
  private static void paint(
      Path directory, EditorWorkspace workspace, Encoding encoding, String text)
      throws IOException {
    var sections = (JsonArray) json(directory.resolve("paint.json"));
    var params = new JsonObject(Map.of("text", new JsonString(text), "sections", sections));
    LspSession.Reply reply =
        KitRequests.paint(
            new LspSession.Call("ae/workspace/paint", Optional.of(params)), workspace);

    if (Files.exists(directory.resolve("error.json"))) {
      assertRefused(directory, reply);
      return;
    }

    var edits = (JsonArray) json(directory.resolve("edits.json"));
    assertEquals(new JsonObject(Map.of("edits", edits)), result(reply));
    String painted = apply(text, edits, encoding);
    assertEquals(Files.readString(directory.resolve("painted.aekit")), painted);
    assertDrawn(result(read(workspace, painted)), sections);
  }

  /// Checks a section's blocks as written, or its refusal.
  private static void section(Path directory, EditorWorkspace workspace, String text)
      throws IOException {
    var params =
        new LinkedHashMap<String, JsonValue>(
            ((JsonObject) json(directory.resolve("section.json"))).members());
    params.put("text", new JsonString(text));
    LspSession.Reply reply =
        KitRequests.section(
            new LspSession.Call("ae/workspace/section", Optional.of(new JsonObject(params))),
            workspace);

    if (Files.exists(directory.resolve("error.json"))) {
      assertRefused(directory, reply);
      return;
    }

    assertEquals(
        new JsonObject(
            Map.of("snapshot", JsonNull.NULL, "rows", json(directory.resolve("rows.json")))),
        result(reply));
  }

  private static void assertRefused(Path directory, LspSession.Reply reply) throws IOException {
    var failure = assertInstanceOf(LspSession.Failure.class, reply);
    var error = new LinkedHashMap<String, JsonValue>();
    error.put("code", new JsonInteger(failure.code()));
    error.put("message", new JsonString(failure.message()));
    failure.data().ifPresent(data -> error.put("data", data));
    assertEquals(json(directory.resolve("error.json")), new JsonObject(error));
  }

  /// The painted text reads, and each listed section has the cells that were asked for.
  private static void assertDrawn(JsonValue read, JsonArray sections) {
    var result = (JsonObject) read;
    assertEquals(new JsonArray(List.of()), result.members().get("findings"));
    var kit = (JsonObject) result.members().get("kit");
    var drawn = (JsonArray) kit.members().get("sections");
    for (JsonValue entry : sections.elements()) {
      var requested = (JsonObject) entry;
      JsonValue cells =
          drawn.elements().stream()
              .map(JsonObject.class::cast)
              .filter(
                  section -> section.members().get("name").equals(requested.members().get("name")))
              .findFirst()
              .orElseThrow()
              .members()
              .get("cells");
      assertEquals(requested.members().get("cells"), cells);
    }
  }

  private static LspSession.Reply read(EditorWorkspace workspace, String text) {
    var params = new JsonObject(Map.of("text", new JsonString(text)));
    return KitRequests.read(
        new LspSession.Call("ae/workspace/kit", Optional.of(params)), workspace);
  }

  private static JsonValue result(LspSession.Reply reply) {
    return assertInstanceOf(LspSession.Success.class, reply, reply.toString()).value();
  }

  /// Applies ascending edits from the last, so that each range is still one of the given text.
  private static String apply(String text, JsonArray edits, Encoding encoding) {
    var positions = new SourcePositions(text, encoding);
    var painted = new StringBuilder(text);
    for (JsonValue value : edits.elements().reversed()) {
      var edit = (JsonObject) value;
      var range = (JsonObject) edit.members().get("range");
      painted.replace(
          offset(positions, range.members().get("start")),
          offset(positions, range.members().get("end")),
          ((JsonString) edit.members().get("newText")).value());
    }

    return painted.toString();
  }

  private static int offset(SourcePositions positions, JsonValue position) {
    return positions.offsetAt(QueryParameters.position(position).orElseThrow()).orElseThrow();
  }

  private static JsonValue json(Path file) throws IOException {
    ReadResult read = CanonicalJson.readValue(Files.readAllBytes(file));
    return assertInstanceOf(ReadResult.Accepted.class, read, file + ": " + read).value();
  }
}
