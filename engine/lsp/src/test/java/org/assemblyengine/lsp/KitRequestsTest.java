package org.assemblyengine.lsp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.WorldLayout;
import org.assemblyengine.engine.command.DigestPrefix;
import org.assemblyengine.engine.editor.EditorInputs;
import org.assemblyengine.lsp.SourcePositions.Encoding;
import org.assemblyengine.workspace.EditorContext;
import org.assemblyengine.workspace.Workspace;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// The kit requests answer from their params alone: with the findings a compile publishes for the
/// same kit, in any state of the session, and only for params of their form.
class KitRequestsTest {
  private static final Path FIXTURES = Path.of(System.getProperty("assembly.fixtureRoot"));
  private static final String KIT =
      """
      kit k {
        version = 1
        roles = { deck = "minecraft:stone" }
        legend = { d = deck }
      }

      section s {
        bay = 1
        at = [0, 0]
        rows = ["d."]
      }
      """;

  @TempDir Path site;

  @Test
  void worldHeightsReadUnsavedAssemblyKitsAndOnlyLockedLibraries() throws Exception {
    Files.writeString(site.resolve("world.ae"), "world hall { format = 2 language = 1 }");
    Files.writeString(
        Files.createDirectory(site.resolve("bay")).resolve("assembly.ae"),
        "assembly bay { dimension = \"minecraft:overworld\" "
            + "bounds = { min = [0,0,0] max = [1,1,1] } }");
    Files.writeString(
        Files.createDirectory(site.resolve(".ae-world")).resolve("format.json"),
        "{\"features\":[],\"format\":2,\"world\":\"hall\"}");
    var fingerprint = Fingerprint.of(KIT.getBytes(StandardCharsets.UTF_8));
    Files.writeString(
        site.resolve("world.lock"),
        "{\"components\":{},\"libraries\":{\"fixture.walls\":\"" + fingerprint.text() + "\"}}");
    Files.writeString(site.resolve("ae.lock"), "{\"components\":{},\"libraries\":{}}");
    String library = ".ae-world/libraries/" + fingerprint.digits() + "/data/wall.aekit";
    Files.createDirectories(site.resolve(library).getParent());
    Files.writeString(site.resolve(library), KIT);
    var timer = Executors.newSingleThreadScheduledExecutor();
    var workers = Executors.newFixedThreadPool(2);
    var config =
        new EditorWorkspace.Config(
            site,
            EditorContext.start(EditorInputs.NONE),
            Encoding.UTF16,
            _ -> {},
            new Workspace.Threads(timer, workers),
            EditorWorkspace.StatusNotifications.OMIT,
            false);
    var engine = new Engine(WorldLayout.open(site));
    try (var workspace = new EditorWorkspace(config, CompileReports.NONE, engine)) {
      var draft = worldHeights(workspace, "bay/data/kits/new.aekit");
      assertInstanceOf(LspSession.Success.class, draft);
      assertTrue(Files.notExists(site.resolve("bay/data/kits/new.aekit")));
      assertInstanceOf(LspSession.Success.class, worldHeights(workspace, library));
      assertInstanceOf(LspSession.Failure.class, worldHeights(workspace, "data/wall.aekit"));
      assertInstanceOf(
          LspSession.Failure.class, worldHeights(workspace, "bay/data/solved/a.aekit"));
      assertInstanceOf(
          LspSession.Failure.class, worldHeights(workspace, "bay/data/stores/a.aekit"));
    } finally {
      timer.shutdownNow();
      workers.shutdownNow();
    }
  }

  /// Exercise the workspace request with text that has not been written to disk.
  private static LspSession.Reply worldHeights(EditorWorkspace workspace, String path) {
    var params = new JsonObject(Map.of("path", new JsonString(path), "text", new JsonString(KIT)));
    return KitRequests.heights(
        new LspSession.Call("ae/workspace/kitHeights", Optional.of(params)), workspace);
  }

