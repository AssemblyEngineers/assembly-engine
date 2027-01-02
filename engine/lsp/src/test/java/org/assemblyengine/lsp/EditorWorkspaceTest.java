package org.assemblyengine.lsp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.PipedInputStream;
import java.io.PipedOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonBoolean;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.command.DigestPrefix;
import org.assemblyengine.engine.editor.EditorInputs;
import org.assemblyengine.engine.editor.EditorQuery.Declaration;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.lsp.SourcePositions.Encoding;
import org.assemblyengine.lsp.SourcePositions.Position;
import org.assemblyengine.workspace.EditorContext;
import org.assemblyengine.workspace.OpenBuffers;
import org.assemblyengine.workspace.Workspace;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

/// Tests read-only editor compiles, retained binding and buffer resynchronization.
class EditorWorkspaceTest {
  /// The fixture's stored snapshot and registry dump, as the command line would select them.
  static final EditorInputs BOTH =
      new EditorInputs(
          Optional.of(new DigestPrefix("bda5")), Optional.of(new DigestPrefix("0fd2")));

  /// A client with no extension preferences.
  static final Initialize.Client PLAIN_CLIENT =
      new Initialize.Client(
          new EditorContext.Request(new EditorContext.Keep(), new EditorContext.Keep()),
          Initialize.Markup.PLAINTEXT,
          EditorWorkspace.StatusNotifications.OMIT,
          false,
          Initialize.RenamePreparation.UNSTATED);

  @TempDir Path site;

  @ParameterizedTest
  @EnumSource(Encoding.class)
  void movesTheGroupAndClearsItsOldPublication(Encoding encoding) throws Exception {
    OneBoxEditorSite.copyTo(site);
    String design = Files.readString(site.resolve("floor.ae")).replace("floor", "amber");
    Files.writeString(site.resolve("floor.ae"), design);
    Files.writeString(site.resolve("second.ae"), design);
    Files.writeString(site.resolve("third.ae"), design);
    var timer = Executors.newSingleThreadScheduledExecutor();
    var workers = Executors.newFixedThreadPool(2);
    var notifications = new CopyOnWriteArrayList<JsonObject>();
    var config =
        new EditorWorkspace.Config(
            site,
            EditorContext.start(BOTH),
            encoding,
            notifications::add,
            new Workspace.Threads(timer, workers),
            EditorWorkspace.StatusNotifications.OMIT,
            false);
    try (var workspace = new EditorWorkspace(config)) {
      workspace.start();
      workspace.current().get(10, TimeUnit.SECONDS);
      String first = site.resolve("floor.ae").toUri().toString();
      String second = site.resolve("second.ae").toUri().toString();
      var initial = published(notifications, first);
      assertEquals(1, initial.elements().size());
      var diagnostic = assertInstanceOf(JsonObject.class, initial.elements().getFirst());
      var data = assertInstanceOf(JsonObject.class, diagnostic.members().get("data"));
      assertEquals(
          new JsonString("This name is used more than once."), data.members().get("primaryLabel"));
      assertEquals(
          2,
          assertInstanceOf(JsonArray.class, diagnostic.members().get("relatedInformation"))
              .elements()
              .size());
      workspace.open("floor.ae", new OpenBuffers.Buffer(1, ""));
      workspace.current().get(10, TimeUnit.SECONDS);
      assertTrue(published(notifications, first).elements().isEmpty());
      assertEquals(1, published(notifications, second).elements().size());
      workspace.open("second.ae", new OpenBuffers.Buffer(1, ""));
      workspace.current().get(10, TimeUnit.SECONDS);
      assertTrue(published(notifications, second).elements().isEmpty());
    } finally {
      timer.shutdownNow();
      workers.shutdownNow();
      assertTrue(timer.awaitTermination(5, TimeUnit.SECONDS));
      assertTrue(workers.awaitTermination(5, TimeUnit.SECONDS));
    }
  }

  private static JsonArray published(List<JsonObject> notifications, String uri) {
    var params =
        notifications.reversed().stream()
            .map(message -> (JsonObject) message.members().get("params"))
            .filter(value -> new JsonString(uri).equals(value.members().get("uri")))
            .findFirst()
            .orElseThrow();
    return assertInstanceOf(JsonArray.class, params.members().get("diagnostics"));
  }

