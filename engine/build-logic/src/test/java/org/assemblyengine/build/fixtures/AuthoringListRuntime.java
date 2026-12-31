package org.assemblyengine.build.fixtures;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.assemblyengine.build.reference.ReferenceJson;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/// Exercises worker lists and idle load changes through the packaged command.
public final class AuthoringListRuntime {
  private static final ObjectMapper JSON = new ObjectMapper();

  private AuthoringListRuntime() {}

  /// Constructs the packaged worker command with an entry point that marks JVM startup.
  public static List<String> workerCommand(Path engine, Path probeClasses) {
    var command = new ArrayList<>(LspRuntimeConformance.cli(engine));
    String patch = "org.assemblyengine.cli=" + probeClasses;
    command.addAll(1, List.of("--add-modules", "ALL-DEFAULT", "--patch-module", patch));
    command.set(
        command.size() - 1, "org.assemblyengine.cli/org.assemblyengine.cli.WorkerDiagnosticsProbe");
    command.add("worker");
    return List.copyOf(command);
  }

  /// Changes a site's captured inputs while the packaged session is live.
  @FunctionalInterface
  public interface Change {
    /// Applies the change after the previous request has finished.
    void apply() throws IOException;
  }

  /// Checks exact multi-component lists from a bound site.
  public static void lists(Path engine, Path site) throws Exception {
    try (var session = new Session(engine, site)) {
      session.start();
      String tools = session.request(3, "ae/tool/list").getLast();
      require(
          tools.equals(
              "{\"id\":3,\"jsonrpc\":\"2.0\",\"result\":{\"tools\":[{\"component\":\"fixture.earthworks\",\"handles\":[],\"kinds\":[\"slope\"],\"name\":\"alpha\",\"picks\":[],\"ranges\":[]},{\"component\":\"fixture.earthworks\",\"handles\":[{\"axes\":[\"x\",\"z\"],\"name\":\"height\",\"snap\":250}],\"kinds\":[\"bank\",\"slope\"],\"name\":\"zeta\",\"picks\":[],\"ranges\":[]},{\"component\":\"fixture.infrastructure\",\"handles\":[],\"kinds\":[\"support\"],\"name\":\"middle\",\"picks\":[],\"ranges\":[]},{\"component\":\"fixture.transport\",\"handles\":[],\"kinds\":[\"rail\"],\"name\":\"track\",\"picks\":[],\"ranges\":[]}]}}"),
          tools);
      String jobs = session.request(4, "ae/job/list").getLast();
      require(
          jobs.equals(
              "{\"id\":4,\"jsonrpc\":\"2.0\",\"result\":{\"jobs\":[{\"component\":\"fixture.earthworks\",\"kinds\":[\"slope\"],\"name\":\"grade\"},{\"component\":\"fixture.infrastructure\",\"kinds\":[\"support\"],\"name\":\"middle\"},{\"component\":\"fixture.transport\",\"kinds\":[\"rail\"],\"name\":\"route\"}]}}"),
          jobs);
      session.finish();
    }
  }

  /// Checks a changed jar refuses the whole authoring load and reports its finding.
  public static void changedJar(Path engine, Path site, Change change) throws Exception {
    try (var session = new Session(engine, site)) {
      session.start();
      change.apply();
      String tools = session.request(3, "ae/tool/list").getLast();
      require(tools.equals("{\"id\":3,\"jsonrpc\":\"2.0\",\"result\":{\"tools\":[]}}"), tools);
      require(
          !java.nio.file.Files.exists(site.resolve("roads-registered")),
          "a sibling part registered");
      String diagnostics = session.finish();
      require(diagnostics.contains("fingerprint_mismatch"), diagnostics);
    }
  }

  /// Checks that a new site-use set filters the already registered load in the same worker.
  public static void changedUses(Path engine, Path site, Change change) throws Exception {
    try (var session = new Session(engine, site)) {
      session.start();
      String firstList = session.request(3, "ae/tool/list").getLast();
      require(firstList.contains("\"name\":\"track\""), firstList);
      require(!firstList.contains("\"name\":\"middle\""), firstList);
      ProcessHandle first = session.workers().getFirst();
      Path marker = site.resolve("roads-registered");
      require(java.nio.file.Files.exists(marker), "whole load was not registered");
      java.nio.file.Files.delete(marker);
      change.apply();
      session.watch("world.ae");
      session.request(4, "ae/elements");
      String nextList = session.request(5, "ae/tool/list").getLast();
      require(nextList.contains("\"name\":\"middle\""), nextList);
      require(!nextList.contains("\"name\":\"track\""), nextList);
      require(session.workers().equals(List.of(first)), "changed uses replaced the worker");
      require(!java.nio.file.Files.exists(marker), "changed uses registered the load again");
      session.finish();
    }
  }

