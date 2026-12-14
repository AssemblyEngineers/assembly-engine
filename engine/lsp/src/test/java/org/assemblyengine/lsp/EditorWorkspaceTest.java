package org.assemblyengine.lsp;

import static java.util.Objects.requireNonNull;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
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
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonBoolean;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.core.DigestPrefix;
import org.assemblyengine.engine.core.EditorInputs;
import org.assemblyengine.engine.core.EditorQuery.Declaration;
import org.assemblyengine.lsp.SourcePositions.Encoding;
import org.assemblyengine.lsp.SourcePositions.Position;
import org.assemblyengine.workspace.EditorContext;
import org.assemblyengine.workspace.OpenBuffers;
import org.assemblyengine.workspace.Workspace;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Tests read-only editor compiles, retained binding and buffer resynchronization.
class EditorWorkspaceTest {
  private static final Path FIXTURE =
      Path.of(System.getProperty("assembly.fixtureRoot"), "plan-directory", "one-box");

  /// The fixture's stored snapshot and registry dump, as the command line would select them.
  static final EditorInputs BOTH =
      new EditorInputs(
          Optional.of(new DigestPrefix("bda5")), Optional.of(new DigestPrefix("0fd2")));

  /// A client with no extension preferences.
  static final Initialize.Client PLAIN_CLIENT =
      new Initialize.Client(
          new EditorContext.Request(new EditorContext.Keep(), new EditorContext.Keep()),
          Initialize.Markup.PLAINTEXT,
          EditorWorkspace.StatusNotifications.OMIT);

  @TempDir Path site;

  @Test
  void retainsLastBindingAndRecompilesAcceptedBufferVersions() throws Exception {
    copy("site.ae");
    copy("floor.ae");
    copy(".ae/snapshots/bda553f67f242b910b86c6b2b82363ecbf609b26942769601719cf945125a3a7.json");
    copy(".ae/registry/0fd2c7aea8b8fe911e218e2fc73dfbda98a8421aa3bb9d315ae9e4d4804c40e0.json");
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
            EditorWorkspace.StatusNotifications.OMIT);