  @Test
  void heightsUseTheOpenTextAndSelectedDump() throws Exception {
    OneBoxEditorSite.copyTo(site);
    var fixture = FIXTURES.resolve("kits/surfaces");
    var dump = CanonicalJson.readValue(Files.readAllBytes(fixture.resolve("registry.json")));
    var bytes = CanonicalJson.write(assertInstanceOf(ReadResult.Accepted.class, dump).value());
    var digest = Fingerprint.of(bytes).digits();
    var store = Files.createDirectories(site.resolve(".ae/registry"));
    Files.write(store.resolve(digest + ".json"), bytes);
    var kit = Files.createDirectories(site.resolve("data/kits")).resolve("sample.aekit");
    String saved = Files.readString(fixture.resolve("kit.aekit"));
    Files.writeString(kit, saved);
    var selection = new EditorInputs(Optional.empty(), Optional.of(new DigestPrefix(digest)));
    try (var client = new FramedEditorClient(selection)) {
      client.write(
          request(
              1,
              "initialize",
              new JsonObject(
                  Map.of(
                      "rootUri",
                      new JsonString(site.toUri().toString()),
                      "capabilities",
                      new JsonObject(Map.of())))));
      client.read();
      var params =
          CanonicalJson.readValue(
              Files.readAllBytes(FIXTURES.resolve("surface-heights/request.json")));
      var fields =
          new LinkedHashMap<>(
              assertInstanceOf(
                      JsonObject.class, assertInstanceOf(ReadResult.Accepted.class, params).value())
                  .members());
      client.write(request(2, "ae/workspace/kitHeights", new JsonObject(fields)));
      var response = client.read();
      var resolved =
          assertInstanceOf(JsonObject.class, response.members().get("result"), response::toString);
      var expected =
          CanonicalJson.readValue(
              Files.readAllBytes(FIXTURES.resolve("surface-heights/result.json")));
      assertEquals(assertInstanceOf(ReadResult.Accepted.class, expected).value(), resolved);
      fields.put("text", new JsonString(saved));
      client.write(request(3, "ae/workspace/kitHeights", new JsonObject(fields)));
      assertEquals(resolved, client.read().members().get("result"));
      fields.put("text", new JsonString(saved.replace("0.5", "1/3")));
      client.write(request(4, "ae/workspace/kitHeights", new JsonObject(fields)));
      var edited = (JsonObject) client.read().members().get("result");
      assertEquals(
          new JsonString("4/3"),
          ((JsonObject) edited.members().get("answer")).members().get("actual"));
      assertEquals(saved, Files.readString(kit));
      fields.remove("height");
      client.write(request(5, "ae/workspace/kitHeights", new JsonObject(fields)));
      assertEquals(invalid(5), client.read());
    }
  }

  /// Every kit of the kit fixtures and of the kit grid fixtures' findings is named by an element of
  /// one site, so that one compile publishes their diagnostics.
  @Test
  void aFindingIsTheOneThatACompilePublishesForTheSameKit() throws Exception {
    Map<String, String> kits = kits();
    writeSite(kits);
    var timer = Executors.newSingleThreadScheduledExecutor();
    var workers = Executors.newFixedThreadPool(2);
    var notifications = new CopyOnWriteArrayList<JsonObject>();
    var config =
        new EditorWorkspace.Config(
            site,
            EditorContext.start(EditorInputs.NONE),
            Encoding.UTF16,
            notifications::add,
            new Workspace.Threads(timer, workers),
            EditorWorkspace.StatusNotifications.OMIT,
            false);
    try (var workspace = new EditorWorkspace(config)) {
      workspace.start();
      workspace.current().get(30, TimeUnit.SECONDS);
      workspace.currentView().get(30, TimeUnit.SECONDS);

      int compared = 0;
      for (var kit : kits.entrySet()) {
        List<JsonValue> published = published(notifications, kit.getKey());
        var params = object("text", new JsonString(kit.getValue()));
        var reply =
            KitRequests.read(
                new LspSession.Call("ae/workspace/kit", Optional.of(params)), workspace);
        var result =
            (JsonObject) assertInstanceOf(LspSession.Success.class, reply, kit.getKey()).value();
        var findings = (JsonArray) result.members().get("findings");

        assertEquals(published, findings.elements(), kit.getKey());
        compared += published.size();
      }
      assertTrue(compared > 100, "findings compared: " + compared);
    } finally {
      timer.shutdownNow();
      workers.shutdownNow();
    }
  }

  @Test
  void allAreAnsweredInEveryStateAndStartNoCompile() throws Exception {
    OneBoxEditorSite.copyTo(site);
    String floor = Files.readString(site.resolve("floor.ae"));
    var floorUri = new JsonString(site.resolve("floor.ae").toUri().toString());

    try (var client = new FramedEditorClient(EditorInputs.NONE)) {
      var initialize =
          new JsonObject(
              Map.of(
                  "rootUri",
                  new JsonString(site.toUri().toString()),
                  "capabilities",
                  new JsonObject(Map.of())));
      client.write(request(1, "initialize", initialize));
      client.read();

      // Before the first compile.
      assertAllAnswered(client, 2);
      assertEquals(0, client.scheduledCompiles());

      try (var pause = client.pauseWorker()) {
        pause.awaitPaused();
        client.write(JsonRpc.notification("initialized"));
        client.write(
            notification(
                "textDocument/didOpen",
                object("textDocument", opened(floorUri, new JsonString(floor)))));

        // The compile cannot run, so the answer comes before anything it publishes.
        assertAllAnswered(client, 5);
        pause.resume();
      }
      client.write(request(8, "textDocument/documentSymbol", uri(floorUri)));
      response(client, 8);

      client.writeBody("{".getBytes(StandardCharsets.US_ASCII));
      response(client, JsonNull.NULL);
      assertEquals(JsonRpc.notification("ae/resync"), client.read());
      int compiles = client.scheduledCompiles();

      client.write(request(9, "textDocument/documentSymbol", uri(floorUri)));
      assertEquals(
          JsonRpc.error(new JsonInteger(9), -32801, "Content modified"), response(client, 9));
      assertAllAnswered(client, 10);
      assertEquals(compiles, client.scheduledCompiles());
    }
  }

