package org.assemblyengine.build.fixtures;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/// Replays tool cases through the packaged front and an independently loaded authoring part.
public final class ToolRuntimeReplay {
  private static final ObjectMapper JSON = new ObjectMapper();
  private static final String TOOL = "\"component\":\"fixture.earthworks\",\"tool\":\"zeta\",";
  private static final String BEGIN = "{" + TOOL + "\"target\":{\"path\":\"bank.ae\",\"start\":{\"line\":0,\"character\":0}}}";
  private static final String SCRATCH = "{" + TOOL + "\"path\":\"bank.ae\",\"kind\":\"bank\",\"name\":\"bank2\"}";

  private ToolRuntimeReplay() {}

  /// Runs an insertion or movement case against a real front and worker.
  public static void insertion(Path engine, Path site, Path fixture) throws Exception {
    String[] fields = Files.readString(fixture.resolve("case.txt")).trim().split("\\|", -1);
    boolean move = fields.length == 4;
    require(move || fields.length == 6, "bad insertion case " + fixture);
    String axes = move ? "x" : fields[0];
    String snap = move ? fields[0] : fields[1];
    String points = move ? movementPoint(fields[2]) : fields[4];
    Files.writeString(site.resolve("replay-config"), axes + "|" + snap + "|" + points);
    Files.writeString(site.resolve("replay-outcome"), "ok");
    try (var session = new Front(engine, site)) {
      session.start();
      JsonNode opened = session.request("ae/tool/begin", BEGIN);
      require(opened.path("result").path("session").stringValue().equals("1"), opened.toString());
      String supplied = move ? fields[1] + ",7,11" : fields[3];
      int index = move ? 0 : Integer.parseInt(fields[2]);
      String params = pointParams("1", index, supplied);
      JsonNode answer;
      if (move) {
        session.notify("ae/tool/move", params);
        answer = session.untilMethod("ae/tool/preview").path("params");
      } else {
        answer = session.request("ae/tool/insert", params).path("result");
      }
      String expected = move ? fields[3] + ",7,11" : fields[5];
      JsonNode position = answer.path("handles").get(index).path("position");
      require(position.toString().equals("[" + expected + "]"), answer.toString());
      List<String> calls = Files.readAllLines(site.resolve("replay-events"));
      require(calls.equals(List.of("begin", "state", (move ? "move:" : "insert:") + expected)), calls.toString());
      session.finish();
    }
  }

  private static String movementPoint(String range) {
    if (range.equals("-")) return "0,7,11";
    String[] bounds = range.split(":");
    return "0,7,11:" + bounds[0] + ",-100,-100:" + bounds[1] + ",100,100";
  }