  /// Checks runnable tool and solver target refusals.
  public static void targetRefusals(Path engine, Path site) throws Exception {
    try (var session = new Session(engine, site)) {
      session.start();
      String component = "\"component\":\"fixture.transport\",";
      String target = "\"target\":{\"path\":\"missing.ae\",\"start\":{\"line\":0,\"character\":0}}";
      String tool = component + "\"tool\":\"track\",";
      String scratch = tool + "\"path\":\"missing.ae\",\"kind\":\"missing\",\"name\":\"item\"";
      String solver = component + "\"solver\":\"route\",";
      String begin = session.request(3, "ae/tool/begin", "{" + tool + target + "}").getLast();
      require(begin.contains("\"message\":\"Unknown element\""), begin);
      String newTool = session.request(3, "ae/tool/scratch", "{" + scratch + "}").getLast();
      require(newTool.contains("\"message\":\"Unknown file\""), newTool);
      String job = session.request(3, "ae/job/start", "{" + solver + target + "}").getLast();
      require(job.contains("\"message\":\"Unknown element\""), job);
      String absent =
          session
              .request(4, "ae/tool/begin", "{" + component + "\"tool\":\"missing\"," + target + "}")
              .getLast();
      require(absent.contains("\"message\":\"Unknown tool\""), absent);
      session.finish();
    }
  }

  /// Checks that a failed later binding retains the preceding registered load.
  public static void failedCompile(Path engine, Path site, Change change) throws Exception {
    try (var session = new Session(engine, site)) {
      session.start();
      String before = session.request(3, "ae/tool/list").getLast();
      require(before.contains("\"name\":\"track\""), before);
      change.apply();
      session.watch("bay/invalid.ae");
      String failed = session.request(4, "ae/elements").getLast();
      require(failed.contains("\"stale\":true"), failed);
      String tools = session.request(5, "ae/tool/list").getLast();
      String jobs = session.request(6, "ae/job/list").getLast();
      require(
          tools.equals(
              "{\"id\":5,\"jsonrpc\":\"2.0\",\"result\":{\"tools\":[{\"component\":\"fixture.transport\",\"handles\":[],\"kinds\":[\"rail\"],\"name\":\"track\",\"picks\":[],\"ranges\":[]}]}}"),
          tools);
      require(
          jobs.equals(
              "{\"id\":6,\"jsonrpc\":\"2.0\",\"result\":{\"jobs\":[{\"component\":\"fixture.transport\",\"kinds\":[\"rail\"],\"name\":\"route\"}]}}"),
          jobs);
      session.finish();
    }
  }