  @Test
  void retainsLastBindingAndRecompilesAcceptedBufferVersions() throws Exception {
    OneBoxEditorSite.copyTo(site);
    String disk = Files.readString(site.resolve("floor.ae"));
    var timer = Executors.newSingleThreadScheduledExecutor();
    var workers = Executors.newFixedThreadPool(2);
    var notifications = new CopyOnWriteArrayList<JsonObject>();
    var selectors = EditorContext.start(BOTH);
    var threads = new Workspace.Threads(timer, workers);
    var config =
        new EditorWorkspace.Config(
            site,
            selectors,
            Encoding.UTF16,
            notifications::add,
            threads,
            EditorWorkspace.StatusNotifications.OMIT,
            false);

    try (var workspace = new EditorWorkspace(config)) {
      workspace.start();
      var initial = workspace.current().get(10, TimeUnit.SECONDS);
      assertTrue(initial.result().bound().isPresent());
      String originalId = workspace.view().bound().orElseThrow().id();
      assertInitialEditorQueries(workspace, initial.result());

      workspace.open("floor.ae", new OpenBuffers.Buffer(1, "cells floor {\n"));
      var refused = workspace.current().get(10, TimeUnit.SECONDS);
      assertFalse(refused.result().findings().isEmpty());
      assertTrue(refused.result().bound().isEmpty());
      assertEquals(originalId, workspace.view().bound().orElseThrow().id());

      workspace.resynchronize();
      var waiting = workspace.current();
      assertFalse(waiting.isDone());
      workspace.change("floor.ae", new OpenBuffers.Buffer(1, disk));
      assertFalse(waiting.isDone());
      workspace.change("floor.ae", new OpenBuffers.Buffer(2, disk));
      var restored = waiting.get(10, TimeUnit.SECONDS);

      assertEquals(2, restored.versions().get("floor.ae"));
      assertTrue(restored.result().bound().isPresent());
      assertEquals(2, workspace.view().bound().orElseThrow().versions().get("floor.ae"));
      assertEquals(workspace.view(), workspace.currentView().get(10, TimeUnit.SECONDS));
      assertEquals(disk, Files.readString(site.resolve("floor.ae")));
      assertFalse(Files.exists(site.resolve(".ae/plans")));
      assertFalse(notifications.isEmpty());
    } finally {
      timer.shutdownNow();
      workers.shutdownNow();
      assertTrue(timer.awaitTermination(5, TimeUnit.SECONDS));
      assertTrue(workers.awaitTermination(5, TimeUnit.SECONDS));
    }
  }

  private static void assertInitialEditorQueries(EditorWorkspace workspace, EditorResult result) {
    var query =
        new EditorRequests.Query("floor.ae", Optional.of(new Position(0, 0)), Declaration.OMIT);
    Function<String, LspSession.Success> answer =
        method ->
            assertInstanceOf(
                LspSession.Success.class,
                EditorRequests.answer(
                    method, query, workspace, result, Initialize.Markup.PLAINTEXT),
                method);
    var completion =
        assertInstanceOf(JsonObject.class, answer.apply("textDocument/completion").value());
    assertInstanceOf(JsonArray.class, completion.members().get("items"));
    assertHoverSignature(answer.apply("textDocument/hover").value());
    assertEquals(
        1, ((JsonArray) answer.apply("textDocument/documentSymbol").value()).elements().size());
    assertEquals(
        1, ((JsonArray) answer.apply("textDocument/formatting").value()).elements().size());
    assertEquals(new JsonArray(List.of()), answer.apply("textDocument/definition").value());
    assertEquals(new JsonArray(List.of()), answer.apply("textDocument/references").value());

    var invalid =
        new EditorRequests.Query("floor.ae", Optional.of(new Position(10000, 0)), Declaration.OMIT);
    assertEquals(
        new LspSession.Failure(-32602, "Invalid params"),
        EditorRequests.answer(
            "textDocument/hover", invalid, workspace, result, Initialize.Markup.PLAINTEXT));
  }

  private static void assertHoverSignature(JsonValue hover) {
    var contents = (JsonObject) ((JsonObject) hover).members().get("contents");
    String hoverText = ((JsonString) contents.members().get("value")).value();
    assertTrue(
        hoverText.startsWith(
            "cells <name> { box: BOX, block: RESOURCE_ID, adopt?: ADOPTION,"
                + " properties?: PROPERTIES }"),
        hoverText);
  }

  @Test
  void currentWaiterFollowsAcceptedChangesToTheirCompiledVersion() throws Exception {
    OneBoxEditorSite.copyTo(site);
    String source = Files.readString(site.resolve("floor.ae"));
    var timer = Executors.newSingleThreadScheduledExecutor();
    var workers = Executors.newSingleThreadExecutor();
    var started = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    var blocker =
        workers.submit(() -> {
          started.countDown();
          return release.await(10, TimeUnit.SECONDS);
        });
    var selectors = EditorContext.start(BOTH);
    var config =
        new EditorWorkspace.Config(
            site,
            selectors,
            Encoding.UTF16,
            _ -> {},
            new Workspace.Threads(timer, workers),
            EditorWorkspace.StatusNotifications.OMIT,
            false);
    try (var workspace = new EditorWorkspace(config)) {
      assertTrue(started.await(5, TimeUnit.SECONDS));
      workspace.start();
      workspace.open("floor.ae", new OpenBuffers.Buffer(1, "cells floor {\n"));
      var waiting = workspace.current();
      workspace.change("floor.ae", new OpenBuffers.Buffer(2, source));
      assertFalse(waiting.isDone());
      release.countDown();
      assertTrue(blocker.get(5, TimeUnit.SECONDS));
      var result = waiting.get(10, TimeUnit.SECONDS);
      assertEquals(2, result.versions().get("floor.ae"));
      assertTrue(result.result().bound().isPresent());
      assertEquals(2, workspace.view().bound().orElseThrow().versions().get("floor.ae"));
    } finally {
      release.countDown();
      timer.shutdownNow();
      workers.shutdownNow();
      assertTrue(timer.awaitTermination(5, TimeUnit.SECONDS));
      assertTrue(workers.awaitTermination(5, TimeUnit.SECONDS));
    }
  }