  @Test
  void aSectionIsPredictedFromTheRetainedSnapshotWhileACompileWaits() throws Exception {
    OneBoxEditorSite.copyTo(site);
    String floor = Files.readString(site.resolve("floor.ae"));
    var floorUri = new JsonString(site.resolve("floor.ae").toUri().toString());
    var kit =
        new JsonString(
            """
            kit k {
              version = 1
              roles = { box = "minecraft:chest[facing=east]" }
              legend = { c = box }
            }

            section s {
              bay = 1
              at = [0, 0]
              rows = ["c"]
            }
            """);
    var params = new JsonObject(Map.of("text", kit, "section", new JsonString("s")));

    try (var client = new FramedEditorClient(EditorWorkspaceTest.BOTH)) {
      compileFloor(client, floorUri, floor);
      client.write(request(3, "ae/workspace/section", params));
      var result = (JsonObject) response(client, 3).members().get("result");
      // The dump's default chest, with the facing the kit writes over it.
      assertEquals(chestRows("east"), result.members().get("rows"));
      var snapshot = assertInstanceOf(JsonString.class, result.members().get("snapshot"));
      client.write(
          new JsonObject(
              Map.of(
                  "jsonrpc",
                  new JsonString("2.0"),
                  "id",
                  new JsonInteger(4),
                  "method",
                  new JsonString("ae/elements"))));
      var elements = (JsonObject) response(client, 4).members().get("result");
      assertEquals(elements.members().get("snapshot"), snapshot);

      try (var pause = client.pauseWorker()) {
        pause.awaitPaused();
        int compiles = client.scheduledCompiles();
        client.write(
            notification(
                "textDocument/didChange",
                new JsonObject(
                    Map.of(
                        "textDocument",
                        new JsonObject(Map.of("uri", floorUri, "version", new JsonInteger(2))),
                        "contentChanges",
                        new JsonArray(List.of(object("text", new JsonString(floor + "\n"))))))));
        client.write(request(5, "ae/workspace/section", params));
        var waiting = (JsonObject) response(client, 5).members().get("result");
        assertEquals(result, waiting);
        // The change asks for its own compile; the request asks for none.
        assertEquals(compiles + 1, client.scheduledCompiles());
        pause.resume();
      }
    }
  }

  /// Opens a session, whose first two ids are the initialize request and a query that the first
  /// compile answers.
  private void compileFloor(FramedEditorClient client, JsonString floorUri, String floor)
      throws Exception {
    client.write(
        request(
            1,
            "initialize",
            new JsonObject(
                Map.of(
                    "rootUri",
                    new JsonString(site.toUri().toString()),
                    "capabilities",
                    new JsonObject(Map.of())))));
    client.read();
    client.write(JsonRpc.notification("initialized"));
    client.write(
        notification(
            "textDocument/didOpen",
            object("textDocument", opened(floorUri, new JsonString(floor)))));
    client.write(request(2, "textDocument/documentSymbol", uri(floorUri)));
    response(client, 2);
  }

  /// The rows of one chest, as the dump's default state has it apart from its facing.
  private static JsonArray chestRows(String facing) {
    var properties =
        new JsonObject(
            Map.of(
                "facing",
                new JsonString(facing),
                "type",
                new JsonString("single"),
                "waterlogged",
                new JsonString("false")));
    var cell =
        new JsonObject(
            Map.of("block", new JsonString("minecraft:chest"), "properties", properties));
    return new JsonArray(List.of(new JsonArray(List.of(cell))));
  }