  /// Checks a queued packaged start takes priority over invalid tool-list parameters.
  public static void queuedStart(Path engine, Path site) throws Exception {
    Path gate = site.resolve("hold-transport-registration");
    Path waiting = site.resolve("transport-registration-waiting");
    java.nio.file.Files.writeString(gate, "hold");
    try (var session = new Session(engine, site)) {
      session.start();
      String uri = site.resolve("world.ae").toRealPath().toUri().toString();
      String content =
          JSON.writeValueAsString(java.nio.file.Files.readString(site.resolve("world.ae")));
      session.raw(
          "{\"jsonrpc\":\"2.0\",\"method\":\"textDocument/didOpen\",\"params\":{\"textDocument\":{\"uri\":\""
              + uri
              + "\",\"languageId\":\"ae\",\"version\":1,\"text\":"
              + content
              + "}}}");
      String params =
          "{\"component\":\"fixture.transport\",\"solver\":\"route\",\"target\":{\"path\":\"missing.ae\",\"start\":{\"line\":0,\"character\":0}}}";
      session.send(3, "ae/job/start", params);
      for (int attempt = 0; attempt < 1000 && !java.nio.file.Files.exists(waiting); attempt++) {
        Thread.sleep(10);
      }
      require(java.nio.file.Files.exists(waiting), "registration did not reach the barrier");
      session.raw("not json");
      String ready = session.request(5, "ae/tool/list", "{}").getLast();
      require(
          ready.equals(
              "{\"error\":{\"code\":-32801,\"message\":\"Content modified\"},\"id\":5,\"jsonrpc\":\"2.0\"}"),
          ready);
      session.raw(
          "{\"jsonrpc\":\"2.0\",\"method\":\"textDocument/didChange\",\"params\":{\"textDocument\":{\"uri\":\""
              + uri
              + "\",\"version\":2},\"contentChanges\":[{\"text\":"
              + content
              + "}]}}");
      String synchronizedElements = session.request(6, "ae/elements").getLast();
      if (!synchronizedElements.contains("\"stale\":false")) {
        java.nio.file.Files.deleteIfExists(gate);
        String diagnostics;
        try {
          diagnostics = session.finish();
        } catch (Exception failure) {
          throw new AssertionError(
              synchronizedElements + "; diagnostic collection failed", failure);
        }
        throw new AssertionError(synchronizedElements + "; stderr: " + diagnostics);
      }
      String list = session.request(4, "ae/tool/list", "{}").getLast();
      require(
          list.equals(
              "{\"error\":{\"code\":-32803,\"data\":{\"start\":3},\"message\":\"Job running\"},\"id\":4,\"jsonrpc\":\"2.0\"}"),
          list);
      java.nio.file.Files.delete(gate);
      String start = session.until(3).getLast();
      require(start.contains("\"message\":\"Unknown element\""), start);
      session.finish();
    } finally {
      java.nio.file.Files.deleteIfExists(gate);
    }
  }

  /// Checks reader readiness before invalid list parameters without a successful binding.
  public static void unboundReadiness(Path engine, Path site) throws Exception {
    try (var session = new Session(engine, site)) {
      session.start(false);
      String uri = site.resolve("world.ae").toRealPath().toUri().toString();
      String content =
          JSON.writeValueAsString(java.nio.file.Files.readString(site.resolve("world.ae")));
      session.raw(
          "{\"jsonrpc\":\"2.0\",\"method\":\"textDocument/didOpen\",\"params\":{\"textDocument\":{\"uri\":\""
              + uri
              + "\",\"languageId\":\"ae\",\"version\":1,\"text\":"
              + content
              + "}}}");
      session.raw("not json");
      String reply = session.request(3, "ae/job/list", "{}").getLast();
      require(
          reply.equals(
              "{\"error\":{\"code\":-32801,\"message\":\"Content modified\"},\"id\":3,\"jsonrpc\":\"2.0\"}"),
          reply);
      require(
          !java.nio.file.Files.exists(site.resolve("roads-registered")),
          "unknown load registered a part");
      session.finish();
    }
  }

