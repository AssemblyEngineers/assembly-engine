package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.core.EditorInputs;
import org.assemblyengine.lsp.CompileChannel;
import org.assemblyengine.lsp.LspServer;
import org.assemblyengine.serve.ChildChannel;
import org.assemblyengine.serve.Delivery;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Exercises worker dispatch with a compiled checkpoint and an independently loaded jar.
class WorkerToolsTest {
  @TempDir Path site;

  @Test
  void beginsMovesAndCommitsThroughTheWorkerChannel() throws Exception {
    var fingerprints = WorkerListFixtures.install(site);
    byte[] text = "bank bank1 { width = 41 }\n".getBytes(StandardCharsets.UTF_8);
    Files.writeString(site.resolve("bank.ae"), "bank disk { width = 9 }\n");
    JsonObject checkpoint = checkpoint(text);
    var init = json("{\"rootUri\":\"" + site.toUri() + "\",\"capabilities\":{}}");
    var current =
        new Delivery.Current(
            init,
            List.of(
                new JsonObject(
                    Map.of(
                        "path",
                        new JsonString("bank.ae"),
                        "text",
                        new JsonString(new String(text, StandardCharsets.UTF_8)),
                        "version",
                        new JsonInteger(9)))));
    var load =
        new Delivery.Load(
            Map.of("fixture.earthworks", fingerprints.get("fixture.earthworks")),
            List.of("fixture.earthworks"),
            java.util.List.of(),
            Optional.of(checkpoint),
            0,
            current);
    var retained = new Delivery.Retained(Optional.of("snap"), false, Optional.of(load));
    var output = new ByteArrayOutputStream();
    var channel = new ChildChannel(new ByteArrayInputStream(new byte[0]), output);
    var tools = new WorkerTools(site, new WorkerLists(site));

    tools.handle(
        channel,
        json(
            "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"ae/tool/begin\",\"params\":{\"component\":\"fixture.earthworks\",\"tool\":\"zeta\",\"target\":{\"path\":\"bank.ae\",\"start\":{\"line\":0,\"character\":0}}}}"),
        retained);
    tools.handle(
        channel,
        json(
            "{\"jsonrpc\":\"2.0\",\"method\":\"ae/tool/move\",\"params\":{\"session\":\"1\",\"handle\":\"height\",\"index\":0,\"position\":[370,88,610]}}"),
        retained);
    tools.handle(
        channel,
        json(
            "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"ae/tool/commit\",\"params\":{\"session\":\"1\"}}"),
        retained);

    String sent = output.toString(StandardCharsets.UTF_8);
    assertTrue(sent.contains("\"position\":[41,17,39]"), sent);
    assertTrue(sent.contains("\"position\":[250,17,500]"), sent);
    assertTrue(sent.contains("\"method\":\"ae/tool/preview\""), sent);
    assertTrue(sent.contains("width = 250"), sent);
    assertTrue(sent.contains("\"version\":9"), sent);
  }