  /// Replays each failure trace with a fresh front and verifies callbacks and responses.
  public static void failure(Path engine, Path site, Path fixture) throws Exception {
    Files.writeString(site.resolve("replay-config"), "xyz|1|0,0,0");
    Files.writeString(site.resolve("replay-outcome"), "ok");
    int sessionId = 0;
    int eventCount = 0;
    try (var front = new Front(engine, site)) {
      front.start();
      for (String line : Files.readAllLines(fixture.resolve("case.txt"))) {
        String[] fields = line.split("\\|", -1);
        require(fields.length == 4, line);
        String method = fields[0];
        String outcome = fields[1];
        require(List.of("ok", "throw", "state_throw", "bad_state", "bad_proposal", "bad_member", "bad_syntax", "bad_type").contains(outcome), line);
        boolean queued = fields[2].equals("request");
        require(queued || fields[2].equals("none"), line);
        Files.writeString(site.resolve("replay-outcome"), queued ? "throw_wait" : outcome);
        String params = failureParams(method, sessionId);
        JsonNode response;
        if (queued) {
          require(method.equals("move") && outcome.equals("throw"), line);
          Files.writeString(site.resolve("replay-hold"), "hold");
          front.notify("ae/tool/move", params);
          for (int attempt = 0; attempt < 1000 && !Files.exists(site.resolve("replay-waiting")); attempt++) Thread.sleep(10);
          require(Files.exists(site.resolve("replay-waiting")), "move did not reach barrier");
          int queuedId = front.nextId++;
          front.send(queuedId, "ae/tool/remove", failureParams("remove", sessionId));
          JsonNode barrier = front.request("initialize", "{}");
          require(barrier.path("error").path("message").stringValue().equals("Invalid Request"), barrier.toString());
          Files.delete(site.resolve("replay-hold"));
          response = front.untilId(queuedId);
        } else if (method.equals("move")) {
          front.notify("ae/tool/move", params);
          response = front.untilMethod("ae/tool/preview");
        } else {
          response = front.request("ae/tool/" + method, params);
        }
        String[] expected = fields[3].split(";", -1);
        boolean stopped = false;
        for (String token : expected) {
          if (token.equals("start")) {
            require(method.equals("begin") || method.equals("scratch") || response.path("error").path("message").stringValue().equals("Unknown session"), line);
          } else if (List.of("check:state", "check:proposal", "check:state,proposal").contains(token)) {
            require(!outcome.equals("throw") && !outcome.equals("state_throw"), line);
          } else if (token.startsWith("call:")) {
            List<String> calls = Files.readAllLines(site.resolve("replay-events"));
            for (String call : token.substring(5).split(",", -1)) {
              require(eventCount < calls.size() && calls.get(eventCount).split(":", -1)[0].equals(call), line + ": " + calls);
              eventCount++;
            }
          } else if (token.startsWith("error:") || token.startsWith("queued-error:")) {
            String error = token.substring(token.indexOf(':') + 1);
            String message = error.startsWith("Worker stopped:") ? "Worker stopped" : error;
            require(response.path("error").path("message").stringValue().equals(message), line + ": " + response);
            if (message.equals("Worker stopped")) require(response.path("error").path("code").asInt() == -32803 && response.path("error").path("data").path("reason").stringValue().equals("tool_failure"), response.toString());
          } else if (token.startsWith("stopped:")) {
            JsonNode notification = front.untilMethod("ae/worker/stopped").path("params");
            String ids = token.substring(token.indexOf("sessions=") + 9);
            String expectedIds = ids.equals("-") ? "[]" : "[\"" + ids + "\"]";
            require(notification.path("reason").stringValue().equals("tool_failure") && notification.path("sessions").toString().equals(expectedIds) && notification.path("jobs").isArray() && notification.path("jobs").isEmpty(), notification.toString());
            for (int attempt = 0; attempt < 100 && front.workerAlive(); attempt++) Thread.sleep(10);
            require(!front.workerAlive(), "worker remained alive after stop");
            stopped = true;
          } else if (token.startsWith("result:session=")) {
            sessionId = Integer.parseInt(token.substring("result:session=".length()));
            require(response.path("result").path("session").stringValue().equals(Integer.toString(sessionId)), response.toString());
          } else if (token.equals("result:handles")) {
            require(response.path("result").path("handles").isArray(), response.toString());
          } else if (token.equals("result:edit")) {
            require(response.path("result").path("edit").toString().contains("width = 41"), response.toString());
          } else if (token.equals("preview:1")) {
            require(response.path("params").path("session").stringValue().equals("1") && response.path("params").path("edit").toString().contains("width = 41"), response.toString());
          } else throw new AssertionError("unknown expected event: " + token);
        }
        List<String> calls = Files.exists(site.resolve("replay-events")) ? Files.readAllLines(site.resolve("replay-events")) : List.of();
        require(calls.size() == eventCount, line + ": unexpected callbacks " + calls);
        if (stopped) require(!Files.exists(site.resolve("replay-hold")), line);
      }
      front.finish();
    }
  }