  /// Checks a front refusal while a real worker is held inside registration.
  public static void frontTrace(Path engine, Path site, String trace) throws Exception {
    Path gate = site.resolve("hold-transport-registration");
    Path waiting = site.resolve("transport-registration-waiting");
    java.nio.file.Files.writeString(gate, "hold");
    try (var session = new Session(engine, site)) {
      session.start();
      String uri = site.resolve("world.ae").toRealPath().toUri().toString();
      String content =
          JSON.writeValueAsString(java.nio.file.Files.readString(site.resolve("world.ae")));
      session.raw(
          "{\"jsonrpc\":\"2.0\",\"method\":\"textDocument/didOpen\",\"params\":{\"textDocument\":{\"uri\":\""
              + uri
              + "\",\"languageId\":\"ae\",\"version\":1,\"text\":"
              + content
              + "}}}");
      String start =
          "{\"component\":\"fixture.transport\",\"solver\":\"route\",\"target\":{\"path\":\"missing.ae\",\"start\":{\"line\":0,\"character\":0}}}";
      session.send(3, "ae/job/start", start);
      for (int attempt = 0; attempt < 1000 && !java.nio.file.Files.exists(waiting); attempt++) {
        Thread.sleep(10);
      }
      require(java.nio.file.Files.exists(waiting), "registration did not reach the barrier");
      boolean ready =
          switch (trace) {
            case "ready-invalid-list", "ready-job-invalid-tool-list", "readiness-first" -> true;
            case "job-invalid-tool-list", "job-first" -> false;
            default -> throw new AssertionError("unknown front trace: " + trace);
          };
      if (ready) session.raw("not json");
      String method =
          switch (trace) {
            case "ready-invalid-list" -> "ae/job/list";
            case "ready-job-invalid-tool-list", "job-invalid-tool-list" -> "ae/tool/list";
            case "readiness-first" -> "ae/tool/begin";
            case "job-first" -> "ae/tool/scratch";
            default -> throw new AssertionError("unknown front trace: " + trace);
          };
      String params =
          switch (trace) {
            case "readiness-first" ->
                "{\"component\":\"fixture.transport\",\"target\":{\"path\":\"missing.ae\",\"start\":{\"line\":0,\"character\":0},\"snapshot\":\"other\"}}";
            case "job-first" ->
                "{\"component\":\"fixture.transport\",\"path\":\"missing.ae\",\"kind\":\"missing\",\"name\":\"item\",\"snapshot\":\"other\"}";
            default -> "{}";
          };
      String reply = session.request(4, method, params).getLast();
      String expected =
          ready
              ? "{\"error\":{\"code\":-32801,\"message\":\"Content modified\"},\"id\":4,\"jsonrpc\":\"2.0\"}"
              : "{\"error\":{\"code\":-32803,\"data\":{\"start\":3},\"message\":\"Job running\"},\"id\":4,\"jsonrpc\":\"2.0\"}";
      require(reply.equals(expected), reply);
      require(
          java.nio.file.Files.exists(gate) && java.nio.file.Files.exists(waiting),
          "worker was not held during refusal");
      java.nio.file.Files.delete(gate);
      String result = session.until(3).getLast();
      require(result.contains("\"message\":\"Unknown element\""), result);
      session.finish();
    } finally {
      java.nio.file.Files.deleteIfExists(gate);
    }
  }

  /// Checks lazy launch, unchanged-load reuse and silent idle retirement on a changed mapping.
  public static void idle(Path engine, Path site, Change change) throws Exception {
    try (var session = new Session(engine, site)) {
      session.start();
      require(session.workers().isEmpty(), "worker started before a request");
      require(
          session.request(3, "ae/tool/list").getLast().contains("\"name\":\"track\""),
          "original list absent");
      ProcessHandle first = session.workers().getFirst();
      session.watch();
      session.request(4, "ae/elements");
      require(
          session.request(5, "ae/tool/list").getLast().contains("\"name\":\"track\""),
          "unchanged list absent");
      require(session.workers().equals(List.of(first)), "unchanged load did not reuse its worker");

      change.apply();
      session.watch();
      List<String> bound = session.request(6, "ae/elements");
      require(
          bound.stream().noneMatch(message -> message.contains("ae/worker/stopped")),
          bound.toString());
      try {
        first.onExit().get(10, TimeUnit.SECONDS);
      } catch (TimeoutException failure) {
        throw new AssertionError("changed idle load retained its worker", failure);
      }
      List<String> replies = session.request(7, "ae/tool/list");
      require(replies.getLast().contains("\"name\":\"replacement\""), replies.toString());
      require(
          replies.stream().noneMatch(message -> message.contains("ae/worker/stopped")),
          replies.toString());
      require(!session.workers().getFirst().equals(first), "changed load reused the old process");
      session.finish();
    }
  }

  /// Exercises solved facts, authoring refusals and stale replay through the packaged front.
  public static void solvedEditor(Path engine, Path site) throws Exception {
    Path design = site.resolve("bay/track.ae");
    Files.writeString(design, "transport rail {\n  \n}\n");
    Path files = Files.createDirectories(site.resolve("bay/data/solved"));
    String target = "{\"path\":\"bay/track.ae\",\"start\":{\"line\":0,\"character\":0}}";
    Path rows = FixtureRoots.fromEngine(engine).resolve("jobs/solved-editor/case.txt");
    try (var session = new Session(engine, site)) {
      session.start();
      checkEditableMembers(session, design, target);
      var retained = checkSolvedInputs(session, site, files, target, rows);
      checkStaleReplay(session, site, files, target, retained);
      session.finish();
    }
  }