  @Test
  void refusesReadinessTargetsAndEndedSessionsBeforeCallingTools() throws Exception {
    var fingerprints = WorkerListFixtures.install(site);
    byte[] text = "bank bank1 { width = 41 }\n".getBytes(StandardCharsets.UTF_8);
    Files.write(site.resolve("bank.ae"), text);
    var current =
        new Delivery.Current(
            json("{\"rootUri\":\"" + site.toUri() + "\",\"capabilities\":{}}"), List.of());
    var load =
        new Delivery.Load(
            Map.of("fixture.earthworks", fingerprints.get("fixture.earthworks")),
            List.of("fixture.earthworks"),
            java.util.List.of(),
            Optional.of(checkpoint(text)),
            0,
            current);
    var retained = new Delivery.Retained(Optional.of("snap"), false, Optional.of(load));
    var blocked = new Delivery.Retained(Optional.of("snap"), true, Optional.of(load));
    var output = new ByteArrayOutputStream();
    var channel = new ChildChannel(new ByteArrayInputStream(new byte[0]), output);
    var tools = new WorkerTools(site, new WorkerLists(site));

    tools.handle(
        channel,
        json(
            "{\"id\":10,\"method\":\"ae/tool/begin\",\"params\":{\"component\":\"bad\",\"tool\":\"missing\",\"target\":{\"path\":\"missing.ae\",\"start\":{\"line\":0,\"character\":0}}}}"),
        blocked);
    tools.handle(
        channel,
        json(
            "{\"id\":19,\"method\":\"ae/tool/scratch\",\"params\":{\"component\":\"bad\",\"tool\":\"missing\",\"path\":\"missing.ae\",\"kind\":\"BAD\",\"name\":\"bank2\"}}"),
        blocked);
    tools.handle(channel, json("{\"id\":20,\"method\":\"ae/tool/other\",\"params\":{}}"), retained);
    tools.handle(
        channel,
        json(
            "{\"id\":11,\"method\":\"ae/tool/begin\",\"params\":{\"component\":\"bad\",\"tool\":\"missing\",\"target\":{\"path\":\"missing.ae\",\"snapshot\":\"old\",\"start\":{\"line\":0,\"character\":0}}}}"),
        retained);
    tools.handle(
        channel,
        json(
            "{\"id\":12,\"method\":\"ae/tool/begin\",\"params\":{\"component\":\"bad\",\"tool\":\"missing\",\"target\":{\"path\":\"missing.ae\",\"start\":{\"line\":0,\"character\":0}}}}"),
        retained);
    tools.handle(
        channel,
        json(
            "{\"id\":13,\"method\":\"ae/tool/begin\",\"params\":{\"component\":\"fixture.earthworks\",\"tool\":\"zeta\",\"target\":{\"path\":\"missing.ae\",\"start\":{\"line\":0,\"character\":0}}}}"),
        retained);
    tools.handle(
        channel,
        json(
            "{\"id\":1,\"method\":\"ae/tool/begin\",\"params\":{\"component\":\"fixture.earthworks\",\"tool\":\"zeta\",\"target\":{\"path\":\"bank.ae\",\"start\":{\"line\":0,\"character\":0}}}}"),
        retained);
    tools.handle(
        channel,
        json(
            "{\"id\":14,\"method\":\"ae/tool/scratch\",\"params\":{\"component\":\"fixture.earthworks\",\"tool\":\"zeta\",\"path\":\"bank.ae\",\"kind\":\"other\",\"name\":\"bank2\"}}"),
        retained);
    tools.handle(
        channel,
        json(
            "{\"id\":15,\"method\":\"ae/tool/scratch\",\"params\":{\"component\":\"fixture.earthworks\",\"tool\":\"zeta\",\"path\":\"bank.ae\",\"kind\":\"bank\",\"name\":\"bank1\"}}"),
        retained);
    tools.handle(
        channel,
        json(
            "{\"id\":16,\"method\":\"ae/tool/scratch\",\"params\":{\"component\":\"fixture.earthworks\",\"tool\":\"zeta\",\"path\":\"bank.ae\",\"kind\":\"bank\",\"name\":\"bank2\"}}"),
        retained);
    tools.handle(
        channel,
        json("{\"id\":2,\"method\":\"ae/tool/cancel\",\"params\":{\"session\":\"1\"}}"),
        retained);
    tools.handle(
        channel,
        json("{\"id\":17,\"method\":\"ae/tool/commit\",\"params\":{\"session\":\"1\"}}"),
        retained);
    int endedSize = output.size();
    tools.handle(
        channel,
        json(
            "{\"method\":\"ae/tool/move\",\"params\":{\"session\":\"1\",\"handle\":\"height\",\"index\":0,\"position\":[1,2,3]}}"),
        retained);
    assertTrue(endedSize == output.size(), "an ended session's move has no response");
    var legacy = new java.util.LinkedHashMap<>(load.checkpoint().orElseThrow().members());
    legacy.remove("authoring");
    var oldLoad =
        new Delivery.Load(
            load.fingerprints(),
            load.uses(),
            java.util.List.of(),
            Optional.of(new JsonObject(legacy)),
            1,
            current);
    tools.handle(
        channel,
        json(
            "{\"id\":18,\"method\":\"ae/tool/begin\",\"params\":{\"component\":\"bad\",\"tool\":\"missing\",\"target\":{\"path\":\"bank.ae\",\"start\":{\"line\":0,\"character\":0}}}}"),
        new Delivery.Retained(Optional.of("snap"), false, Optional.of(oldLoad)));

    String sent = output.toString(StandardCharsets.UTF_8);
    Map.of(
            "Compile stopped",
            10,
            "Content modified",
            11,
            "Unknown tool",
            12,
            "Unknown element",
            13,
            "Wrong kind",
            14,
            "Name taken",
            15,
            "Session open",
            16,
            "Unknown session",
            17)
        .forEach((expected, id) ->
            assertTrue(
                sent.contains("\"message\":\"" + expected + "\"},\"id\":" + id),
                expected + " for " + id + " in " + sent));
    assertTrue(sent.contains("\"message\":\"Content modified\"},\"id\":18"), sent);
    assertTrue(sent.contains("\"message\":\"Invalid params\"},\"id\":19"), sent);
    assertTrue(sent.contains("\"message\":\"Method not found\"},\"id\":20"), sent);
  }