  @Test
  void watchedInputsRecompileAndUnrelatedPathsLeaveTheGenerationAlone() throws Exception {
    OneBoxEditorSite.copyTo(site);
    var timer = Executors.newSingleThreadScheduledExecutor();
    var workers = Executors.newFixedThreadPool(2);
    var selectors = EditorContext.start(BOTH);
    var threads = new Workspace.Threads(timer, workers);
    var config =
        new EditorWorkspace.Config(
            site,
            selectors,
            Encoding.UTF16,
            _ -> {},
            threads,
            EditorWorkspace.StatusNotifications.OMIT,
            false);
    try (var workspace = new EditorWorkspace(config)) {
      workspace.start();
      var initial = workspace.current().get(10, TimeUnit.SECONDS);
      workspace.watchedChange(List.of(site.resolve("notes.txt")));
      assertSame(initial, workspace.current().get(10, TimeUnit.SECONDS));

      Files.writeString(site.resolve("floor.ae"), "cells floor {\n");
      var afterExternalEdit = siteEntries();
      workspace.watchedChange(List.of(site.resolve("floor.ae")));
      var changed = workspace.current().get(10, TimeUnit.SECONDS);
      assertTrue(changed.result().bound().isEmpty());
      assertFalse(changed.result().findings().isEmpty());

      workspace.watchedChange(List.of(site.resolve("data/new.bin")));
      var dataChange = workspace.current().get(10, TimeUnit.SECONDS);
      assertNotSame(changed, dataChange);
      assertEquals(afterExternalEdit, siteEntries());
    } finally {
      timer.shutdownNow();
      workers.shutdownNow();
      assertTrue(timer.awaitTermination(5, TimeUnit.SECONDS));
      assertTrue(workers.awaitTermination(5, TimeUnit.SECONDS));
    }
  }

  @Test
  void watchesCapturedOldJarAndNewLockedJarAcrossLockReplacement() throws Exception {
    OneBoxEditorSite.copyTo(site);
    String oldDigest = "a".repeat(64);
    String newDigest = "b".repeat(64);
    Path oldJar = site.resolve(".ae/components/" + oldDigest + ".jar");
    Path newJar = site.resolve(".ae/components/" + newDigest + ".jar");
    Files.writeString(site.resolve("ae.lock"), lock(oldDigest));
    var timer = Executors.newSingleThreadScheduledExecutor();
    var workers = Executors.newFixedThreadPool(2);
    var selectors = EditorContext.start(BOTH);
    var threads = new Workspace.Threads(timer, workers);
    var config =
        new EditorWorkspace.Config(
            site,
            selectors,
            Encoding.UTF16,
            _ -> {},
            threads,
            EditorWorkspace.StatusNotifications.OMIT,
            false);
    try (var workspace = new EditorWorkspace(config)) {
      workspace.start();
      var initial = workspace.current().get(10, TimeUnit.SECONDS);
      assertTrue(
          initial.result().registryInputs().stream().anyMatch(input -> input.kind().equals("jar")));
      Files.writeString(site.resolve("ae.lock"), lock(newDigest));
      workspace.watchedChange(List.of(oldJar));
      var afterOld = workspace.current().get(10, TimeUnit.SECONDS);
      assertNotSame(initial, afterOld);
      workspace.watchedChange(List.of(newJar));
      assertNotSame(afterOld, workspace.current().get(10, TimeUnit.SECONDS));
    } finally {
      timer.shutdownNow();
      workers.shutdownNow();
      assertTrue(timer.awaitTermination(5, TimeUnit.SECONDS));
      assertTrue(workers.awaitTermination(5, TimeUnit.SECONDS));
    }
  }

  private static String lock(String digest) {
    return "{\"components\":{\"fixture.test\":\"sha256:" + digest + "\"},\"libraries\":{}}";
  }

  @Test
  void contextUsesSavedAndUnsavedAssemblyDimensions() throws Exception {
    OneBoxEditorSite.copyTo(site);
    Files.move(site.resolve(".ae"), site.resolve(".ae-world"));
    Files.writeString(
        site.resolve(".ae-world/format.json"), "{\"features\":[],\"format\":2,\"world\":\"hall\"}");
    Files.delete(site.resolve("site.ae"));
    Files.delete(site.resolve("floor.ae"));
    Files.writeString(site.resolve("world.ae"), "world hall { format = 2 language = 1 }");
    Path header = Files.createDirectory(site.resolve("bay")).resolve("assembly.ae");
    String original =
        "assembly bay { dimension = \"minecraft:overworld\" bounds = { min = [0,0,0] max = [1,1,1] } }";
    Files.writeString(header, original);
    Path snapshots = site.resolve(".ae-world/snapshots");
    Path file;
    try (var paths = Files.list(snapshots)) {
      file = paths.toList().getFirst();
    }
    String old = Fingerprint.of(Files.readAllBytes(file)).digits();
    byte[] changed =
        Files.readString(file).replace("overworld", "the_nether").getBytes(StandardCharsets.UTF_8);
    String next = Fingerprint.of(changed).digits();
    Files.write(snapshots.resolve(next + ".json"), changed);
    var timer = Executors.newSingleThreadScheduledExecutor();
    var workers = Executors.newFixedThreadPool(2);
    var threads = new Workspace.Threads(timer, workers);
    try (var operations =
        new EditorOperations(
            EditorContext.start(EditorInputs.NONE),
            threads,
            CompileReports.NONE,
            EditorOperations.Mode.WORLD_EDITOR)) {
      operations.initialize(new Initialize.Selection(site, Encoding.UTF16, PLAIN_CLIENT), _ -> {});
      operations.initialized();
      assertSnapshotSelection(operations, old, next);
      Files.writeString(header, original.replace("overworld", "the_nether"));
      assertSnapshotSelection(operations, next, old);
      String uri = header.toUri().toString();
      operations.notification(
          new LspSession.Call(
              "textDocument/didOpen", Optional.of(openDocumentParams(uri, 1, original))));
      assertSnapshotSelection(operations, old, next);
      operations.notification(
          new LspSession.Call("textDocument/didClose", Optional.of(documentParams(uri))));
      assertSnapshotSelection(operations, next, old);
    } finally {
      timer.shutdownNow();
      workers.shutdownNow();
      assertTrue(timer.awaitTermination(5, TimeUnit.SECONDS));
      assertTrue(workers.awaitTermination(5, TimeUnit.SECONDS));
    }
  }