  /// Solved members are visible as facts but never offered as writable source members.
  private static void checkEditableMembers(Session session, Path design, String target)
      throws Exception {
    String position =
        "{\"textDocument\":{\"uri\":\""
            + design.toRealPath().toUri()
            + "\"},\"position\":{\"line\":1,\"character\":2}}";
    var items =
        JSON.readTree(session.request(3, "textDocument/completion", position).getLast())
            .path("result")
            .path("items");
    var labels = new ArrayList<String>();
    for (var item : items) labels.add(item.path("label").asString());
    require(
        labels.contains("raw") && !labels.contains("answer") && !labels.contains("mesh"),
        items.toString());
    for (String value : List.of("null", "\"example\"")) {
      String params = "{\"target\":" + target + ",\"member\":\"answer\",\"value\":" + value + "}";
      var error =
          JSON.readTree(session.request(4, "ae/workspace/print", params).getLast()).path("error");
      require(
          error.equals(
              JSON.readTree(
                  "{\"code\":-32602,\"message\":\"Unknown member\",\"data\":{\"member\":\"answer\"}}")),
          error.toString());
    }
  }

  private static JsonNode checkSolvedInputs(
      Session session, Path site, Path files, String target, Path rows) throws Exception {
    // This block binds, but its unrelated form finding prevents lowering.
    Files.writeString(
        site.resolve("bay/other.ae"),
        "cells outside { box = { min = [16, 0, 0] max = [16, 0, 0] } block = \"minecraft:stone\" }\n");
    session.watch("bay/other.ae");
    var plain =
        JSON.readTree(
                session
                    .request(5, "ae/workspace/members", target.replace("track.ae", "other.ae"))
                    .getLast())
            .path("result");
    require(plain.has("members") && !plain.has("solved"), plain.toString());

    var snapshotOnly =
        session.request(10, "ae/setContext", "{\"snapshot\":\"bda5\",\"registry\":null}");
    require(JSON.readTree(snapshotOnly.getLast()).has("result"), snapshotOnly.toString());
    JsonNode retained = plain;
    for (String line : Files.readAllLines(rows)) {
      String[] row = line.split("\\|", -1);
      writeSolvedInput(files.resolve("rail.answer"), row[0]);
      writeSolvedInput(files.resolve("rail.mesh"), row[1]);
      bindSolvedInputs(site, files);
      session.watch("bay/track.ae");
      retained =
          JSON.readTree(session.request(6, "ae/workspace/members", target).getLast())
              .path("result");
      var expected = JSON.readTree("{\"answer\":\"" + row[2] + "\",\"mesh\":\"" + row[3] + "\"}");
      require(
          retained.path("stale").asBoolean() && retained.path("solved").equals(expected),
          retained.toString());
      var names = new ArrayList<String>();
      for (var entry : retained.path("members")) names.add(entry.path("name").asString());
      require(
          names.equals(List.of("raw", "area", "replant_from", "areas", "width")), names.toString());
    }

    return retained;
  }

  /// After a later binding failure, the editor must replay the last complete set of facts.
  private static void checkStaleReplay(
      Session session, Path site, Path files, String target, JsonNode retained) throws Exception {
    // With both stores selected, the element's own failed preflight blocks its lowerer.
    Files.writeString(site.resolve("bay/other.ae"), "");
    session.watch("bay/other.ae");
    var context =
        session.request(8, "ae/setContext", "{\"snapshot\":\"bda5\",\"registry\":\"0fd2\"}");
    require(JSON.readTree(context.getLast()).has("result"), context.toString());
    var messages = session.request(9, "ae/workspace/members", target);
    require(
        java.util.stream.Stream.concat(context.stream(), messages.stream())
            .anyMatch(line -> line.contains("\"code\":\"AE3005\"")),
        messages.toString());
    var planned = JSON.readTree(messages.getLast()).path("result");
    require(
        planned.path("compile").asInt() > retained.path("compile").asInt()
            && planned.path("stale").asBoolean()
            && planned.path("solved").equals(retained.path("solved")),
        planned.toString());
    Files.writeString(site.resolve("bay/other.ae"), "cells {\n");
    Files.delete(files.resolve("rail.answer"));
    Files.delete(files.resolve("rail.mesh"));
    session.watch("bay/other.ae");
    var replay =
        JSON.readTree(session.request(7, "ae/workspace/members", target).getLast()).path("result");
    require(replay.equals(planned), replay.toString());
  }