  @Test
  void paramsOfAnotherFormAreRefused() throws Exception {
    var text = new JsonString(KIT);
    var cell = new JsonString("deck");
    var row = new JsonArray(List.of(cell, JsonNull.NULL));
    var cells = new JsonArray(List.of(row));
    var section = section(new JsonString("s"), cells);
    var sections = new JsonArray(List.of(section));

    List<JsonValue> refused =
        List.of(
            JsonNull.NULL,
            new JsonArray(List.of(text)),
            new JsonObject(Map.of()),
            object("text", new JsonInteger(1)),
            new JsonObject(Map.of("text", text, "uri", text)));
    var refusedPaints = new ArrayList<>(refused);
    for (JsonValue entry :
        List.of(
            JsonNull.NULL,
            object("name", new JsonString("s")),
            new JsonObject(
                Map.of("name", new JsonString("s"), "cells", cells, "bay", new JsonInteger(1))),
            section(new JsonString("S"), cells),
            section(JsonNull.NULL, cells),
            section(new JsonString("s"), row),
            section(new JsonString("s"), new JsonArray(List.of(JsonNull.NULL))),
            section(new JsonString("s"), rows(new JsonString("Deck"))),
            section(new JsonString("s"), rows(new JsonString("deck\n"))),
            section(new JsonString("s"), rows(new JsonInteger(0))))) {
      refusedPaints.add(paint(text, new JsonArray(List.of(entry))));
    }
    refusedPaints.add(object("text", text));
    refusedPaints.add(paint(text, section));
    refusedPaints.add(paint(JsonNull.NULL, sections));
    refusedPaints.add(paint(text, new JsonArray(List.of(section, section))));
    var named = new JsonString("s");
    var refusedSections = new ArrayList<>(refused);
    refusedSections.add(object("text", text));
    refusedSections.add(object("section", named));
    refusedSections.add(new JsonObject(Map.of("text", text, "section", JsonNull.NULL)));
    refusedSections.add(new JsonObject(Map.of("text", JsonNull.NULL, "section", named)));
    refusedSections.add(new JsonObject(Map.of("text", text, "section", named, "uri", text)));

    OneBoxEditorSite.copyTo(site);
    try (var client = new FramedEditorClient(EditorInputs.NONE)) {
      client.write(
          request(
              1,
              "initialize",
              new JsonObject(
                  Map.of(
                      "rootUri",
                      new JsonString(site.toUri().toString()),
                      "capabilities",
                      new JsonObject(Map.of())))));
      client.read();

      int id = assertRefused(client, 2, "ae/workspace/kit", refused);
      id = assertRefused(client, id, "ae/workspace/paint", refusedPaints);
      id = assertRefused(client, id, "ae/workspace/section", refusedSections);
      client.write(request(id, "ae/workspace/paint", paint(text, sections)));
      assertEquals(
          new JsonObject(Map.of("edits", new JsonArray(List.of()))),
          response(client, id).members().get("result"));
    }
  }

  /// Sends the method with no params and with each of the given ones, each of which must be
  /// refused, and gives the next free id.
  private static int assertRefused(
      FramedEditorClient client, int id, String method, List<JsonValue> refused) throws Exception {
    var none =
        new JsonObject(
            Map.of(
                "jsonrpc",
                new JsonString("2.0"),
                "id",
                new JsonInteger(id),
                "method",
                new JsonString(method)));
    client.write(none);
    assertEquals(invalid(id), response(client, id), method);

    int next = id + 1;
    for (JsonValue params : refused) {
      client.write(request(next, method, params));
      assertEquals(invalid(next), response(client, next), method + " " + params);
      next++;
    }

    return next;
  }

  private static JsonObject invalid(int id) {
    return JsonRpc.error(new JsonInteger(id), -32602, "Invalid params");
  }

  /// Asks for the kit, a paint of it and a section of it, whose responses must be the next three
  /// frames.
  private static void assertAllAnswered(FramedEditorClient client, int id) throws Exception {
    client.write(request(id, "ae/workspace/kit", object("text", new JsonString(KIT))));
    var read = client.read();
    assertEquals(new JsonInteger(id), read.members().get("id"));
    var kit = (JsonObject) read.members().get("result");
    assertEquals(new JsonArray(List.of()), kit.members().get("findings"));

    var painted = section(new JsonString("s"), rows(new JsonString("deck")));
    client.write(
        request(
            id + 1,
            "ae/workspace/paint",
            paint(new JsonString(KIT), new JsonArray(List.of(painted)))));
    var reply = client.read();
    assertEquals(new JsonInteger(id + 1), reply.members().get("id"));
    var result = (JsonObject) reply.members().get("result");
    assertEquals(1, ((JsonArray) result.members().get("edits")).elements().size());

    client.write(
        request(
            id + 2,
            "ae/workspace/section",
            new JsonObject(Map.of("text", new JsonString(KIT), "section", new JsonString("s")))));
    var shown = client.read();
    assertEquals(new JsonInteger(id + 2), shown.members().get("id"));
    var rows = (JsonObject) shown.members().get("result");
    assertEquals(1, ((JsonArray) rows.members().get("rows")).elements().size());
  }

