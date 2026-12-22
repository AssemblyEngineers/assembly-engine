package org.assemblyengine.lsp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonBoolean;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// A kit is formatted from the text the client holds open, and is otherwise no document of the
/// server's: it starts no compile and answers no other request. No file of a locked library, kit or
/// design, is formatted.
class KitDocumentTest {
  @TempDir Path site;

  @Test
  void anOpenKitIsFormattedAndStartsNoCompile() throws Exception {
    JsonString kit = install();

    try (var client = new FramedEditorClient(EditorWorkspaceTest.BOTH)) {
      initialize(client);
      String text = "section deck { rows = [\"ab\", \"cd\"] }\n";
      // The first request answers once the first compile has, so no later frame is that compile's.
      client.write(request(2, "textDocument/documentSymbol", uri("floor.ae")));
      response(client, 2);
      int compiles = client.scheduledCompiles();

      client.write(notification("textDocument/didOpen", opened(kit, text)));
      client.write(notification("textDocument/didSave", uri(kit)));
      client.write(formatting(3, kit));

      assertEquals(
          new JsonString("section deck {\n  rows = [\n    \"ab\",\n    \"cd\"\n  ]\n}\n"),
          newText(response(client, 3)));
      assertEquals(compiles, client.scheduledCompiles());

      client.write(request(4, "textDocument/documentSymbol", uri(kit)));
      assertEquals(invalid(4), response(client, 4));

      client.write(notification("textDocument/didClose", uri(kit)));
      client.write(formatting(5, kit));
      assertEquals(invalid(5), response(client, 5));
      assertEquals(compiles, client.scheduledCompiles());

      stop(client, 6);
    }
  }

  @Test
  void anOpenKitThatMatchesNoGrammarHasNoEdit() throws Exception {
    JsonString kit = install();

    try (var client = new FramedEditorClient(EditorWorkspaceTest.BOTH)) {
      initialize(client);
      client.write(notification("textDocument/didOpen", opened(kit, "section deck {")));
      client.write(formatting(2, kit));

      assertEquals(
          JsonRpc.result(new JsonInteger(2), new JsonArray(List.of())), response(client, 2));
      stop(client, 3);
    }
  }

  @Test
  void aKitOfALockedLibraryHasNoEditOpenOrNot() throws Exception {
    OneBoxEditorSite.copyTo(site);
    Path library = installLibrary();
    var kit = new JsonString(library.resolve("data/kits/deck.aekit").toUri().toString());

    try (var client = new FramedEditorClient(EditorWorkspaceTest.BOTH)) {
      initialize(client);
      client.write(
          notification("textDocument/didOpen", opened(kit, "section deck { rows = [\"ab\"] }\n")));
      client.write(formatting(2, kit));
      assertEquals(noEdit(2), response(client, 2));

      client.write(notification("textDocument/didClose", uri(kit)));
      client.write(formatting(3, kit));
      assertEquals(noEdit(3), response(client, 3));
      stop(client, 4);
    }
  }

  @Test
  void aDesignFileOfALockedLibraryHasNoEdit() throws Exception {
    OneBoxEditorSite.copyTo(site);
    Path library = installLibrary();
    var design = new JsonString(library.resolve("shared.ae").toUri().toString());

    try (var client = new FramedEditorClient(EditorWorkspaceTest.BOTH)) {
      initialize(client);
      client.write(formatting(2, design));

      // A file the compile did not read is refused instead, so this shows the library loaded.
      assertEquals(noEdit(2), response(client, 2));
      stop(client, 3);
    }
  }

  /// Locks one library that holds a design file and a kit, neither in canonical form, and returns
  /// its directory.
  private Path installLibrary() throws IOException {
    var files = new TreeMap<String, byte[]>();
    files.put("data/kits/deck.aekit", bytes("section saved {rows=[\"ab\"]}\n"));
    files.put("library.json", bytes("{\"uses\": []}\n"));
    files.put(
        "shared.ae",
        bytes("cells slab {box={min=[4,0,4] max=[5,0,4]} block=\"minecraft:stone\"}\n"));
    var listed =
        files.entrySet().stream()
            .<JsonValue>map(file -> listed(file.getKey(), file.getValue()))
            .toList();
    var digest = Fingerprint.of(new JsonArray(listed));
    Path library = site.resolve(".ae/libraries/" + digest.digits());

    for (var file : files.entrySet()) {
      Path target = library.resolve(file.getKey());
      Files.createDirectories(target.getParent());
      Files.write(target, file.getValue());
    }
    Files.writeString(
        site.resolve("ae.lock"),
        "{\"components\": {}, \"libraries\": {\"fixture.halls\": \"sha256:"
            + digest.digits()
            + "\"}}");
    return library;
  }