  /// Compares each live verdict with its diagnostic, then replays the binding without its files.
  public static void solvedFinding(Path engine, Path site) throws Exception {
    Path design = site.resolve("bay/track.ae");
    Path files = Files.createDirectories(site.resolve("bay/data/solved"));
    String target = "{\"path\":\"bay/track.ae\",\"start\":{\"line\":0,\"character\":0}}";
    Path rows = FixtureRoots.fromEngine(engine).resolve("serve/members-solved/widths.txt");

    try (var session = new Session(engine, site)) {
      session.start();
      var context =
          session.request(3, "ae/setContext", "{\"snapshot\":\"bda5\",\"registry\":\"0fd2\"}");
      require(JSON.readTree(context.getLast()).has("result"), context.toString());
      writeSolvedInput(files.resolve("rail.mesh"), "mesh", (byte) 1);
      int compile = 0;
      for (String line : Files.readAllLines(rows)) {
        String[] row = line.split("\\|", -1);
        writeSolvedInput(files.resolve("rail.answer"), row[1], (byte) 1, (byte) 2, (byte) 3);
        bindSolvedInputs(site, files);
        Files.writeString(design, "transport rail { width = " + row[0] + " }\n");
        session.watch("bay/track.ae");

        var messages = session.request(4, "ae/workspace/members", target);
        var live = JSON.readTree(messages.getLast()).path("result");
        require(live.path("compile").asInt() > compile, live.toString());
        compile = live.path("compile").asInt();
        checkSolvedFinding(messages, live, row);

        Files.move(files, site.resolve("saved"));
        Files.writeString(design, "transport rail {\n");
        session.watch("bay/track.ae");
        var replay =
            JSON.readTree(session.request(5, "ae/workspace/members", target).getLast())
                .path("result");
        require(
            replay.path("stale").asBoolean()
                && replay.path("compile").equals(live.path("compile"))
                && replay.path("snapshot").equals(live.path("snapshot"))
                && replay.path("solved").equals(live.path("solved")),
            replay.toString());
        Files.move(site.resolve("saved"), files);
      }
      session.finish();
    }
  }

  /// Checks the finding's cause, target and generation independently of the member reply.
  private static void checkSolvedFinding(List<String> messages, JsonNode live, String[] row) {
    var causes = new ArrayList<String>();
    for (String message : messages) {
      var params = JSON.readTree(message).path("params");
      for (var diagnostic : params.path("diagnostics")) {
        if (!diagnostic.path("code").asString().equals("AE3005")) continue;
        var data = diagnostic.path("data");
        require(
            data.path("compile").equals(live.path("compile"))
                && data.path("name").asString().equals("bay.rail"),
            diagnostic.toString());
        causes.add(data.path("cause").asString());
      }
    }

    require(
        causes.equals(row[4].equals("none") ? List.of() : List.of(row[4])), messages.toString());
    var expected = JSON.readTree("{\"answer\":\"" + row[2] + "\",\"mesh\":\"" + row[3] + "\"}");
    require(live.path("solved").equals(expected), "expected " + expected + ", got " + live);
  }

  /// Record exactly the file bytes supplied for each member. The envelope and its binding are
  /// independent: a malformed envelope still has a matching file fingerprint.
  private static void bindSolvedInputs(Path site, Path files) throws IOException {
    var table = JSON.createObjectNode();
    for (String member : List.of("answer", "mesh")) {
      String file = "rail." + member;
      Path path = files.resolve(file);
      if (!Files.exists(path)) continue;
      var row = table.putObject("data/solved/" + file);
      row.putArray("bindings").addArray().add("bay.rail").add(member);
      row.put("file", ReferenceJson.fingerprint(Files.readAllBytes(path)));
    }
    var target = Files.createDirectories(site.resolve(".ae-world/bindings")).resolve("bay.json");
    Files.write(target, JSON.writeValueAsBytes(table));
  }

