package org.assemblyengine.lsp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.Map;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonBoolean;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// A lowerer compares a solved file with the digest of a raw data file, so an edit of that file
/// alone makes the element wait for a solve in a running editor session.
class DataFileChangeTest {
  private static final Path SOLVED_SITE =
      Path.of(System.getProperty("assembly.fixtureRoot"), "plan", "planned-solved-over-file")
          .resolve("site");

  @TempDir Path site;

  @Test
  void anEditOfARawDataFileRaisesThePendingCountWithoutARestart() throws Exception {
    install();
    Path look = site.resolve("data/pane.txt");

    try (var client = new FramedEditorClient(EditorWorkspaceTest.BOTH)) {
      initialize(client);
      assertEquals(new JsonInteger(0), pendingSolves(client));

      Files.writeString(look, "stone over dirs");
      var change =
          new JsonObject(
              Map.of("uri", new JsonString(look.toUri().toString()), "type", new JsonInteger(2)));
      client.write(
          JsonRpc.notification(
              "workspace/didChangeWatchedFiles",
              new JsonObject(Map.of("changes", new JsonArray(List.of(change))))));
      assertEquals(new JsonInteger(1), pendingSolves(client));

      client.write(request(2, "shutdown"));
      assertEquals(JsonRpc.result(new JsonInteger(2), JsonNull.NULL), client.read());
      client.write(JsonRpc.notification("exit"));
      client.awaitExit();
    }
  }

  /// The one-box site with the component, the design and the data files of the plan case over it.
  private void install() throws IOException {
    OneBoxEditorSite.copyTo(site);
    try (var paths = Files.walk(SOLVED_SITE)) {
      for (Path source : paths.filter(Files::isRegularFile).toList()) {
        Path target = site.resolve(SOLVED_SITE.relativize(source).toString());
        Files.createDirectories(target.getParent());
        Files.copy(source, target, StandardCopyOption.REPLACE_EXISTING);
      }
    }
  }

  /// Initializes a client that asks for the status of each compile.
  private void initialize(FramedEditorClient client) throws Exception {
    var status = new JsonObject(Map.of("status", JsonBoolean.TRUE));
    var experimental = new JsonObject(Map.of("ae", status));
    var params =
        new JsonObject(
            Map.of(
                "rootUri",
                new JsonString(site.toUri().toString()),
                "capabilities",
                new JsonObject(Map.of("experimental", experimental))));
    client.write(
        new JsonObject(
            Map.of(
                "jsonrpc",
                new JsonString("2.0"),
                "id",
                new JsonInteger(1),
                "method",
                new JsonString("initialize"),
                "params",
                params)));
    client.read();
    client.write(JsonRpc.notification("initialized"));
  }

  /// The pending solves of the next compile's status, past the diagnostics it publishes first.
  private static JsonValue pendingSolves(FramedEditorClient client) throws Exception {
    JsonObject frame = client.read();
    while (!new JsonString("ae/status").equals(frame.members().get("method"))) {
      frame = client.read();
    }
    var params = assertInstanceOf(JsonObject.class, frame.members().get("params"));
    var counts = assertInstanceOf(JsonObject.class, params.members().get("counts"));
    return counts.members().get("pendingSolves");
  }

  private static JsonObject request(int id, String method) {
    return new JsonObject(
        Map.of(
            "jsonrpc",
            new JsonString("2.0"),
            "id",
            new JsonInteger(id),
            "method",
            new JsonString(method)));
  }
}