  private static String failureParams(String method, int sessionId) {
    String id = Integer.toString(sessionId);
    return switch (method) {
      case "begin" -> BEGIN;
      case "scratch" -> SCRATCH;
      case "move", "insert" -> pointParams(id, 0, "10,20,30");
      case "remove" -> "{\"session\":\"" + id + "\",\"handle\":\"height\",\"index\":0}";
      case "commit", "cancel" -> "{\"session\":\"" + id + "\"}";
      default -> throw new AssertionError("unknown request " + method);
    };
  }

  /// Replays the ordered refusal trace, observing real responses and callbacks.
  public static void dispatch(Path engine, Path site, Path fixture) throws Exception {
    Files.writeString(site.resolve("replay-config"), "xyz|1|-");
    Files.writeString(site.resolve("replay-outcome"), "ok");
    String original = "bank bank1 { width = 41 }\n";
    String changed = "bank bank1 { width = 42 }\n";
    int sessionId = 0;
    var events = new ArrayList<String>();
    boolean open = false;
    boolean buffer = false;
    try (var front = new Front(engine, site)) {
      front.start();
      for (String line : Files.readAllLines(fixture.resolve("case.txt"))) {
        String[] fields = line.split("\\|", -1);
        String expected = fields[fields.length - 1];
        switch (fields[0]) {
          case "text" -> {
            require(fields.length == 3 && expected.equals("ok"), line);
            switch (fields[1]) {
              case "buffer" -> {
                Files.writeString(site.resolve("block.ae"), "invalid");
                front.notify("workspace/didChangeWatchedFiles", "{\"changes\":[{\"uri\":\"" + site.resolve("block.ae").toUri() + "\",\"type\":1}]}");
                JsonNode blocked = front.request("ae/elements", null);
                require(blocked.path("result").path("stale").asBoolean(), blocked.toString());
                front.notify("textDocument/didOpen", "{\"textDocument\":{\"uri\":\"" + site.resolve("bank.ae").toUri() + "\",\"languageId\":\"ae\",\"version\":1,\"text\":" + JSON.writeValueAsString(changed) + "}}");
                JsonNode accepted = front.request("ae/elements", null);
                require(accepted.path("result").path("stale").asBoolean(), accepted.toString());
                buffer = true;
              }
              case "disk" -> {
                if (buffer) {
                  Files.writeString(site.resolve("block.ae"), "invalid");
                  front.notify("workspace/didChangeWatchedFiles", "{\"changes\":[{\"uri\":\"" + site.resolve("block.ae").toUri() + "\",\"type\":1}]}");
                  JsonNode blocked = front.request("ae/elements", null);
                  require(blocked.path("result").path("stale").asBoolean(), blocked.toString());
                  front.notify("textDocument/didClose", "{\"textDocument\":{\"uri\":\"" + site.resolve("bank.ae").toUri() + "\"}}");
                  JsonNode closed = front.request("ae/elements", null);
                  require(closed.path("result").path("stale").asBoolean(), closed.toString());
                  buffer = false;
                }
                Files.writeString(site.resolve("bank.ae"), original);
              }
              case "missing" -> Files.delete(site.resolve("bank.ae"));
              case "changed" -> Files.writeString(site.resolve("bank.ae"), changed);
              default -> throw new AssertionError(line);
            }
          }
          case "compile" -> {
            require(fields.length == 2 && expected.equals("ok"), line);
            if (Files.deleteIfExists(site.resolve("block.ae"))) {
              front.notify("workspace/didChangeWatchedFiles", "{\"changes\":[{\"uri\":\"" + site.resolve("block.ae").toUri() + "\",\"type\":3}]}");
            }
            front.notify("workspace/didChangeWatchedFiles", "{\"changes\":[{\"uri\":\"" + site.resolve("bank.ae").toUri() + "\",\"type\":2}]}");
            JsonNode compiled = front.request("ae/elements", null);
            require(!compiled.path("result").path("stale").asBoolean(true), compiled.toString());
          }
          case "begin", "scratch" -> {
            require(fields.length == 7, line);
            require(List.of("ready", "not-ready").contains(fields[1]) && List.of("valid", "bad.kind").contains(fields[2]) && List.of("valid", "bad name").contains(fields[3]) && List.of("known", "unknown").contains(fields[4]) && List.of("present", "unknown").contains(fields[5]), line);
            String params = dispatchOpen(fields);
            JsonNode response = fields[1].equals("not-ready") ? notReady(engine, site, "ae/tool/" + fields[0], params)
                : front.request("ae/tool/" + fields[0], params);
            if (expected.startsWith("call:")) {
              sessionId++;
              require(response.path("result").path("session").stringValue().equals(Integer.toString(sessionId)), line + ": " + response);
              events.add(fields[0]);
              events.add("state");
              open = true;
            } else checkError(response, expected, line);
          }
          case "point" -> {
            require(fields.length == 8, line);
            require(List.of("move", "insert", "remove").contains(fields[1]) && List.of("ready", "not-ready").contains(fields[2]) && List.of("valid", "invalid").contains(fields[3]) && List.of("session", "unknown").contains(fields[4]) && List.of("empty", "unknown").contains(fields[5]), line);
            String method = fields[1];
            String id = fields[4].equals("session") ? Integer.toString(sessionId) : "999";
            String handle = fields[5].equals("empty") ? "height" : "unknown";
            String index = fields[6];
            String params = "{\"session\":\"" + id + "\",\"handle\":\"" + handle + "\",\"index\":" + index + (method.equals("remove") ? "" : ",\"position\":[10,20,30]") + "}";
            if (fields[3].equals("invalid")) params = "{}";
            JsonNode response;
            if (fields[2].equals("not-ready")) response = notReady(engine, site, "ae/tool/" + method, params);
            else if (method.equals("move")) {
              front.notify("ae/tool/move", params);
              response = expected.startsWith("call:") ? front.untilMethod("ae/tool/preview") : front.request("ae/tool/remove", "{\"session\":\"" + sessionId + "\",\"handle\":\"unknown\",\"index\":0}");
            } else response = front.request("ae/tool/" + method, params);
            if (expected.startsWith("error:")) checkError(response, expected.split(";", -1)[0], line);
            else if (expected.startsWith("call:")) {
              events.add(method);
              require(method.equals("move") ? response.path("method").stringValue().equals("ae/tool/preview") : response.path("result").path("handles").isArray(), line + ": " + response);
            } else require(expected.startsWith("drop:move"), line);
            if (expected.equals("error:Unknown session;session")) {
              JsonNode unknownLarge = front.request("ae/tool/insert", "{\"session\":\"999\",\"handle\":\"height\",\"index\":2147483648,\"position\":[1,2,3]}");
              checkError(unknownLarge, "error:Unknown session", line);
              JsonNode liveLarge = front.request("ae/tool/insert", "{\"session\":\"" + sessionId + "\",\"handle\":\"height\",\"index\":2147483648,\"position\":[1,2,3]}");
              checkError(liveLarge, "error:Invalid params", line);
            }
            require(expected.endsWith(open ? ";session" : ";no-session"), line);
          }
          case "cancel", "commit" -> {
            require(fields.length == 2, line);
            JsonNode response = front.request("ae/tool/" + fields[0], "{\"session\":\"" + sessionId + "\"}");
            if (expected.startsWith("error:")) checkError(response, expected.split(";", -1)[0], line);
            else { require(expected.equals("call:cancel") && response.path("result").isNull(), line + ": " + response); events.add("cancel"); }
            open = false;
          }
          default -> throw new AssertionError("unknown trace directive " + line);
        }
        List<String> calls = Files.exists(site.resolve("replay-events")) ? Files.readAllLines(site.resolve("replay-events")) : List.of();
        List<String> names = calls.stream().map(call -> call.split(":", -1)[0]).toList();
        require(names.equals(events), line + ": callbacks " + calls);
      }
      front.finish();
    }
  }