  /// An obsolete snapshot must leave the accepted selection intact.
  private static void assertSnapshotSelection(
      EditorOperations operations, String accepted, String rejected) throws Exception {
    var select =
        new LspSession.Call(
            "ae/setContext",
            Optional.of(new JsonObject(Map.of("snapshot", new JsonString(accepted)))));
    var result = operationResult(operations, select);
    var obsolete =
        new LspSession.Call(
            "ae/setContext",
            Optional.of(new JsonObject(Map.of("snapshot", new JsonString(rejected)))));
    var failure = assertInstanceOf(LspSession.Failure.class, operationReply(operations, obsolete));
    assertEquals(ContextRequests.REQUEST_FAILED, failure.code());
    var data = (JsonObject) failure.data().orElseThrow();
    var problems = (JsonArray) data.members().get("problems");
    var problem = (JsonObject) problems.elements().getFirst();
    assertEquals(new JsonString("other_dimension"), problem.members().get("cause"));
    assertEquals(
        result, operationResult(operations, new LspSession.Call("ae/context", Optional.empty())));
  }

  @Test
  void notificationRejectsAnEntireMalformedWatchedBatch() throws Exception {
    OneBoxEditorSite.copyTo(site);
    var timer = Executors.newSingleThreadScheduledExecutor();
    var workers = Executors.newFixedThreadPool(2);
    var selectors = EditorContext.start(BOTH);
    var threads = new Workspace.Threads(timer, workers);
    try (var operations = new EditorOperations(selectors, threads)) {
      operations.initialize(new Initialize.Selection(site, Encoding.UTF16, PLAIN_CLIENT), _ -> {});
      operations.initialized();
      var elements = new LspSession.Call("ae/elements", Optional.empty());
      var initial = operations.request(elements).orElseThrow().get(10, TimeUnit.SECONDS);
      Files.writeString(site.resolve("floor.ae"), "cells floor {\n");
      var change =
          new JsonObject(
              Map.of(
                  "uri", new JsonString(site.resolve("floor.ae").toUri().toString()),
                  "type", new JsonInteger(2)));
      var invalid = new JsonObject(Map.of("type", new JsonInteger(4)));
      var batch = new JsonObject(Map.of("changes", new JsonArray(List.of(change, invalid))));
      operations.notification(
          new LspSession.Call("workspace/didChangeWatchedFiles", Optional.of(batch)));
      assertEquals(initial, operations.request(elements).orElseThrow().get(10, TimeUnit.SECONDS));

      var valid = new JsonObject(Map.of("changes", new JsonArray(List.of(change))));
      operations.notification(
          new LspSession.Call("workspace/didChangeWatchedFiles", Optional.of(valid)));
      var after =
          (LspSession.Success) operations.request(elements).orElseThrow().get(10, TimeUnit.SECONDS);
      assertEquals(JsonBoolean.TRUE, ((JsonObject) after.value()).members().get("stale"));
    } finally {
      timer.shutdownNow();
      workers.shutdownNow();
      assertTrue(timer.awaitTermination(5, TimeUnit.SECONDS));
      assertTrue(workers.awaitTermination(5, TimeUnit.SECONDS));
    }
  }