  /// The diagnostics published for a kit, as a finding of the kit request has them.
  private static List<JsonValue> published(List<JsonObject> notifications, String path) {
    var findings = new ArrayList<JsonValue>();
    for (JsonObject notification : notifications) {
      if (!(notification.members().get("params") instanceof JsonObject params)
          || !(params.members().get("uri") instanceof JsonString uri)
          || !uri.value().endsWith("/" + path)) continue;
      for (JsonValue value : ((JsonArray) params.members().get("diagnostics")).elements()) {
        var diagnostic = (JsonObject) value;
        var data = (JsonObject) diagnostic.members().get("data");
        findings.add(
            new JsonObject(
                Map.of(
                    "code", diagnostic.members().get("code"),
                    "cause", data.members().get("cause"),
                    "name", data.members().getOrDefault("name", JsonNull.NULL),
                    "message", diagnostic.members().get("message"),
                    "range", diagnostic.members().get("range"))));
      }
    }

    return findings;
  }

  /// The text of each kit to compare, by the path it has in the site.
  private static Map<String, String> kits() throws IOException {
    var kits = new LinkedHashMap<String, String>();
    for (String family : List.of("kits", "kit-grids")) {
      try (Stream<Path> list = Files.list(FIXTURES.resolve(family))) {
        for (Path directory : list.filter(Files::isDirectory).sorted().toList()) {
          String name = directory.getFileName().toString();
          // A paint case reads with no finding or, when it is refused, as a read case does.
          if (name.startsWith("paint-") || name.startsWith("refuse-")) continue;
          // A data file's path is made of names, which have no hyphen.
          kits.put(
              "data/kits/" + (family + "_" + name).replace('-', '_') + ".aekit",
              Files.readString(directory.resolve("kit.aekit")));
        }
      }
    }

    return kits;
  }

  /// A site of the shapes component with one `reader` for each kit, whose `data` names it.
  private void writeSite(Map<String, String> kits) throws IOException {
    Path base = FIXTURES.resolve("lowering/base/site");
    try (Stream<Path> walk = Files.walk(base)) {
      for (Path source : walk.filter(Files::isRegularFile).sorted().toList()) {
        Path target = site.resolve(base.relativize(source));
        Files.createDirectories(target.getParent());
        Files.copy(source, target, StandardCopyOption.REPLACE_EXISTING);
      }
    }

    var readers = new StringBuilder();
    int index = 0;
    for (var kit : kits.entrySet()) {
      Path file = site.resolve(kit.getKey());
      Files.createDirectories(file.getParent());
      Files.writeString(file, kit.getValue());
      int x = 3 * (index / 16);
      int z = index % 16;
      readers.append(
          "reader r"
              + index
              + " {\n  at = { min = ["
              + x
              + ", 0, "
              + z
              + "] max = ["
              + (x + 1)
              + ", 0, "
              + z
              + "] }\n  data = \""
              + kit.getKey().substring("data/".length())
              + "\"\n}\n");
      index++;
    }
    Files.writeString(site.resolve("readers.ae"), readers.toString());
  }

  private static JsonObject section(JsonValue name, JsonValue cells) {
    return new JsonObject(Map.of("name", name, "cells", cells));
  }

  /// One row that draws the first cell of the section as given and leaves the second empty.
  private static JsonArray rows(JsonValue cell) {
    return new JsonArray(List.of(new JsonArray(List.of(JsonNull.NULL, cell))));
  }

  private static JsonObject paint(JsonValue text, JsonValue sections) {
    return new JsonObject(Map.of("text", text, "sections", sections));
  }

  private static JsonObject opened(JsonString uri, JsonString text) {
    return new JsonObject(
        Map.of(
            "uri",
            uri,
            "languageId",
            new JsonString("ae"),
            "version",
            new JsonInteger(1),
            "text",
            text));
  }

  private static JsonObject uri(JsonString uri) {
    return object("textDocument", object("uri", uri));
  }

  private static JsonObject response(FramedEditorClient client, int id) throws Exception {
    return response(client, new JsonInteger(id));
  }

  private static JsonObject response(FramedEditorClient client, JsonValue id) throws Exception {
    JsonObject frame = client.read();
    while (!id.equals(frame.members().get("id"))) {
      frame = client.read();
    }
    return frame;
  }

  private static JsonObject request(int id, String method, JsonValue params) {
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
}
