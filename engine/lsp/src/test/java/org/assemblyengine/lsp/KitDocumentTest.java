package org.assemblyengine.lsp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.assemblyengine.canonical.json.CanonicalJson;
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

/// A kit is formatted from the text the client holds open, and a compile reads that text. No file
/// of a locked library, kit or design, is formatted.
class KitDocumentTest {
  @TempDir Path site;

  @Test
  void anOpenKitIsFormattedAndStartsACompileAtEachStep() throws Exception {
    JsonString kit = install();

    try (var client = new FramedEditorClient(EditorWorkspaceTest.BOTH)) {
      initialize(client);
      String text = "section deck { rows = [\"ab\", \"cd\"] }\n";
      // The first request answers once the first compile has, so no later frame is that compile's.
      client.write(request(2, "textDocument/documentSymbol", uri("floor.ae")));
      response(client, 2);
      int compiles = client.scheduledCompiles();

      client.write(notification("textDocument/didOpen", opened(kit, text)));
      client.write(notification("textDocument/didChange", changed(kit, text)));
      client.write(notification("textDocument/didSave", uri(kit)));
      client.write(formatting(3, kit));

      assertEquals(
          new JsonString("section deck {\n  rows = [\n    \"ab\",\n    \"cd\"\n  ]\n}\n"),
          newText(response(client, 3)));
      assertEquals(compiles + 3, client.scheduledCompiles());

      client.write(request(4, "textDocument/documentSymbol", uri(kit)));
      assertEquals(
          JsonRpc.result(new JsonInteger(4), new JsonArray(List.of())), response(client, 4));

      client.write(notification("textDocument/didClose", uri(kit)));
      client.write(formatting(5, kit));
      assertEquals(invalid(5), response(client, 5));
      assertEquals(compiles + 4, client.scheduledCompiles());

      stop(client, 6);
    }
  }