  @Test
  void failedBeginReportsFailureWithoutIssuingASession() throws Exception {
    var fingerprints = WorkerListFixtures.install(site);
    byte[] text = "bank bank1 { width = 666 }\n".getBytes(StandardCharsets.UTF_8);
    Files.write(site.resolve("bank.ae"), text);
    var current =
        new Delivery.Current(
            json("{\"rootUri\":\"" + site.toUri() + "\",\"capabilities\":{}}"), List.of());
    var load =
        new Delivery.Load(
            Map.of("fixture.earthworks", fingerprints.get("fixture.earthworks")),
            List.of("fixture.earthworks"),
            java.util.List.of(),
            Optional.of(checkpoint(text)),
            0,
            current);
    var output = new ByteArrayOutputStream();
    var channel = new ChildChannel(new ByteArrayInputStream(new byte[0]), output);
    var tools = new WorkerTools(site, new WorkerLists(site));
    assertThrows(
        java.io.IOException.class,
        () ->
            tools.handle(
                channel,
                json(
                    "{\"id\":1,\"method\":\"ae/tool/begin\",\"params\":{\"component\":\"fixture.earthworks\",\"tool\":\"zeta\",\"target\":{\"path\":\"bank.ae\",\"start\":{\"line\":0,\"character\":0}}}}"),
                new Delivery.Retained(Optional.of("snap"), false, Optional.of(load))));
    String sent = output.toString(StandardCharsets.UTF_8);
    assertTrue(sent.contains("\"data\":\"tool_failed\""), sent);
    assertTrue(!sent.contains("\"data\":\"tool_session\""), sent);
  }