    try (var workspace = new EditorWorkspace(config)) {
      workspace.start();
      var initial = workspace.current().get(10, TimeUnit.SECONDS);
      assertTrue(initial.result().bound().isPresent());
      String originalId = workspace.view().bound().orElseThrow().id();
      var query =
          new EditorRequests.Query(
              "floor.ae", java.util.Optional.of(new Position(0, 0)), Declaration.OMIT);
      assertInstanceOf(
          LspSession.Success.class,
          EditorRequests.answer(
              "textDocument/completion",
              query,
              workspace,
              initial.result(),
              Initialize.Markup.PLAINTEXT));
      var hover =
          (LspSession.Success)
              EditorRequests.answer(
                  "textDocument/hover",
                  query,
                  workspace,
                  initial.result(),
                  Initialize.Markup.PLAINTEXT);
      var contents = (JsonObject) ((JsonObject) hover.value()).members().get("contents");
      String hoverText = ((JsonString) contents.members().get("value")).value();
      assertTrue(
          hoverText.startsWith("cells <name> { box: BOX, block: RESOURCE_ID, adopt?: ADOPTION }"),
          hoverText);
      var symbols =
          (LspSession.Success)
              EditorRequests.answer(
                  "textDocument/documentSymbol",
                  query,
                  workspace,
                  initial.result(),
                  Initialize.Markup.PLAINTEXT);
      assertEquals(1, ((JsonArray) symbols.value()).elements().size());
      var format =
          (LspSession.Success)
              EditorRequests.answer(
                  "textDocument/formatting",
                  query,
                  workspace,
                  initial.result(),
                  Initialize.Markup.PLAINTEXT);
      assertEquals(1, ((JsonArray) format.value()).elements().size());
      var definition =
          (LspSession.Success)
              EditorRequests.answer(
                  "textDocument/definition",
                  query,
                  workspace,
                  initial.result(),
                  Initialize.Markup.PLAINTEXT);
      assertEquals(new JsonArray(java.util.List.of()), definition.value());
      var references =
          (LspSession.Success)
              EditorRequests.answer(
                  "textDocument/references",
                  query,
                  workspace,
                  initial.result(),
                  Initialize.Markup.PLAINTEXT);
      assertEquals(new JsonArray(java.util.List.of()), references.value());
      var invalid =
          new EditorRequests.Query(
              "floor.ae", java.util.Optional.of(new Position(10000, 0)), Declaration.OMIT);
      assertEquals(
          new LspSession.Failure(-32602, "Invalid params"),
          EditorRequests.answer(
              "textDocument/hover",
              invalid,
              workspace,
              initial.result(),
              Initialize.Markup.PLAINTEXT));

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

  private void copy(String path) throws IOException {
    Path target = site.resolve(path);
    Files.createDirectories(target.getParent());
    Files.copy(FIXTURE.resolve(path), target);
  }

  @Test
  void currentWaiterFollowsAcceptedChangesToTheirCompiledVersion() throws Exception {
    copy("site.ae");
    copy("floor.ae");
    copy(".ae/snapshots/bda553f67f242b910b86c6b2b82363ecbf609b26942769601719cf945125a3a7.json");
    copy(".ae/registry/0fd2c7aea8b8fe911e218e2fc73dfbda98a8421aa3bb9d315ae9e4d4804c40e0.json");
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
            EditorWorkspace.StatusNotifications.OMIT);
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
    copy("site.ae");
    copy("floor.ae");
    copy(".ae/snapshots/bda553f67f242b910b86c6b2b82363ecbf609b26942769601719cf945125a3a7.json");
    copy(".ae/registry/0fd2c7aea8b8fe911e218e2fc73dfbda98a8421aa3bb9d315ae9e4d4804c40e0.json");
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
            EditorWorkspace.StatusNotifications.OMIT);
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
    copy("site.ae");
    copy("floor.ae");
    copy(".ae/snapshots/bda553f67f242b910b86c6b2b82363ecbf609b26942769601719cf945125a3a7.json");
    copy(".ae/registry/0fd2c7aea8b8fe911e218e2fc73dfbda98a8421aa3bb9d315ae9e4d4804c40e0.json");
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
            EditorWorkspace.StatusNotifications.OMIT);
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
  void notificationRejectsAnEntireMalformedWatchedBatch() throws Exception {
    copy("site.ae");
    copy("floor.ae");
    copy(".ae/snapshots/bda553f67f242b910b86c6b2b82363ecbf609b26942769601719cf945125a3a7.json");
    copy(".ae/registry/0fd2c7aea8b8fe911e218e2fc73dfbda98a8421aa3bb9d315ae9e4d4804c40e0.json");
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
    copy("site.ae");
    copy("floor.ae");
    copy(".ae/snapshots/bda553f67f242b910b86c6b2b82363ecbf609b26942769601719cf945125a3a7.json");
    copy(".ae/registry/0fd2c7aea8b8fe911e218e2fc73dfbda98a8421aa3bb9d315ae9e4d4804c40e0.json");
    var before = siteEntries();
    var timer = Executors.newSingleThreadScheduledExecutor();
    var workers = Executors.newFixedThreadPool(2);
    var selectors = EditorContext.start(BOTH);
    var threads = new Workspace.Threads(timer, workers);
    try (var operations = new EditorOperations(selectors, threads)) {
      operations.initialize(new Initialize.Selection(site, Encoding.UTF16, PLAIN_CLIENT), _ -> {});
      operations.initialized();
      var elements = new LspSession.Call("ae/elements", Optional.empty());
      var first =
          (LspSession.Success) operations.request(elements).orElseThrow().get(10, TimeUnit.SECONDS);
      assertEquals(JsonBoolean.FALSE, ((JsonObject) first.value()).members().get("stale"));
      var result = (JsonObject) first.value();
      var firstElement =
          (JsonObject) ((JsonArray) result.members().get("elements")).elements().getFirst();
      var range = (JsonObject) firstElement.members().get("range");
      var cellParams =
          new JsonObject(
              Map.of(
                  "path",
                  firstElement.members().get("path"),
                  "start",
                  range.members().get("start"),
                  "snapshot",
                  result.members().get("snapshot")));
      var cellCall = new LspSession.Call("ae/elementCells", Optional.of(cellParams));
      var cells =
          (LspSession.Success) operations.request(cellCall).orElseThrow().get(10, TimeUnit.SECONDS);
      assertFalse(
          ((JsonArray) ((JsonObject) cells.value()).members().get("runs")).elements().isEmpty());

      var membersCall = new LspSession.Call("ae/workspace/members", Optional.of(cellParams));
      var members =
          (JsonObject)
              ((LspSession.Success)
                      operations.request(membersCall).orElseThrow().get(10, TimeUnit.SECONDS))
                  .value();
      var declared = ((JsonArray) members.members().get("members")).elements();
      assertEquals(
          List.of("box", "block", "adopt"),
          declared.stream()
              .map(value -> ((JsonString) ((JsonObject) value).members().get("name")).value())
              .toList());
      assertEquals(JsonBoolean.FALSE, members.members().get("stale"));
      var settingsCall = new LspSession.Call("ae/workspace/settings", Optional.empty());
      var settings =
          (JsonObject)
              ((LspSession.Success)
                      operations.request(settingsCall).orElseThrow().get(10, TimeUnit.SECONDS))
                  .value();
      assertEquals(members.members().get("compile"), settings.members().get("compile"));

      var target =
          new JsonObject(
              Map.of("uri", new JsonString(site.resolve("floor.ae").toUri().toString())));
      var position =
          new JsonObject(Map.of("line", new JsonInteger(0), "character", new JsonInteger(0)));
      var located = new JsonObject(Map.of("textDocument", target, "position", position));
      var hoverCall = new LspSession.Call("textDocument/hover", Optional.of(located));
      var hover =
          (LspSession.Success)
              requireNonNull(
                  assertDoesNotThrow(
                      () -> operations.request(hoverCall).orElseThrow().get(10, TimeUnit.SECONDS)));
      var contents = (JsonObject) ((JsonObject) hover.value()).members().get("contents");
      String hoverText = ((JsonString) contents.members().get("value")).value();
      assertTrue(
          hoverText.startsWith("cells <name> { box: BOX, block: RESOURCE_ID, adopt?: ADOPTION }"),
          hoverText);
      var symbolsCall =
          new LspSession.Call(
              "textDocument/documentSymbol",
              Optional.of(new JsonObject(Map.of("textDocument", target))));
      var symbols =
          (LspSession.Success)
              operations.request(symbolsCall).orElseThrow().get(10, TimeUnit.SECONDS);
      assertEquals(1, ((JsonArray) symbols.value()).elements().size());
      var options =
          new JsonObject(Map.of("tabSize", new JsonInteger(4), "insertSpaces", JsonBoolean.TRUE));
      var formatCall =
          new LspSession.Call(
              "textDocument/formatting",
              Optional.of(new JsonObject(Map.of("textDocument", target, "options", options))));
      var format =
          (LspSession.Success)
              operations.request(formatCall).orElseThrow().get(10, TimeUnit.SECONDS);
      assertEquals(1, ((JsonArray) format.value()).elements().size());

      var document =
          new JsonObject(
              Map.of(
                  "uri",
                  new JsonString(site.resolve("floor.ae").toUri().toString()),
                  "languageId",
                  new JsonString("ae"),
                  "version",
                  new JsonInteger(1),
                  "text",
                  new JsonString("cells floor {\n")));
      operations.notification(
          new LspSession.Call(
              "textDocument/didOpen",
              Optional.of(new JsonObject(Map.of("textDocument", document)))));
      var stale =
          (LspSession.Success) operations.request(elements).orElseThrow().get(10, TimeUnit.SECONDS);
      assertEquals(JsonBoolean.TRUE, ((JsonObject) stale.value()).members().get("stale"));
      var staleMembers =
          (JsonObject)
              ((LspSession.Success)
                      operations.request(membersCall).orElseThrow().get(10, TimeUnit.SECONDS))
                  .value();
      assertEquals(JsonBoolean.TRUE, staleMembers.members().get("stale"));
      assertEquals(members.members().get("compile"), staleMembers.members().get("compile"));
      var invalid =
          new LspSession.Call("textDocument/hover", Optional.of(new JsonObject(Map.of())));
      assertEquals(
          new LspSession.Failure(-32602, "Invalid params"),
          operations.request(invalid).orElseThrow().get(10, TimeUnit.SECONDS));
    } finally {
      timer.shutdownNow();
      workers.shutdownNow();
      assertTrue(timer.awaitTermination(5, TimeUnit.SECONDS));
      assertTrue(workers.awaitTermination(5, TimeUnit.SECONDS));
    }
    assertEquals(before, siteEntries());
  }

  @Test
  void invalidDiskEncodingTakesPrecedenceOverAnOpenBuffer() throws Exception {
    copy("site.ae");
    copy("floor.ae");
    copy(".ae/snapshots/bda553f67f242b910b86c6b2b82363ecbf609b26942769601719cf945125a3a7.json");
    copy(".ae/registry/0fd2c7aea8b8fe911e218e2fc73dfbda98a8421aa3bb9d315ae9e4d4804c40e0.json");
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
            EditorWorkspace.StatusNotifications.OMIT);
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
    copy("site.ae");
    copy("floor.ae");
    copy(".ae/snapshots/bda553f67f242b910b86c6b2b82363ecbf609b26942769601719cf945125a3a7.json");
    copy(".ae/registry/0fd2c7aea8b8fe911e218e2fc73dfbda98a8421aa3bb9d315ae9e4d4804c40e0.json");
    var before = siteEntries();
    String floor = Files.readString(site.resolve("floor.ae"));
    String siteText = Files.readString(site.resolve("site.ae"));
    String floorUri = site.resolve("floor.ae").toUri().toString();
    String siteUri = site.resolve("site.ae").toUri().toString();

    var timer = Executors.newSingleThreadScheduledExecutor();
    var workers = Executors.newSingleThreadExecutor();
    var sessionThreads = Executors.newFixedThreadPool(2);

    var selectors = EditorContext.start(BOTH);
    var operations = new EditorOperations(selectors, new Workspace.Threads(timer, workers));
    var clientInput = new PipedInputStream();
    var serverOutput = new PipedOutputStream(clientInput);

    try (var serverInput = new PipedInputStream();
        var clientOutput = new PipedOutputStream(serverInput);
        clientInput;
        serverOutput) {
      var session =
          sessionThreads.submit(() -> new LspSession(serverInput, serverOutput, operations).run());
      var client = new LspTransport(clientInput, clientOutput);

      client.write(
          request(
              1,
              "initialize",
              new JsonObject(Map.of("rootUri", new JsonString(site.toUri().toString())))));
      readFrame(client, sessionThreads);
      client.write(JsonRpc.notification("initialized"));

      client.write(openDocument(floorUri, 5, "cells floor {\n"));
      client.write(openDocument(siteUri, 3, siteText));
      var diagnostics = readFrame(client, sessionThreads);

      assertEquals(
          new JsonString("textDocument/publishDiagnostics"), diagnostics.members().get("method"));
      var diagnosticParams = (JsonObject) diagnostics.members().get("params");
      assertEquals(new JsonString(floorUri), diagnosticParams.members().get("uri"));
      assertEquals(new JsonInteger(5), diagnosticParams.members().get("version"));
      assertFalse(((JsonArray) diagnosticParams.members().get("diagnostics")).elements().isEmpty());

      clientOutput.write("Content-Length: 1\r\n\r\n{".getBytes(StandardCharsets.US_ASCII));
      clientOutput.flush();
      assertEquals(
          JsonRpc.error(JsonNull.NULL, -32700, "Parse error"), readFrame(client, sessionThreads));
      assertEquals(JsonRpc.notification("ae/resync"), readFrame(client, sessionThreads));

      client.write(changeDocument(floorUri, 4, "bad lower version"));
      client.write(changeDocument(floorUri, 6, floor));
      client.write(request(9, "unknown", new JsonObject(Map.of())));
      assertEquals(
          JsonRpc.error(new JsonInteger(9), -32601, "Method not found"),
          readFrame(client, sessionThreads));

      timer.schedule(() -> {}, 200, TimeUnit.MILLISECONDS).get(5, TimeUnit.SECONDS);
      workers.submit(() -> {}).get(5, TimeUnit.SECONDS);

      client.write(requestWithoutParams(2, "ae/elements"));
      assertEquals(
          JsonRpc.error(new JsonInteger(2), -32801, "Content modified"),
          readFrame(client, sessionThreads));

      client.write(
          JsonRpc.notification(
              "textDocument/didClose",
              new JsonObject(
                  Map.of("textDocument", new JsonObject(Map.of("uri", new JsonString(siteUri)))))));
      client.write(requestWithoutParams(3, "ae/elements"));
      var cleared = readFrame(client, sessionThreads);

      assertEquals(
          new JsonString("textDocument/publishDiagnostics"), cleared.members().get("method"));
      var clearedParams = (JsonObject) cleared.members().get("params");
      assertEquals(new JsonString(floorUri), clearedParams.members().get("uri"));
      assertEquals(new JsonInteger(6), clearedParams.members().get("version"));
      assertEquals(new JsonArray(List.of()), clearedParams.members().get("diagnostics"));

      var result = (JsonObject) readFrame(client, sessionThreads).members().get("result");
      assertEquals(JsonBoolean.FALSE, result.members().get("stale"));
      assertEquals(
          new JsonObject(Map.of("floor.ae", new JsonInteger(6))), result.members().get("versions"));

      var started = new CountDownLatch(1);
      var release = new CountDownLatch(1);
      var blocker =
          workers.submit(() -> {
            started.countDown();
            return release.await(10, TimeUnit.SECONDS);
          });

      try {
        assertTrue(started.await(5, TimeUnit.SECONDS));

        client.write(changeDocument(floorUri, 5, "invalid lower version"));
        var document = new JsonObject(Map.of("uri", new JsonString(floorUri)));
        client.write(
            JsonRpc.notification(
                "textDocument/didSave",
                new JsonObject(
                    Map.of(
                        "textDocument", document, "text", new JsonString("invalid saved text")))));

        client.write(requestWithoutParams(7, "ae/elements"));
        client.write(request(8, "unknown", new JsonObject(Map.of())));
        assertEquals(
            JsonRpc.error(new JsonInteger(8), -32601, "Method not found"),
            readFrame(client, sessionThreads));

        release.countDown();
        assertTrue(blocker.get(5, TimeUnit.SECONDS));
        var saved = (JsonObject) readFrame(client, sessionThreads).members().get("result");
        assertEquals(JsonBoolean.FALSE, saved.members().get("stale"));
        assertEquals(
            new JsonObject(Map.of("floor.ae", new JsonInteger(6))),
            saved.members().get("versions"));
      } finally {
        release.countDown();
      }
      client.write(request(4, "shutdown", new JsonObject(Map.of())));
      assertEquals(new JsonInteger(4), readFrame(client, sessionThreads).members().get("id"));
      client.write(JsonRpc.notification("exit"));
      assertEquals(0, session.get(5, TimeUnit.SECONDS));

      serverOutput.close();
      assertTrue(sessionThreads.submit(client::read).get(5, TimeUnit.SECONDS).isEmpty());
    } finally {
      operations.close();
      timer.shutdownNow();
      workers.shutdownNow();
      sessionThreads.shutdownNow();

      assertTrue(timer.awaitTermination(5, TimeUnit.SECONDS));
      assertTrue(workers.awaitTermination(5, TimeUnit.SECONDS));
      assertTrue(sessionThreads.awaitTermination(5, TimeUnit.SECONDS));
    }

    assertEquals(before, siteEntries());
  }

  @Test
  void framedInvalidIncrementalChangeLeavesAcceptedBufferAndDiagnosticsUnchanged()
      throws Exception {
    copy("site.ae");
    copy("floor.ae");
    copy(".ae/snapshots/bda553f67f242b910b86c6b2b82363ecbf609b26942769601719cf945125a3a7.json");
    copy(".ae/registry/0fd2c7aea8b8fe911e218e2fc73dfbda98a8421aa3bb9d315ae9e4d4804c40e0.json");

    String floor = Files.readString(site.resolve("floor.ae"));
    String floorUri = site.resolve("floor.ae").toUri().toString();
    var timer = Executors.newSingleThreadScheduledExecutor();
    var workers = Executors.newSingleThreadExecutor();
    var sessionThreads = Executors.newFixedThreadPool(2);
    var selectors = EditorContext.start(BOTH);
    var operations = new EditorOperations(selectors, new Workspace.Threads(timer, workers));

    try (var serverInput = new PipedInputStream();
        var clientOutput = new PipedOutputStream(serverInput);
        var clientInput = new PipedInputStream();
        var serverOutput = new PipedOutputStream(clientInput)) {
      var session =
          sessionThreads.submit(() -> new LspSession(serverInput, serverOutput, operations).run());
      var client = new LspTransport(clientInput, clientOutput);

      client.write(
          request(
              1,
              "initialize",
              new JsonObject(Map.of("rootUri", new JsonString(site.toUri().toString())))));
      assertEquals(
          JsonRpc.result(new JsonInteger(1), Initialize.result(Encoding.UTF16)),
          readFrame(client, sessionThreads));
      client.write(JsonRpc.notification("initialized"));

      client.write(requestWithoutParams(2, "ae/elements"));
      readResponse(client, sessionThreads, 2);
      client.write(openDocument(floorUri, 5, floor));
      client.write(requestWithoutParams(3, "ae/elements"));
      var accepted = readResponse(client, sessionThreads, 3);
      var acceptedResult = (JsonObject) accepted.members().get("result");
      assertEquals(
          new JsonObject(Map.of("floor.ae", new JsonInteger(5))),
          acceptedResult.members().get("versions"));
      var elements = (JsonArray) acceptedResult.members().get("elements");
      assertEquals(
          new JsonString("floor"),
          ((JsonObject) elements.elements().getFirst()).members().get("name"));

      client.write(incrementalChangeDocument(floorUri, 6, "cells replacement {\n"));
      client.write(requestWithoutParams(4, "ae/elements"));

      assertEquals(
          JsonRpc.result(new JsonInteger(4), acceptedResult), readFrame(client, sessionThreads));

      client.write(
          request(
              5,
              "textDocument/formatting",
              new JsonObject(
                  Map.of(
                      "textDocument",
                      new JsonObject(Map.of("uri", new JsonString(floorUri))),
                      "options",
                      new JsonObject(
                          Map.of(
                              "insertSpaces", JsonBoolean.TRUE, "tabSize", new JsonInteger(2)))))));
      var formatted = readResponse(client, sessionThreads, 5);
      var edits = (JsonArray) formatted.members().get("result");
      // The fixture's file is laid out with its box on several lines, which canonical form puts on
      // one.
      assertEquals(
          new JsonString(
              """
              cells floor {
                box = { min = [0, 0, 0] max = [15, 0, 15] }
                block = "minecraft:stone"
              }
              """),
          ((JsonObject) edits.elements().getFirst()).members().get("newText"));

      client.write(request(6, "shutdown", new JsonObject(Map.of())));
      readFrame(client, sessionThreads);
      client.write(JsonRpc.notification("exit"));
      assertEquals(0, session.get(5, TimeUnit.SECONDS));
    } finally {
      operations.close();
      timer.shutdownNow();
      workers.shutdownNow();
      sessionThreads.shutdownNow();

      assertTrue(timer.awaitTermination(5, TimeUnit.SECONDS));
      assertTrue(workers.awaitTermination(5, TimeUnit.SECONDS));
      assertTrue(sessionThreads.awaitTermination(5, TimeUnit.SECONDS));
    }
  }

  private static JsonObject readFrame(LspTransport client, ExecutorService threads)
      throws Exception {
    var frame = threads.submit(client::read).get(10, TimeUnit.SECONDS).orElseThrow();

    return (JsonObject) ((ReadResult.Accepted) frame.body()).value();
  }

  private static JsonObject readResponse(LspTransport client, ExecutorService threads, int id)
      throws Exception {
    JsonObject response;
    do {
      response = readFrame(client, threads);
    } while (!new JsonInteger(id).equals(response.members().get("id")));

    return response;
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

    return JsonRpc.notification(
        "textDocument/didOpen", new JsonObject(Map.of("textDocument", document)));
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
    copy("site.ae");
    copy("floor.ae");
    copy(".ae/snapshots/bda553f67f242b910b86c6b2b82363ecbf609b26942769601719cf945125a3a7.json");
    copy(".ae/registry/0fd2c7aea8b8fe911e218e2fc73dfbda98a8421aa3bb9d315ae9e4d4804c40e0.json");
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
    copy("site.ae");
    copy("floor.ae");
    copy(".ae/snapshots/bda553f67f242b910b86c6b2b82363ecbf609b26942769601719cf945125a3a7.json");
    copy(".ae/registry/0fd2c7aea8b8fe911e218e2fc73dfbda98a8421aa3bb9d315ae9e4d4804c40e0.json");
    var timer = Executors.newSingleThreadScheduledExecutor();
    var workers = Executors.newSingleThreadExecutor();
    var sessionThreads = Executors.newFixedThreadPool(2);
    var started = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    var blocker =
        workers.submit(() -> {
          started.countDown();
          return release.await(10, TimeUnit.SECONDS);
        });
    var selectors = EditorContext.start(BOTH);
    var operations = new EditorOperations(selectors, new Workspace.Threads(timer, workers));
    var clientInput = new PipedInputStream();
    var serverOutput = new PipedOutputStream(clientInput);
    try (var serverInput = new PipedInputStream();
        var clientOutput = new PipedOutputStream(serverInput);
        clientInput;
        serverOutput) {
      assertTrue(started.await(5, TimeUnit.SECONDS));
      var session =
          sessionThreads.submit(() -> new LspSession(serverInput, serverOutput, operations).run());
      var client = new LspTransport(clientInput, clientOutput);
      client.write(
          request(
              1,
              "initialize",
              new JsonObject(Map.of("rootUri", new JsonString(site.toUri().toString())))));
      var initialized = sessionThreads.submit(client::read).get(5, TimeUnit.SECONDS).orElseThrow();
      assertEquals(
          new JsonInteger(1),
          ((JsonObject) ((ReadResult.Accepted) initialized.body()).value()).members().get("id"));
      client.write(JsonRpc.notification("initialized"));
      client.write(
          new JsonObject(
              Map.of(
                  "jsonrpc",
                  new JsonString("2.0"),
                  "id",
                  new JsonInteger(7),
                  "method",
                  new JsonString("ae/elements"))));
      client.write(request(8, "unknown", new JsonObject(Map.of())));
      var barrier = sessionThreads.submit(client::read).get(5, TimeUnit.SECONDS).orElseThrow();
      assertEquals(
          JsonRpc.error(new JsonInteger(8), -32601, "Method not found"),
          ((ReadResult.Accepted) barrier.body()).value());
      client.write(
          JsonRpc.notification(
              "$/cancelRequest", new JsonObject(Map.of("id", new JsonInteger(7)))));
      var cancelled = sessionThreads.submit(client::read).get(5, TimeUnit.SECONDS).orElseThrow();
      assertEquals(
          JsonRpc.error(new JsonInteger(7), -32800, "Request cancelled"),
          ((ReadResult.Accepted) cancelled.body()).value());
      release.countDown();
      assertTrue(blocker.get(5, TimeUnit.SECONDS));
      client.write(
          new JsonObject(
              Map.of(
                  "jsonrpc",
                  new JsonString("2.0"),
                  "id",
                  new JsonInteger(9),
                  "method",
                  new JsonString("ae/elements"))));
      var current = sessionThreads.submit(client::read).get(10, TimeUnit.SECONDS).orElseThrow();
      assertEquals(
          new JsonInteger(9),
          ((JsonObject) ((ReadResult.Accepted) current.body()).value()).members().get("id"));
      client.write(request(10, "shutdown", new JsonObject(Map.of())));
      var shutdown = sessionThreads.submit(client::read).get(5, TimeUnit.SECONDS).orElseThrow();
      assertEquals(
          new JsonInteger(10),
          ((JsonObject) ((ReadResult.Accepted) shutdown.body()).value()).members().get("id"));
      client.write(JsonRpc.notification("exit"));
      assertEquals(0, session.get(5, TimeUnit.SECONDS));
      serverOutput.close();
      assertTrue(sessionThreads.submit(client::read).get(5, TimeUnit.SECONDS).isEmpty());
    } finally {
      release.countDown();
      operations.close();
      timer.shutdownNow();
      workers.shutdownNow();
      sessionThreads.shutdownNow();
      assertTrue(timer.awaitTermination(5, TimeUnit.SECONDS));
      assertTrue(workers.awaitTermination(5, TimeUnit.SECONDS));
      assertTrue(sessionThreads.awaitTermination(5, TimeUnit.SECONDS));
    }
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