  @Test
  void anOpenKitHasNoQuickFixAndNoRename() throws Exception {
    JsonString kit = install();

    try (var client = new FramedEditorClient(EditorWorkspaceTest.BOTH)) {
      initialize(client);
      client.write(notification("textDocument/didOpen", opened(kit, "section deck {}\n")));
      var start =
          new JsonObject(Map.of("line", new JsonInteger(0), "character", new JsonInteger(0)));
      var at = object("textDocument", object("uri", kit), "position", start);
      var whole =
          object("textDocument", object("uri", kit), "range", object("start", start, "end", start));
      var members = new TreeMap<>(whole.members());
      members.put("context", object("diagnostics", new JsonArray(List.of())));

      client.write(request(2, "textDocument/codeAction", new JsonObject(members)));
      assertEquals(noEdit(2), response(client, 2));
      client.write(request(3, "textDocument/prepareRename", at));
      assertEquals(JsonRpc.result(new JsonInteger(3), JsonNull.NULL), response(client, 3));
      var renaming = new TreeMap<>(at.members());
      renaming.put("newName", new JsonString("other"));
      client.write(request(4, "textDocument/rename", new JsonObject(renaming)));
      assertEquals(
          JsonRpc.error(
              new JsonInteger(4),
              -32803,
              "Only a name that is local to an element can be renamed."),
          response(client, 4));
      stop(client, 5);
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

  /// The lock holds the digest of a library's saved files, so what an editor holds of one of them
  /// is compiled without the library being refused for differing from that digest.
  @Test
  void anOpenKitOfALockedLibraryIsCompiledAndTheLockIsCheckedAgainstTheSavedFiles()
      throws Exception {
    OneBoxEditorSite.copyTo(site);
    Path saved = installLibrary().resolve("data/kits/deck.aekit");
    var kit = new JsonString(saved.toUri().toString());

    try (var client = new FramedEditorClient(EditorWorkspaceTest.BOTH)) {
      initialize(client);
      // A syntax mistake, which the saved file does not have.
      client.write(notification("textDocument/didOpen", opened(kit, "section saved {} !\n")));
      client.write(request(2, "textDocument/documentSymbol", uri(kit)));
      String compiled = until(client, 2);

      assertTrue(compiled.contains("AE1001"), compiled);
      assertTrue(!compiled.contains("fingerprint_mismatch"), compiled);

      Files.writeString(saved, "section saved {}\n");
      client.write(notification("textDocument/didSave", uri(kit)));
      client.write(request(3, "textDocument/documentSymbol", uri(kit)));
      String resaved = until(client, 3);

      assertTrue(resaved.contains("fingerprint_mismatch"), resaved);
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

  @Test
  void aLibraryDesignFileWithTheWrongDigestHasNoEdit() throws Exception {
    OneBoxEditorSite.copyTo(site);
    Path library = installLibrary();
    Files.writeString(library.resolve("shared.ae"), "cells other {}\n");

    assertNoEditOfAnUnreadDesign(library);
  }

  @Test
  void aLibraryDesignFileBesideAMissingComponentHasNoEdit() throws Exception {
    OneBoxEditorSite.copyTo(site);
    Path library = installLibrary();
    String lock = Files.readString(site.resolve("ae.lock"));
    Files.writeString(
        site.resolve("ae.lock"),
        lock.replace(
            "\"components\": {}",
            "\"components\": {\"fixture.absent\": \"sha256:" + "0".repeat(64) + "\"}"));

    assertNoEditOfAnUnreadDesign(library);
  }

  @Test
  void aKitInASolvedDirectoryIsNoDocument() throws Exception {
    OneBoxEditorSite.copyTo(site);
    Path library = installLibrary();
    var kits =
        List.of(site.resolve("data/solved/deck.aekit"), library.resolve("data/solved/deck.aekit"));
    for (Path kit : kits) {
      Files.createDirectories(kit.getParent());
      Files.writeString(kit, "section saved {}\n");
    }

    try (var client = new FramedEditorClient(EditorWorkspaceTest.BOTH)) {
      initialize(client);
      int id = 2;
      for (Path kit : kits) {
        var address = new JsonString(kit.toUri().toString());
        client.write(notification("textDocument/didOpen", opened(address, "section s {}")));
        client.write(formatting(id, address));
        assertEquals(invalid(id), response(client, id));
        id++;
      }
      stop(client, id);
    }
  }

  @Test
  void anOpenDocumentStaysTheClientsAfterItsLibraryLeavesTheLock() throws Exception {
    OneBoxEditorSite.copyTo(site);
    Path library = installLibrary();
    var design = new JsonString(library.resolve("shared.ae").toUri().toString());
    var kit = new JsonString(library.resolve("data/kits/deck.aekit").toUri().toString());
    String text = Files.readString(library.resolve("shared.ae"));

    try (var client = new FramedEditorClient(EditorWorkspaceTest.BOTH)) {
      initialize(client);
      client.write(notification("textDocument/didOpen", opened(design, text)));
      client.write(notification("textDocument/didOpen", opened(kit, "section saved {}")));
      // The answer shows that both documents were opened while the lock still named the library.
      assertAnswered(client, 2);
      Files.writeString(site.resolve("ae.lock"), "{\"components\": {}, \"libraries\": {}}");

      // Each request is refused while the server waits for the text of an open document.
      loseText(client);
      client.write(notification("textDocument/didChange", changed(design, text)));
      client.write(notification("textDocument/didClose", uri(kit)));
      assertAnswered(client, 3);

      int compiles = client.scheduledCompiles();
      client.write(notification("textDocument/didSave", uri(design)));
      assertAnswered(client, 4);
      assertEquals(compiles + 1, client.scheduledCompiles());

      client.write(notification("textDocument/didClose", uri(design)));
      loseText(client);
      assertAnswered(client, 5);
      stop(client, 6);
    }
  }

  /// Asks for the edits of the library's design file, which the compile has not read.
  private void assertNoEditOfAnUnreadDesign(Path library) throws Exception {
    var design = new JsonString(library.resolve("shared.ae").toUri().toString());

    try (var client = new FramedEditorClient(EditorWorkspaceTest.BOTH)) {
      initialize(client);
      // Only a file the compile did not read is refused here.
      client.write(request(2, "textDocument/documentSymbol", uri(design)));
      assertEquals(invalid(2), response(client, 2));
      client.write(formatting(3, design));
      assertEquals(noEdit(3), response(client, 3));
      stop(client, 4);
    }
  }

  /// Sends a body that is no message, and waits for the server to ask for its documents' text.
  private static void loseText(FramedEditorClient client) throws Exception {
    client.writeBody("{".getBytes(StandardCharsets.US_ASCII));
    var resync = new JsonString("ae/resync");
    while (!resync.equals(client.read().members().get("method"))) {
      // The parse error and the diagnostics of a finished compile come first.
    }
  }

  private void assertAnswered(FramedEditorClient client, int id) throws Exception {
    client.write(request(id, "textDocument/documentSymbol", uri("floor.ae")));
    JsonObject answer = response(client, id);
    assertTrue(answer.members().containsKey("result"), answer::toString);
  }

  /// A full replacement of an opened document's text, at the version after the one it opened with.
  private static JsonObject changed(JsonString uri, String text) {
    var document = object("uri", uri, "version", new JsonInteger(2));
    var changes = new JsonArray(List.of(object("text", new JsonString(text))));
    return object("textDocument", document, "contentChanges", changes);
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

  /// Every frame up to the response to a request, as text.
  private static String until(FramedEditorClient client, int id) throws Exception {
    var read = new StringBuilder();
    JsonObject frame = client.read();
    read.append(new String(CanonicalJson.write(frame), StandardCharsets.UTF_8));
    while (!new JsonInteger(id).equals(frame.members().get("id"))) {
      frame = client.read();
      read.append(new String(CanonicalJson.write(frame), StandardCharsets.UTF_8));
    }
    return read.toString();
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