  @Test
  void failedMoveReportsFailureAfterTheSessionWasIssued() throws Exception {
    var fingerprints = WorkerListFixtures.install(site);
    byte[] text = "bank bank1 { width = 41 }\n".getBytes(StandardCharsets.UTF_8);
    Files.write(site.resolve("bank.ae"), text);
    var current =
        new Delivery.Current(
            json("{\"rootUri\":\"" + site.toUri() + "\",\"capabilities\":{}}"), List.of());
    var load =
        new Delivery.Load(
            Map.of("fixture.earthworks", fingerprints.get("fixture.earthworks")),
            List.of("fixture.earthworks"),
            java.util.List.of(),
            Optional.of(checkpoint(text)),
            0,
            current);
    var retained = new Delivery.Retained(Optional.of("snap"), false, Optional.of(load));
    var output = new ByteArrayOutputStream();
    var channel = new ChildChannel(new ByteArrayInputStream(new byte[0]), output);
    var tools = new WorkerTools(site, new WorkerLists(site));
    tools.handle(
        channel,
        json(
            "{\"id\":1,\"method\":\"ae/tool/begin\",\"params\":{\"component\":\"fixture.earthworks\",\"tool\":\"zeta\",\"target\":{\"path\":\"bank.ae\",\"start\":{\"line\":0,\"character\":0}}}}"),
        retained);
    assertThrows(
        java.io.IOException.class,
        () ->
            tools.handle(
                channel,
                json(
                    "{\"method\":\"ae/tool/move\",\"params\":{\"session\":\"1\",\"handle\":\"height\",\"index\":0,\"position\":[750,17,0]}}"),
                retained));
    String sent = output.toString(StandardCharsets.UTF_8);
    assertTrue(sent.contains("\"data\":\"tool_session\""), sent);
    assertTrue(sent.contains("\"data\":\"tool_failed\""), sent);
    assertTrue(!sent.contains("ae/tool/preview"), sent);
  }

  @Test
  void invalidInitialStateAndProposalReportFailureWithoutIssuingAnId() throws Exception {
    var fingerprints = WorkerListFixtures.install(site);
    for (long width : List.of(667L, 668L)) {
      byte[] text = ("bank bank1 { width = " + width + " }\n").getBytes(StandardCharsets.UTF_8);
      Files.write(site.resolve("bank.ae"), text);
      var current =
          new Delivery.Current(
              json("{\"rootUri\":\"" + site.toUri() + "\",\"capabilities\":{}}"), List.of());
      var load =
          new Delivery.Load(
              Map.of("fixture.earthworks", fingerprints.get("fixture.earthworks")),
              List.of("fixture.earthworks"),
              java.util.List.of(),
              Optional.of(checkpoint(text)),
              0,
              current);
      var output = new ByteArrayOutputStream();
      var channel = new ChildChannel(new ByteArrayInputStream(new byte[0]), output);
      var tools = new WorkerTools(site, new WorkerLists(site));
      assertThrows(
          java.io.IOException.class,
          () ->
              tools.handle(
                  channel,
                  json(
                      "{\"id\":1,\"method\":\"ae/tool/begin\",\"params\":{\"component\":\"fixture.earthworks\",\"tool\":\"zeta\",\"target\":{\"path\":\"bank.ae\",\"start\":{\"line\":0,\"character\":0}}}}"),
                  new Delivery.Retained(Optional.of("snap"), false, Optional.of(load))));
      String sent = output.toString(StandardCharsets.UTF_8);
      assertTrue(sent.contains("\"data\":\"tool_failed\""), sent);
      assertTrue(!sent.contains("\"data\":\"tool_session\""), sent);
    }
  }