  @Test
  void operationsCompileOverlaysAndValidateRequests() throws Exception {
    OneBoxEditorSite.copyTo(site);
    var before = siteEntries();
    var timer = Executors.newSingleThreadScheduledExecutor();
    var workers = Executors.newFixedThreadPool(2);
    var selectors = EditorContext.start(BOTH);
    var threads = new Workspace.Threads(timer, workers);
    try (var operations = new EditorOperations(selectors, threads)) {
      operations.initialize(new Initialize.Selection(site, Encoding.UTF16, PLAIN_CLIENT), _ -> {});
      operations.initialized();
      var elements = new LspSession.Call("ae/elements", Optional.empty());
      var result = (JsonObject) operationResult(operations, elements);
      assertEquals(JsonBoolean.FALSE, result.members().get("stale"));
      var location = Optional.<JsonValue>of(elementLocation(result));
      var cellCall = new LspSession.Call("ae/elementCells", location);
      var cells = (JsonObject) operationResult(operations, cellCall);
      assertFalse(((JsonArray) cells.members().get("runs")).elements().isEmpty());
      var membersCall = new LspSession.Call("ae/workspace/members", location);
      var members = (JsonObject) operationResult(operations, membersCall);
      assertMemberDeclarationsMatchSettings(operations, members);

      String uri = site.resolve("floor.ae").toUri().toString();
      assertDocumentOperations(operations, uri);
      operations.notification(
          new LspSession.Call(
              "textDocument/didOpen", Optional.of(openDocumentParams(uri, 1, "cells floor {\n"))));
      var stale = (JsonObject) operationResult(operations, elements);
      assertEquals(JsonBoolean.TRUE, stale.members().get("stale"));
      var staleMembers = (JsonObject) operationResult(operations, membersCall);
      assertEquals(JsonBoolean.TRUE, staleMembers.members().get("stale"));
      assertEquals(members.members().get("compile"), staleMembers.members().get("compile"));
      var invalid =
          new LspSession.Call("textDocument/hover", Optional.of(new JsonObject(Map.of())));
      assertEquals(
          new LspSession.Failure(-32602, "Invalid params"), operationReply(operations, invalid));
    } finally {
      timer.shutdownNow();
      workers.shutdownNow();
      assertTrue(timer.awaitTermination(5, TimeUnit.SECONDS));
      assertTrue(workers.awaitTermination(5, TimeUnit.SECONDS));
    }
    assertEquals(before, siteEntries());
  }

  private static JsonObject elementLocation(JsonObject result) {
    var element = (JsonObject) ((JsonArray) result.members().get("elements")).elements().getFirst();
    var range = (JsonObject) element.members().get("range");
    return new JsonObject(
        Map.of(
            "path", element.members().get("path"),
            "start", range.members().get("start"),
            "snapshot", result.members().get("snapshot")));
  }

  private static void assertMemberDeclarationsMatchSettings(
      EditorOperations operations, JsonObject members) throws Exception {
    var declared = ((JsonArray) members.members().get("members")).elements();
    assertEquals(
        List.of("box", "block", "adopt", "properties"),
        declared.stream()
            .map(value -> ((JsonString) ((JsonObject) value).members().get("name")).value())
            .toList());
    assertEquals(JsonBoolean.FALSE, members.members().get("stale"));
    var settings =
        (JsonObject)
            operationResult(
                operations, new LspSession.Call("ae/workspace/settings", Optional.empty()));
    assertEquals(members.members().get("compile"), settings.members().get("compile"));
  }

  private static void assertDocumentOperations(EditorOperations operations, String uri)
      throws Exception {
    var position =
        new JsonObject(Map.of("line", new JsonInteger(0), "character", new JsonInteger(0)));
    var located = new JsonObject(Map.of("textDocument", document(uri), "position", position));
    assertHoverSignature(
        operationResult(
            operations, new LspSession.Call("textDocument/hover", Optional.of(located))));
    var symbols =
        new LspSession.Call("textDocument/documentSymbol", Optional.of(documentParams(uri)));
    assertEquals(1, ((JsonArray) operationResult(operations, symbols)).elements().size());
    var format =
        new LspSession.Call("textDocument/formatting", Optional.of(formattingParams(uri, 4)));
    assertEquals(1, ((JsonArray) operationResult(operations, format)).elements().size());
  }

  private static LspSession.Reply operationReply(EditorOperations operations, LspSession.Call call)
      throws Exception {
    return operations
        .request(call)
        .orElseThrow(() -> new AssertionError("unknown method " + call.method()))
        .get(10, TimeUnit.SECONDS);
  }

  private static JsonValue operationResult(EditorOperations operations, LspSession.Call call)
      throws Exception {
    return assertInstanceOf(
            LspSession.Success.class, operationReply(operations, call), call.method())
        .value();
  }

  @Test
  void invalidDiskEncodingTakesPrecedenceOverAnOpenBuffer() throws Exception {
    OneBoxEditorSite.copyTo(site);
    String valid = Files.readString(site.resolve("floor.ae"));
    Files.write(site.resolve("floor.ae"), new byte[] {(byte) 0xff});
    var timer = Executors.newSingleThreadScheduledExecutor();
    var workers = Executors.newFixedThreadPool(2);
    var selectors = EditorContext.start(BOTH);
    var threads = new Workspace.Threads(timer, workers);
    var config =
        new EditorWorkspace.Config(
            site,
            selectors,
            Encoding.UTF16,
            _ -> {},
            threads,
            EditorWorkspace.StatusNotifications.OMIT,
            false);
    try (var workspace = new EditorWorkspace(config)) {
      workspace.open("floor.ae", new OpenBuffers.Buffer(1, valid));
      workspace.start();
      var compile = workspace.current().get(10, TimeUnit.SECONDS);
      assertTrue(
          compile.result().findings().stream()
              .anyMatch(finding -> finding.finding().cause().text().equals("invalid_encoding")));
      assertEquals(1, compile.versions().get("floor.ae"));
      assertFalse(Files.exists(site.resolve(".ae/plans")));
    } finally {
      timer.shutdownNow();
      workers.shutdownNow();
      assertTrue(timer.awaitTermination(5, TimeUnit.SECONDS));
      assertTrue(workers.awaitTermination(5, TimeUnit.SECONDS));
    }
  }