  /// Writes an independent envelope for the fixture's named member and fixed site constraints.
  private static void writeSolvedInput(Path path, String input, byte... payload)
      throws IOException {
    if (input.equals("missing")) {
      Files.deleteIfExists(path);
      return;
    }
    if (input.equals("raw")) {
      Files.write(path, new byte[] {0});
      return;
    }
    boolean observation = input.equals("mesh-world");
    String world = observation ? ",\"world\":[[\"entity\",[0,-64,0],false]]" : "";
    byte[] context =
        ((observation ? "{\"areas\":null," : "{")
                + "\"bounds\":[[0,0,0],[15,15,15]],\"groups\":[],\"member\":\""
                + (observation ? "mesh" : input)
                + "\",\"protections\":[]"
                + world
                + "}")
            .getBytes(StandardCharsets.UTF_8);
    var envelope = ByteBuffer.allocate(13 + context.length + payload.length);
    envelope
        .put("AEJOBDAT".getBytes(StandardCharsets.US_ASCII))
        .put((byte) 1)
        .putInt(context.length)
        .put(context)
        .put(payload);
    Files.write(path, envelope.array());
  }

  private static void require(boolean condition, String detail) {
    if (!condition) throw new AssertionError(detail);
  }

  /// One packaged front and its ordered framed requests.
  private static final class Session implements AutoCloseable {
    private final Path site;
    private final LspRuntimeProcess process;

    Session(Path engine, Path site) throws IOException {
      this.site = site.toRealPath();
      var command = new ArrayList<>(LspRuntimeConformance.cli(engine));
      command.add("serve");
      process = new LspRuntimeProcess(command, site, LspRuntimeConformance.TIMEOUT);
    }

    void start() throws Exception {
      start(true);
    }

    void start(boolean expectBound) throws Exception {
      process.sendAll(
          List.of(
              WorldTranscript.initialize(
                  "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":{\"rootUri\":\""
                      + site.toUri()
                      + "\"}}",
                  "hall")));
      List<String> initialized = until(1);
      require(JSON.readTree(initialized.getLast()).has("result"), initialized.toString());
      process.sendAll(List.of("{\"jsonrpc\":\"2.0\",\"method\":\"initialized\",\"params\":{}}"));
      List<String> bound = request(2, "ae/elements");
      require(bound.getLast().contains("\"stale\":" + !expectBound), bound.toString());
    }

    List<String> request(int id, String method) throws Exception {
      process.sendAll(
          List.of("{\"jsonrpc\":\"2.0\",\"id\":" + id + ",\"method\":\"" + method + "\"}"));
      return until(id);
    }

    List<String> request(int id, String method, String params) throws Exception {
      send(id, method, params);
      return until(id);
    }

    void send(int id, String method, String params) throws Exception {
      process.sendAll(
          List.of(
              "{\"jsonrpc\":\"2.0\",\"id\":"
                  + id
                  + ",\"method\":\""
                  + method
                  + "\",\"params\":"
                  + params
                  + "}"));
    }

    void raw(String message) throws Exception {
      process.sendAll(List.of(message));
    }

    List<String> until(int id) throws Exception {
      var messages = new ArrayList<String>();
      while (true) {
        String message = process.read().orElseThrow(() -> new IOException("server ended"));
        messages.add(message);
        JsonNode parsed = JSON.readTree(message);
        if (parsed.has("id") && parsed.path("id").asInt() == id) return messages;
      }
    }

    void watch() throws Exception {
      watch("world.lock");
    }

    void watch(String file) throws Exception {
      process.sendAll(
          List.of(
              "{\"jsonrpc\":\"2.0\",\"method\":\"workspace/didChangeWatchedFiles\",\"params\":{\"changes\":[{\"uri\":\""
                  + site.resolve(file).toUri()
                  + "\",\"type\":2}]}}"));
    }

    List<ProcessHandle> workers() {
      return process
          .handle()
          .descendants()
          .filter(ProcessHandle::isAlive)
          .filter(child ->
              child.info().arguments().stream().flatMap(Arrays::stream).anyMatch("worker"::equals))
          .toList();
    }

    String finish() throws Exception {
      request(99, "shutdown");
      process.sendAll(List.of("{\"jsonrpc\":\"2.0\",\"method\":\"exit\"}"));
      process.requireExit(0);
      return process.diagnostics();
    }

    @Override
    public void close() throws IOException {
      process.close();
    }
  }
}