  @Test
  void throwingTerminalCallbacksReportFailureAfterIssuingAnId() throws Exception {
    var fingerprints = WorkerListFixtures.install(site);
    byte[] text = "bank bank1 { width = 41 }\n".getBytes(StandardCharsets.UTF_8);
    Files.write(site.resolve("bank.ae"), text);
    var current =
        new Delivery.Current(
            json("{\"rootUri\":\"" + site.toUri() + "\",\"capabilities\":{}}"), List.of());
    var load =
        new Delivery.Load(
            Map.of("fixture.earthworks", fingerprints.get("fixture.earthworks")),
            List.of("fixture.earthworks"),
            java.util.List.of(),
            Optional.of(checkpoint(text)),
            0,
            current);
    var retained = new Delivery.Retained(Optional.of("snap"), false, Optional.of(load));
    for (String operation : List.of("commit", "cancel")) {
      var output = new ByteArrayOutputStream();
      var channel = new ChildChannel(new ByteArrayInputStream(new byte[0]), output);
      var tools = new WorkerTools(site, new WorkerLists(site));
      tools.handle(
          channel,
          json(
              "{\"id\":1,\"method\":\"ae/tool/begin\",\"params\":{\"component\":\"fixture.earthworks\",\"tool\":\"zeta\",\"target\":{\"path\":\"bank.ae\",\"start\":{\"line\":0,\"character\":0}}}}"),
          retained);
      int x = operation.equals("commit") ? 1250 : 1500;
      tools.handle(
          channel,
          json(
              "{\"method\":\"ae/tool/move\",\"params\":{\"session\":\"1\",\"handle\":\"height\",\"index\":0,\"position\":["
                  + x
                  + ",17,0]}}"),
          retained);
      assertThrows(
          java.io.IOException.class,
          () ->
              tools.handle(
                  channel,
                  json(
                      "{\"id\":2,\"method\":\"ae/tool/"
                          + operation
                          + "\",\"params\":{\"session\":\"1\"}}"),
                  retained));
      String sent = output.toString(StandardCharsets.UTF_8);
      assertTrue(sent.contains("\"data\":\"tool_session\""), sent);
      assertTrue(sent.contains("\"data\":\"tool_failed\""), sent);
    }
  }

  @Test
  void refusesInvalidPointsAndChangedOpenAndClosedTextBeforeCallbacks() throws Exception {
    var fingerprints = WorkerListFixtures.install(site);
    byte[] text = "bank bank1 { width = 41 }\n".getBytes(StandardCharsets.UTF_8);
    Files.write(site.resolve("bank.ae"), text);
    var init = json("{\"rootUri\":\"" + site.toUri() + "\",\"capabilities\":{}}");
    var current = new Delivery.Current(init, List.of());
    var load =
        new Delivery.Load(
            Map.of("fixture.earthworks", fingerprints.get("fixture.earthworks")),
            List.of("fixture.earthworks"),
            java.util.List.of(),
            Optional.of(checkpoint(text)),
            0,
            current);
    var retained = new Delivery.Retained(Optional.of("snap"), false, Optional.of(load));
    var changedCurrent =
        new Delivery.Current(
            init, List.of(json("{\"path\":\"bank.ae\",\"text\":\"changed\",\"version\":2}")));
    var changedLoad =
        new Delivery.Load(
            load.fingerprints(),
            load.uses(),
            java.util.List.of(),
            load.checkpoint(),
            0,
            changedCurrent);
    var changed = new Delivery.Retained(Optional.of("snap"), false, Optional.of(changedLoad));
    var output = new ByteArrayOutputStream();
    var channel = new ChildChannel(new ByteArrayInputStream(new byte[0]), output);
    var tools = new WorkerTools(site, new WorkerLists(site));
    var begin =
        json(
            "{\"id\":1,\"method\":\"ae/tool/begin\",\"params\":{\"component\":\"fixture.earthworks\",\"tool\":\"zeta\",\"target\":{\"path\":\"bank.ae\",\"start\":{\"line\":0,\"character\":0}}}}");
    tools.handle(channel, begin, changed);
    tools.handle(channel, begin, retained);
    tools.handle(
        channel,
        json(
            "{\"id\":2,\"method\":\"ae/tool/remove\",\"params\":{\"session\":\"1\",\"handle\":\"height\",\"index\":1}}"),
        changed);
    tools.handle(
        channel,
        json(
            "{\"id\":3,\"method\":\"ae/tool/remove\",\"params\":{\"session\":\"1\",\"handle\":\"height\",\"index\":0}}"),
        changed);
    tools.handle(
        channel,
        json("{\"id\":4,\"method\":\"ae/tool/commit\",\"params\":{\"session\":\"1\"}}"),
        changed);
    tools.handle(channel, begin, retained);
    Files.writeString(site.resolve("bank.ae"), "changed");
    tools.handle(
        channel,
        json("{\"id\":5,\"method\":\"ae/tool/commit\",\"params\":{\"session\":\"1\"}}"),
        retained);
    Files.write(site.resolve("bank.ae"), text);
    tools.handle(channel, begin, retained);
    String sent = output.toString(StandardCharsets.UTF_8);
    assertTrue(sent.contains("\"message\":\"Invalid params\"},\"id\":2"), sent);
    for (int id : List.of(3, 4, 5)) {
      assertTrue(sent.contains("\"message\":\"Content modified\"},\"id\":" + id), sent);
    }
    assertTrue(sent.contains("\"position\":[41,17,39]"), sent);
    assertTrue(!sent.contains("\"position\":[42,17,39]"), sent);
  }