  @Test
  void framedResynchronizationWaitsForEveryBufferBeforePublishing() throws Exception {
    OneBoxEditorSite.copyTo(site);
    var before = siteEntries();
    String floor = Files.readString(site.resolve("floor.ae"));
    String siteText = Files.readString(site.resolve("site.ae"));
    String floorUri = site.resolve("floor.ae").toUri().toString();
    String siteUri = site.resolve("site.ae").toUri().toString();

    try (var client = new FramedEditorClient(BOTH)) {
      try (var pause = client.pauseWorker()) {
        // Both opens must be accepted before any compile can publish their diagnostics.
        pause.awaitPaused();
        initialize(client);
        client.write(openDocument(floorUri, 5, "cells floor {\n"));
        client.write(openDocument(siteUri, 3, siteText));
        awaitUnknownRequest(client, 10);
        pause.resume();
      }
      assertFalse(diagnostics(client.read(), floorUri, 5).elements().isEmpty());

      client.writeBody("{".getBytes(StandardCharsets.US_ASCII));
      assertEquals(JsonRpc.error(JsonNull.NULL, -32700, "Parse error"), client.read());
      assertEquals(JsonRpc.notification("ae/resync"), client.read());
      int scheduled = client.scheduledCompiles();
      client.write(changeDocument(floorUri, 4, "bad lower version"));
      client.write(changeDocument(floorUri, 6, floor));
      awaitUnknownRequest(client, 9);
      assertEquals(scheduled, client.scheduledCompiles(), "only one buffer has resynchronized");

      client.write(requestWithoutParams(2, "ae/elements"));
      assertEquals(JsonRpc.error(new JsonInteger(2), -32801, "Content modified"), client.read());

      client.write(JsonRpc.notification("textDocument/didClose", documentParams(siteUri)));
      client.write(requestWithoutParams(3, "ae/elements"));
      assertEquals(new JsonArray(List.of()), diagnostics(client.read(), floorUri, 6));
      assertCurrentFloor(client.read(), 3, 6);
      assertSaveKeepsNewerOverlay(client, floorUri);
      shutdown(client, 4);
    }

    assertEquals(before, siteEntries());
  }

  private static void assertSaveKeepsNewerOverlay(FramedEditorClient client, String floorUri)
      throws Exception {
    try (var pause = client.pauseWorker()) {
      pause.awaitPaused();
      client.write(changeDocument(floorUri, 5, "invalid lower version"));
      client.write(
          JsonRpc.notification(
              "textDocument/didSave",
              new JsonObject(
                  Map.of(
                      "textDocument",
                      document(floorUri),
                      "text",
                      new JsonString("invalid saved text")))));
      client.write(requestWithoutParams(7, "ae/elements"));
      awaitUnknownRequest(client, 8);
      pause.resume();
      assertCurrentFloor(client.read(), 7, 6);
    }
  }

  private static JsonArray diagnostics(JsonObject notification, String uri, int version) {
    assertEquals(
        new JsonString("textDocument/publishDiagnostics"), notification.members().get("method"));
    var params = assertInstanceOf(JsonObject.class, notification.members().get("params"));
    assertEquals(new JsonString(uri), params.members().get("uri"));
    assertEquals(new JsonInteger(version), params.members().get("version"));
    return assertInstanceOf(JsonArray.class, params.members().get("diagnostics"));
  }

  private static void assertCurrentFloor(JsonObject response, int id, int version) {
    var result = responseResult(response, id, JsonObject.class);
    assertEquals(JsonBoolean.FALSE, result.members().get("stale"));
    assertEquals(
        new JsonObject(Map.of("floor.ae", new JsonInteger(version))),
        result.members().get("versions"));
  }

  @Test
  void framedInvalidIncrementalChangeLeavesAcceptedBufferAndDiagnosticsUnchanged()
      throws Exception {
    OneBoxEditorSite.copyTo(site);
    String floor = Files.readString(site.resolve("floor.ae"));
    String floorUri = site.resolve("floor.ae").toUri().toString();
    try (var client = new FramedEditorClient(BOTH)) {
      initialize(client);
      client.write(requestWithoutParams(2, "ae/elements"));
      responseResult(client.read(), 2, JsonObject.class);
      client.write(openDocument(floorUri, 5, floor));
      client.write(requestWithoutParams(3, "ae/elements"));
      var acceptedResult = responseResult(client.read(), 3, JsonObject.class);
      assertEquals(
          new JsonObject(Map.of("floor.ae", new JsonInteger(5))),
          acceptedResult.members().get("versions"));
      var elements = (JsonArray) acceptedResult.members().get("elements");
      assertEquals(
          new JsonString("floor"),
          ((JsonObject) elements.elements().getFirst()).members().get("name"));

      client.write(incrementalChangeDocument(floorUri, 6, "cells replacement {\n"));
      client.write(requestWithoutParams(4, "ae/elements"));
      assertEquals(JsonRpc.result(new JsonInteger(4), acceptedResult), client.read());
      assertFormatsAcceptedFloor(client, floorUri);
      shutdown(client, 6);
    }
  }

  private static void assertFormatsAcceptedFloor(FramedEditorClient client, String floorUri)
      throws Exception {
    client.write(request(5, "textDocument/formatting", formattingParams(floorUri, 2)));
    var edits = responseResult(client.read(), 5, JsonArray.class);
    // The canonical edit joins the fixture's multi-line box onto one line.
    assertEquals(
        new JsonString(
            """
            cells floor {
              box = { min = [0, 0, 0] max = [15, 0, 15] }
              block = "minecraft:stone"
            }
            """),
        ((JsonObject) edits.elements().getFirst()).members().get("newText"));
  }