  private static JsonNode notReady(Path engine, Path site, String method, String params) throws Exception {
    try (var fresh = new Front(engine, site)) {
      return fresh.request(method, params);
    }
  }

  private static String dispatchOpen(String[] fields) {
    String path = fields[4].equals("known") ? "bank.ae" : "missing.ae";
    if (fields[0].equals("begin")) {
      int line = fields[5].equals("present") ? 0 : 99;
      return "{" + TOOL + "\"target\":{\"path\":\"" + path + "\",\"start\":{\"line\":" + line + ",\"character\":0}}}";
    }
    String kind = fields[2].equals("valid") ? "bank" : fields[2];
    String name = fields[3].equals("valid") ? "bank2" : fields[3];
    return "{" + TOOL + "\"path\":\"" + path + "\",\"kind\":\"" + kind + "\",\"name\":\"" + name + "\"}";
  }

  private static void checkError(JsonNode response, String expected, String line) {
    String message = expected.substring("error:".length());
    if (message.equals("Not ready")) message = "Server not initialized";
    require(response.path("error").path("message").stringValue().equals(message), line + ": " + response);
  }

  private static String pointParams(String id, int index, String position) {
    return "{\"session\":\"" + id + "\",\"handle\":\"height\",\"index\":" + index + ",\"position\":[" + position + "]}";
  }