  @Test
  void listingANewLoadLeavesTheOpenSessionAndItsLazyClassesPinned() throws Exception {
    var first = WorkerListFixtures.install(site);
    byte[] text = "bank bank1 { width = 41 }\n".getBytes(StandardCharsets.UTF_8);
    Files.write(site.resolve("bank.ae"), text);
    var current =
        new Delivery.Current(
            json("{\"rootUri\":\"" + site.toUri() + "\",\"capabilities\":{}}"), List.of());
    var loadA =
        new Delivery.Load(
            Map.of("fixture.earthworks", first.get("fixture.earthworks")),
            List.of("fixture.earthworks"),
            java.util.List.of(),
            Optional.of(checkpoint(text)),
            0,
            current);
    var retainedA = new Delivery.Retained(Optional.of("snap"), false, Optional.of(loadA));
    var output = new ByteArrayOutputStream();
    var channel = new ChildChannel(new ByteArrayInputStream(new byte[0]), output);
    var lists = new WorkerLists(site);
    var tools = new WorkerTools(site, lists);
    tools.handle(
        channel,
        json(
            "{\"id\":1,\"method\":\"ae/tool/begin\",\"params\":{\"component\":\"fixture.earthworks\",\"tool\":\"zeta\",\"target\":{\"path\":\"bank.ae\",\"start\":{\"line\":0,\"character\":0}}}}"),
        retainedA);

    var next = WorkerListFixtures.install(site, WorkerListFixtures.Variant.CHANGED);
    var loadB =
        new Delivery.Load(
            Map.of(
                "fixture.earthworks",
                next.get("fixture.earthworks"),
                "fixture.infrastructure",
                next.get("fixture.infrastructure"),
                "fixture.transport",
                next.get("fixture.transport")),
            List.of("fixture.earthworks", "fixture.transport"),
            java.util.List.of(),
            loadA.checkpoint(),
            1,
            current);
    String listed =
        new String(CanonicalJson.write(lists.entries(loadB, "tools")), StandardCharsets.UTF_8);
    assertTrue(listed.contains("\"name\":\"replacement\""), listed);
    var retainedB = new Delivery.Retained(Optional.of("snap"), false, Optional.of(loadB));
    tools.handle(
        channel,
        json(
            "{\"id\":2,\"method\":\"ae/tool/remove\",\"params\":{\"session\":\"1\",\"handle\":\"height\",\"index\":0}}"),
        retainedB);
    tools.handle(
        channel,
        json("{\"id\":3,\"method\":\"ae/tool/commit\",\"params\":{\"session\":\"1\"}}"),
        retainedB);
    String sent = output.toString(StandardCharsets.UTF_8);
    assertTrue(sent.contains("\"position\":[42,17,39]"), sent);
    assertTrue(sent.contains("width = 42"), sent);
  }