  private static <T extends JsonValue> T responseResult(JsonObject frame, int id, Class<T> type) {
    assertEquals(new JsonInteger(id), frame.members().get("id"), frame::toString);
    return assertInstanceOf(type, frame.members().get("result"), frame::toString);
  }

  private static JsonObject requestWithoutParams(int id, String method) {
    return new JsonObject(
        Map.of(
            "jsonrpc",
            new JsonString("2.0"),
            "id",
            new JsonInteger(id),
            "method",
            new JsonString(method)));
  }

  private static JsonObject openDocument(String uri, int version, String text) {
    return JsonRpc.notification("textDocument/didOpen", openDocumentParams(uri, version, text));
  }

  private static JsonObject openDocumentParams(String uri, int version, String text) {
    var document =
        new JsonObject(
            Map.of(
                "uri",
                new JsonString(uri),
                "version",
                new JsonInteger(version),
                "languageId",
                new JsonString("ae"),
                "text",
                new JsonString(text)));

    return new JsonObject(Map.of("textDocument", document));
  }

  private static JsonObject document(String uri) {
    return new JsonObject(Map.of("uri", new JsonString(uri)));
  }

  private static JsonObject documentParams(String uri) {
    return new JsonObject(Map.of("textDocument", document(uri)));
  }

  private static JsonObject formattingParams(String uri, int tabSize) {
    var options =
        new JsonObject(
            Map.of("insertSpaces", JsonBoolean.TRUE, "tabSize", new JsonInteger(tabSize)));
    return new JsonObject(Map.of("textDocument", document(uri), "options", options));
  }

  private static JsonObject changeDocument(String uri, int version, String text) {
    var document =
        new JsonObject(Map.of("uri", new JsonString(uri), "version", new JsonInteger(version)));
    var changes = new JsonArray(List.of(new JsonObject(Map.of("text", new JsonString(text)))));

    return JsonRpc.notification(
        "textDocument/didChange",
        new JsonObject(Map.of("textDocument", document, "contentChanges", changes)));
  }

  private static JsonObject incrementalChangeDocument(String uri, int version, String text) {
    var document =
        new JsonObject(Map.of("uri", new JsonString(uri), "version", new JsonInteger(version)));
    var change =
        new JsonObject(Map.of("range", new JsonObject(Map.of()), "text", new JsonString(text)));

    return JsonRpc.notification(
        "textDocument/didChange",
        new JsonObject(
            Map.of("textDocument", document, "contentChanges", new JsonArray(List.of(change)))));
  }

  @Test
  void servesRealCompiledElementsThroughFramedSession() throws Exception {
    OneBoxEditorSite.copyTo(site);
    var before = siteEntries();
    var sessionThreads = Executors.newFixedThreadPool(2);
    try (var serverInput = new PipedInputStream();
        var clientOutput = new PipedOutputStream(serverInput);
        var clientInput = new PipedInputStream();
        var serverOutput = new PipedOutputStream(clientInput)) {
      var session = sessionThreads.submit(() -> LspServer.run(serverInput, serverOutput, BOTH));
      var client = new LspTransport(clientInput, clientOutput);
      var init = new JsonObject(Map.of("rootUri", new JsonString(site.toUri().toString())));
      client.write(request(1, "initialize", init));
      assertInstanceOf(
          JsonObject.class,
          ((ReadResult.Accepted)
                  sessionThreads.submit(client::read).get(5, TimeUnit.SECONDS).orElseThrow().body())
              .value());
      client.write(JsonRpc.notification("initialized"));
      client.write(
          new JsonObject(
              Map.of(
                  "jsonrpc",
                  new JsonString("2.0"),
                  "id",
                  new JsonInteger(2),
                  "method",
                  new JsonString("ae/elements"))));
      var response =
          (JsonObject)
              ((ReadResult.Accepted)
                      sessionThreads
                          .submit(client::read)
                          .get(10, TimeUnit.SECONDS)
                          .orElseThrow()
                          .body())
                  .value();
      assertEquals(new JsonInteger(2), response.members().get("id"));
      assertEquals(
          JsonBoolean.FALSE,
          ((JsonObject) response.members().get("result")).members().get("stale"));
      client.write(request(3, "shutdown", new JsonObject(Map.of())));
      sessionThreads.submit(client::read).get(5, TimeUnit.SECONDS);
      client.write(JsonRpc.notification("exit"));
      assertEquals(0, session.get(5, TimeUnit.SECONDS));
    } finally {
      sessionThreads.shutdownNow();
      assertTrue(sessionThreads.awaitTermination(5, TimeUnit.SECONDS));
    }
    assertEquals(before, siteEntries());
  }