  private static void require(boolean condition, String detail) {
    if (!condition) throw new AssertionError(detail);
  }

  private static final class Front implements AutoCloseable {
    private final Path site;
    private final LspRuntimeProcess process;
    private int nextId = 2;

    Front(Path engine, Path site) throws IOException {
      this.site = site;
      var command = new ArrayList<>(LspRuntimeConformance.cli(engine));
      command.add("serve");
      process = new LspRuntimeProcess(command, site, LspRuntimeConformance.TIMEOUT);
    }

    void start() throws Exception {
      send(1, "initialize", "{\"rootUri\":\"" + site.toUri() + "\"}");
      untilId(1);
      notify("initialized", "{}");
      JsonNode bound = request("ae/elements", null);
      require(!bound.path("result").path("stale").asBoolean(true), bound.toString());
    }

    void send(int id, String method, String params) throws Exception {
      process.sendAll(List.of("{\"jsonrpc\":\"2.0\",\"id\":" + id + ",\"method\":\"" + method + "\"" + (params == null ? "" : ",\"params\":" + params) + "}"));
    }

    void notify(String method, String params) throws Exception {
      process.sendAll(List.of("{\"jsonrpc\":\"2.0\",\"method\":\"" + method + "\",\"params\":" + params + "}"));
    }

    JsonNode request(String method, String params) throws Exception {
      int id = nextId++;
      send(id, method, params);
      return untilId(id);
    }

    JsonNode read() throws Exception {
      return JSON.readTree(process.read().orElseThrow(() -> new IOException("server ended")));
    }

    boolean workerAlive() {
      return process.handle().descendants().filter(ProcessHandle::isAlive)
          .anyMatch(child -> child.info().arguments().stream().flatMap(java.util.Arrays::stream).anyMatch("worker"::equals));
    }

    JsonNode untilId(int id) throws Exception {
      while (true) {
        JsonNode message = read();
        if (message.has("id") && message.path("id").asInt() == id) return message;
      }
    }

    JsonNode untilMethod(String method) throws Exception {
      while (true) {
        JsonNode message = read();
        if (message.path("method").stringValue().equals(method)) return message;
      }
    }

    void finish() throws Exception {
      request("shutdown", null);
      notify("exit", "{}");
      process.requireExit(0);
    }

    @Override public void close() throws IOException { process.close(); }
  }
}