  @Test
  void runsTheStagedHandlerInASeparateWorkerProcess() throws Exception {
    var fingerprints = WorkerListFixtures.install(site);
    byte[] text = "bank bank1 { width = 41 }\n".getBytes(StandardCharsets.UTF_8);
    Files.write(site.resolve("bank.ae"), text);
    var current =
        new Delivery.Current(
            json("{\"rootUri\":\"" + site.toUri() + "\",\"capabilities\":{}}"), List.of());
    var load =
        new Delivery.Load(
            Map.of("fixture.earthworks", fingerprints.get("fixture.earthworks")),
            List.of("fixture.earthworks"),
            java.util.List.of(),
            Optional.of(checkpoint(text)),
            0,
            current);
    var retained = new Delivery.Retained(Optional.of("snap"), false, Optional.of(load));
    var child =
        new ProcessBuilder(
                Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-cp",
                System.getProperty("java.class.path"),
                WorkerToolsChild.class.getName())
            .directory(site.toFile())
            .redirectError(site.resolve("worker-errors").toFile())
            .start();
    Class<?> controls = Class.forName("org.assemblyengine.serve.Controls");
    var retainedControl = controls.getDeclaredMethod("retained", Delivery.Retained.class);
    retainedControl.setAccessible(true);
    Class<?> frames = Class.forName("org.assemblyengine.serve.Frames");
    var control =
        frames.getDeclaredMethod("writeControl", java.io.OutputStream.class, JsonObject.class);
    var message =
        frames.getDeclaredMethod("writeMessage", java.io.OutputStream.class, byte[].class);
    control.setAccessible(true);
    message.setAccessible(true);
    try (var input = child.getOutputStream()) {
      control.invoke(null, input, retainedControl.invoke(null, retained));
      message.invoke(
          null,
          input,
          "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"ae/tool/begin\",\"params\":{\"component\":\"fixture.earthworks\",\"tool\":\"zeta\",\"target\":{\"path\":\"bank.ae\",\"start\":{\"line\":0,\"character\":0}}}}"
              .getBytes(StandardCharsets.UTF_8));
      message.invoke(
          null,
          input,
          "{\"jsonrpc\":\"2.0\",\"method\":\"ae/tool/move\",\"params\":{\"session\":\"1\",\"handle\":\"height\",\"index\":0,\"position\":[370,88,610]}}"
              .getBytes(StandardCharsets.UTF_8));
      message.invoke(
          null,
          input,
          "{\"jsonrpc\":\"2.0\",\"id\":5,\"method\":\"ae/tool/insert\",\"params\":{\"session\":\"1\",\"handle\":\"height\",\"index\":0,\"position\":[500,31,750]}}"
              .getBytes(StandardCharsets.UTF_8));
      message.invoke(
          null,
          input,
          "{\"jsonrpc\":\"2.0\",\"id\":6,\"method\":\"ae/tool/remove\",\"params\":{\"session\":\"1\",\"handle\":\"height\",\"index\":0}}"
              .getBytes(StandardCharsets.UTF_8));
      message.invoke(
          null,
          input,
          "{\"jsonrpc\":\"2.0\",\"method\":\"ae/tool/move\",\"params\":{\"session\":\"1\",\"handle\":\"height\",\"index\":0,\"position\":[370,88,610]}}"
              .getBytes(StandardCharsets.UTF_8));
      message.invoke(
          null,
          input,
          "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"ae/tool/commit\",\"params\":{\"session\":\"1\"}}"
              .getBytes(StandardCharsets.UTF_8));
      var nextLoad =
          new Delivery.Load(
              load.fingerprints(), load.uses(), java.util.List.of(), load.checkpoint(), 1, current);
      control.invoke(
          null,
          input,
          retainedControl.invoke(
              null, new Delivery.Retained(Optional.of("snap"), false, Optional.of(nextLoad))));
      message.invoke(
          null,
          input,
          "{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"ae/tool/scratch\",\"params\":{\"component\":\"fixture.earthworks\",\"tool\":\"zeta\",\"path\":\"bank.ae\",\"kind\":\"bank\",\"name\":\"bank2\"}}"
              .getBytes(StandardCharsets.UTF_8));
      message.invoke(
          null,
          input,
          "{\"jsonrpc\":\"2.0\",\"id\":4,\"method\":\"ae/tool/cancel\",\"params\":{\"session\":\"2\"}}"
              .getBytes(StandardCharsets.UTF_8));
    }
    if (!child.waitFor(20, TimeUnit.SECONDS)) {
      child.destroyForcibly();
      throw new AssertionError("worker process did not exit");
    }
    String output = new String(child.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
    String errors = Files.readString(site.resolve("worker-errors"));
    assertTrue(child.exitValue() == 0, errors);
    assertTrue(output.contains("\"position\":[41,17,39]"), output);
    assertTrue(output.contains("\"position\":[250,17,500]"), output);
    assertTrue(output.contains("\"position\":[500,31,750]"), output);
    assertTrue(output.contains("\"position\":[501,31,750]"), output);
    assertTrue(output.contains("width = 250"), output);
    assertTrue(output.contains("\"session\":\"2\""), output);
    assertTrue(output.contains("\"id\":4,\"jsonrpc\":\"2.0\",\"result\":null"), output);
  }

  /// Captures the actual bank source and restores the disk text used by the worker.
  private JsonObject checkpoint(byte[] text) throws Exception {
    Path bank = site.resolve("bank.ae");
    byte[] disk = Files.readAllBytes(bank);

    Files.writeString(
        site.resolve("site.ae"),
        "site hall { language = 1 uses = [\"fixture.earthworks\"] dimension = \"minecraft:overworld\" bounds = { min = [0, 0, 0] max = [15, 15, 15] } }\n");
    try {
      Files.write(bank, text);

      var channel = new CaptureChannel();
      channel.inputs.add(
          List.of(
              new CompileChannel.Begin(
                  new JsonObject(Map.of("rootUri", new JsonString(site.toUri().toString()))),
                  true,
                  JsonNull.NULL)));

      var runner =
          CompletableFuture.supplyAsync(() -> {
            try {
              return LspServer.compile(channel, EditorInputs.NONE);
            } catch (java.io.IOException failure) {
              throw new java.io.UncheckedIOException(failure);
            }
          });

      try {
        return channel.retained.get(30, TimeUnit.SECONDS);
      } finally {
        channel.inputs.add(List.of());
        runner.get(30, TimeUnit.SECONDS);
      }
    } finally {
      Files.write(bank, disk);
    }
  }

  /// Supplies initialization and retains the checkpoint prepared by a compile.
  private static final class CaptureChannel implements CompileChannel {
    private final LinkedBlockingQueue<List<Input>> inputs = new LinkedBlockingQueue<>();
    private final CompletableFuture<JsonObject> retained = new CompletableFuture<>();

    @Override
    public Optional<Input> take() throws java.io.IOException {
      try {
        return inputs.take().stream().findFirst();
      } catch (InterruptedException interrupted) {
        Thread.currentThread().interrupt();
        throw new java.io.IOException(interrupted);
      }
    }

    @Override
    public void prepareBound(int compile, String snapshot, JsonObject value) {
      retained.complete(value);
    }

    @Override
    public void resourceFailed(int compile, String snapshot, Map<String, Integer> versions) {
      retained.completeExceptionally(new IllegalStateException("checkpoint encoding failed"));
    }

    @Override
    public void send(JsonObject message) {}

    @Override
    public void compileStarted(Started started) {}

    @Override
    public void compileEnded(int run) {}

    @Override
    public void compiled(int compile) {}

    @Override
    public void published(String path, Diagnostics diagnostics) {}

    @Override
    public void bound(int compile, String snapshot, JsonObject value) {}

    @Override
    public void accepted(JsonObject buffer) {}

    @Override
    public void closed(String path) {}

    @Override
    public void context(JsonObject context) {}

    @Override
    public void unblocked() {}

    @Override
    public void resynchronization(Resynchronization state) {}

    @Override
    public void resynchronizationTaken(Resynchronization state) {}
  }

  private static JsonObject json(String source) {
    return (JsonObject)
        ((ReadResult.Accepted) CanonicalJson.readValue(source.getBytes(StandardCharsets.UTF_8)))
            .value();
  }
}