  @Test
  void cancelsPendingFramedWorkspaceRequestWithoutALaterSuccess() throws Exception {
    OneBoxEditorSite.copyTo(site);
    try (var client = new FramedEditorClient(BOTH);
        var pause = client.pauseWorker()) {
      pause.awaitPaused();
      initialize(client);
      client.write(requestWithoutParams(7, "ae/elements"));
      awaitUnknownRequest(client, 8);
      client.write(
          JsonRpc.notification(
              "$/cancelRequest", new JsonObject(Map.of("id", new JsonInteger(7)))));
      assertEquals(JsonRpc.error(new JsonInteger(7), -32800, "Request cancelled"), client.read());
      pause.resume();
      client.write(requestWithoutParams(9, "ae/elements"));
      responseResult(client.read(), 9, JsonObject.class);
      shutdown(client, 10);
    }
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void confidenceBelongsOnlyToTheFixThatPassedItsTrial(boolean optIn) throws Exception {
    OneBoxEditorSite.copyTo(site);
    String uri = site.resolve("floor.ae").toUri().toString();
    var ae = new JsonObject(Map.of("fixConfidence", JsonBoolean.TRUE));
    var experimental = new JsonObject(Map.of("ae", ae));
    var capabilities = new JsonObject(optIn ? Map.of("experimental", experimental) : Map.of());
    try (var client = new FramedEditorClient(EditorInputs.NONE)) {
      initialize(client, capabilities);
      client.write(requestWithoutParams(2, "ae/elements"));
      responseResult(client.read(), 2, JsonObject.class);
      // The legacy grammar stops at the first slip per file. Keep the unrelated failure in a
      // separate document so both findings belong to the same compile.
      String other = site.resolve("second.ae").toUri().toString();
      client.write(openDocument(uri, 1, "group first { item : 1 }\n"));
      client.write(openDocument(other, 1, "group second { item = }\n"));
      var range =
          new JsonObject(
              Map.of(
                  "start", EditorWorkspace.position(new Position(0, 0)),
                  "end", EditorWorkspace.position(new Position(2, 0))));
      var params = new JsonObject(Map.of("textDocument", document(uri), "range", range));
      client.write(request(3, "textDocument/codeAction", params));
      var notifications = List.of(client.read(), client.read());
      var findings = published(notifications, uri).elements();
      assertEquals(1, findings.size());
      var unrelated = published(notifications, other).elements();
      assertEquals(1, unrelated.size());
      var fixes = diagnosticFixes(findings.getFirst());
      assertEquals(1, fixes.size());
      assertTrue(diagnosticFixes(unrelated.getFirst()).isEmpty());
      var fix = assertInstanceOf(JsonObject.class, fixes.getFirst()).members();
      assertEquals(optIn ? new JsonString("certain") : null, fix.get("sure"));
      assertEquals(optIn ? 4 : 3, fix.size());
      assertEquals(JsonBoolean.TRUE, fix.get("preferred"));

      var actions = responseResult(client.read(), 3, JsonArray.class).elements();
      assertEquals(1, actions.size());
      var action = assertInstanceOf(JsonObject.class, actions.getFirst()).members();
      assertEquals(new JsonArray(List.of(findings.getFirst())), action.get("diagnostics"));
      assertEquals(JsonBoolean.TRUE, action.get("isPreferred"));
      var data = assertInstanceOf(JsonObject.class, action.get("data")).members();
      assertEquals(fix.get("effect"), data.get("effect"));
      assertEquals(fix.get("sure"), data.get("sure"));
      assertEquals(optIn ? 2 : 1, data.size());
      shutdown(client, 4);
    }
  }

  private static List<JsonValue> diagnosticFixes(JsonValue diagnostic) {
    var members = assertInstanceOf(JsonObject.class, diagnostic).members();
    var data = assertInstanceOf(JsonObject.class, members.get("data")).members();
    return assertInstanceOf(JsonArray.class, data.get("fixes")).elements();
  }

  private void initialize(FramedEditorClient client) throws Exception {
    initialize(client, new JsonObject(Map.of()));
  }

  private void initialize(FramedEditorClient client, JsonObject capabilities) throws Exception {
    var rootUri = new JsonString(site.toUri().toString());
    var root = new JsonObject(Map.of("rootUri", rootUri, "capabilities", capabilities));
    client.write(request(1, "initialize", root));
    assertEquals(
        JsonRpc.result(
            new JsonInteger(1),
            Initialize.result(Encoding.UTF16, Initialize.RenamePreparation.UNSTATED)),
        client.read());
    client.write(JsonRpc.notification("initialized"));
  }

  /// The unknown-method reply follows every earlier input on the session's reader thread.
  private static void awaitUnknownRequest(FramedEditorClient client, int id) throws Exception {
    client.write(request(id, "unknown", new JsonObject(Map.of())));
    assertEquals(JsonRpc.error(new JsonInteger(id), -32601, "Method not found"), client.read());
  }

  private static void shutdown(FramedEditorClient client, int id) throws Exception {
    client.write(request(id, "shutdown", new JsonObject(Map.of())));
    assertEquals(JsonRpc.result(new JsonInteger(id), JsonNull.NULL), client.read());
    client.write(JsonRpc.notification("exit"));
    client.awaitExit();
  }

  /// Captures every site entry and the exact bytes of each regular file.
  private Map<Path, String> siteEntries() throws IOException {
    var entries = new LinkedHashMap<Path, String>();
    try (var paths = Files.walk(site)) {
      for (Path path : paths.sorted().toList()) {
        String value =
            Files.isDirectory(path)
                ? "directory"
                : Base64.getEncoder().encodeToString(Files.readAllBytes(path));
        entries.put(site.relativize(path), value);
      }
    }
    return entries;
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
}