  private static byte[] bytes(String text) {
    return text.getBytes(StandardCharsets.UTF_8);
  }

  /// One file of a library as its digest lists it.
  private static JsonValue listed(String path, byte[] bytes) {
    return new JsonArray(
        List.of(new JsonString(path), new JsonString(Fingerprint.of(bytes).text())));
  }

  /// The one-box site with one kit among its data files, and that kit's address.
  private JsonString install() throws IOException {
    OneBoxEditorSite.copyTo(site);
    Path kit = site.resolve("data/kits/deck.aekit");
    Files.createDirectories(kit.getParent());
    Files.writeString(kit, "section saved {}\n");
    return new JsonString(kit.toUri().toString());
  }

  private void initialize(FramedEditorClient client) throws Exception {
    var params =
        object(
            "rootUri",
            new JsonString(site.toUri().toString()),
            "capabilities",
            new JsonObject(Map.of()));
    client.write(request(1, "initialize", params));
    client.read();
    client.write(JsonRpc.notification("initialized"));
  }

  private JsonObject uri(String path) {
    return uri(new JsonString(site.resolve(path).toUri().toString()));
  }

  private static JsonObject uri(JsonString uri) {
    return object("textDocument", object("uri", uri));
  }

  private static JsonObject opened(JsonString uri, String text) {
    var document =
        new JsonObject(
            Map.of(
                "uri",
                uri,
                "languageId",
                new JsonString("aekit"),
                "version",
                new JsonInteger(1),
                "text",
                new JsonString(text)));
    return object("textDocument", document);
  }

  /// The response to a request, past the diagnostics a compile publishes before it.
  private static JsonObject response(FramedEditorClient client, int id) throws Exception {
    JsonObject frame = client.read();
    while (!new JsonInteger(id).equals(frame.members().get("id"))) {
      frame = client.read();
    }
    return frame;
  }

  private static JsonValue newText(JsonObject response) {
    var edits = assertInstanceOf(JsonArray.class, response.members().get("result"));
    var edit = assertInstanceOf(JsonObject.class, edits.elements().getFirst());
    return edit.members().get("newText");
  }

  private static JsonObject noEdit(int id) {
    return JsonRpc.result(new JsonInteger(id), new JsonArray(List.of()));
  }

  private static JsonObject invalid(int id) {
    return JsonRpc.error(new JsonInteger(id), -32602, "Invalid params");
  }

  private static void stop(FramedEditorClient client, int id) throws Exception {
    client.write(
        new JsonObject(
            Map.of(
                "jsonrpc",
                new JsonString("2.0"),
                "id",
                new JsonInteger(id),
                "method",
                new JsonString("shutdown"))));
    assertEquals(JsonRpc.result(new JsonInteger(id), JsonNull.NULL), response(client, id));
    client.write(JsonRpc.notification("exit"));
    client.awaitExit();
  }

  private static JsonObject formatting(int id, JsonString uri) {
    var options = object("tabSize", new JsonInteger(2), "insertSpaces", JsonBoolean.TRUE);
    var params = object("textDocument", object("uri", uri), "options", options);
    return request(id, "textDocument/formatting", params);
  }

  private static JsonObject request(int id, String method, JsonObject params) {
    return new JsonObject(
        Map.of(
            "jsonrpc",
            new JsonString("2.0"),
            "id",
            new JsonInteger(id),
            "method",
            new JsonString(method),
            "params",
            params));
  }

  private static JsonObject notification(String method, JsonObject params) {
    return new JsonObject(
        Map.of(
            "jsonrpc", new JsonString("2.0"), "method", new JsonString(method), "params", params));
  }

  private static JsonObject object(String name, JsonValue value) {
    return new JsonObject(Map.of(name, value));
  }

  private static JsonObject object(
      String first, JsonValue firstValue, String second, JsonValue secondValue) {
    return new JsonObject(Map.of(first, firstValue, second, secondValue));
  }
}
