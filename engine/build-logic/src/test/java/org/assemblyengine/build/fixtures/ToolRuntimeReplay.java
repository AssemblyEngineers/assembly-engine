package org.assemblyengine.build.fixtures;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/// Replays tool cases through the packaged front and an independently loaded authoring part.
public final class ToolRuntimeReplay {
  private static final ObjectMapper JSON = new ObjectMapper();
  private static final String TOOL = "\"component\":\"fixture.earthworks\",\"tool\":\"zeta\",";
  private static final String BEGIN =
      "{" + TOOL + "\"target\":{\"path\":\"bay/bank.ae\",\"start\":{\"line\":0,\"character\":0}}}";
  private static final String SCRATCH =
      "{" + TOOL + "\"path\":\"bay/bank.ae\",\"kind\":\"bank\",\"name\":\"bank2\"}";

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
      require(
          calls.equals(List.of("begin", "state", (move ? "move:" : "insert:") + expected)),
          calls.toString());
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
    try (var front = new Front(engine, site)) {
      front.start();
      var replay = new FailureReplay(front, site);
      for (String line : Files.readAllLines(fixture.resolve("case.txt"))) {
        replay.run(FailureStep.parse(line));
      }
      front.finish();
    }
  }

  private record FailureStep(
      String method, String outcome, boolean queued, String expected, String line) {
    static FailureStep parse(String line) {
      String[] fields = line.split("\\|", -1);
      require(fields.length == 4, line);
      String outcome = fields[1];
      require(
          List.of(
                  "ok",
                  "throw",
                  "state_throw",
                  "bad_state",
                  "bad_proposal",
                  "bad_member",
                  "bad_syntax",
                  "bad_type")
              .contains(outcome),
          line);
      boolean queued = fields[2].equals("request");
      require(queued || fields[2].equals("none"), line);
      return new FailureStep(fields[0], outcome, queued, fields[3], line);
    }

    boolean opening() {
      return method.equals("begin") || method.equals("scratch");
    }

    boolean reachesValidation() {
      return !outcome.equals("throw") && !outcome.equals("state_throw");
    }
  }

  private enum FailureEvent {
    START,
    VALIDATION,
    CALLBACKS,
    ERROR,
    STOPPED,
    SESSION,
    HANDLES,
    EDIT,
    PREVIEW
  }

  private record FailureExpectation(FailureEvent event, String value, String token) {
    static FailureExpectation parse(String token) {
      return switch (token) {
        case "start" -> new FailureExpectation(FailureEvent.START, "", token);
        case "check:state", "check:proposal", "check:state,proposal" ->
            new FailureExpectation(FailureEvent.VALIDATION, "", token);
        case "result:handles" -> new FailureExpectation(FailureEvent.HANDLES, "", token);
        case "result:edit" -> new FailureExpectation(FailureEvent.EDIT, "", token);
        case "preview:1" -> new FailureExpectation(FailureEvent.PREVIEW, "1", token);
        default -> parseValued(token);
      };
    }

    private static FailureExpectation parseValued(String token) {
      int colon = token.indexOf(':');
      if (colon < 0) {
        throw new AssertionError("unknown expected event: " + token);
      }
      String value = token.substring(colon + 1);
      return switch (token.substring(0, colon)) {
        case "call" -> new FailureExpectation(FailureEvent.CALLBACKS, value, token);
        case "error", "queued-error" -> new FailureExpectation(FailureEvent.ERROR, value, token);
        case "stopped" -> new FailureExpectation(FailureEvent.STOPPED, value, token);
        case "result" -> {
          require(value.startsWith("session="), "unknown expected event: " + token);
          yield new FailureExpectation(
              FailureEvent.SESSION, value.substring("session=".length()), token);
        }
        default -> throw new AssertionError("unknown expected event: " + token);
      };
    }
  }

  /// Holds the front's issued session ID and the callback cursor across worker restarts.
  private static final class FailureReplay {
    private final Front front;
    private final Path site;
    private final WorkerLifetime worker;
    private int sessionId;
    private int eventCount;

    FailureReplay(Front front, Path site) {
      this.front = front;
      this.site = site;
      worker = new WorkerLifetime(front.process.handle());
    }

    void run(FailureStep step) throws Exception {
      worker.observe();
      Files.writeString(
          site.resolve("replay-outcome"), step.queued() ? "throw_wait" : step.outcome());
      JsonNode response = send(step);
      boolean stopped = false;
      for (String token : step.expected().split(";", -1)) {
        var expected = FailureExpectation.parse(token);
        verify(step, expected, response);
        stopped |= expected.event() == FailureEvent.STOPPED;
      }
      List<String> calls = callbacks(site);
      require(
          calls.size() == eventCount,
          step.line() + ": expected " + eventCount + " callbacks, got " + calls);
      if (stopped) {
        require(
            !Files.exists(site.resolve("replay-hold")),
            step.line() + ": move barrier was not released");
      }
    }

    private JsonNode send(FailureStep step) throws Exception {
      String params = failureParams(step.method(), sessionId);
      if (step.queued()) {
        require(step.method().equals("move") && step.outcome().equals("throw"), step.line());
        return failQueuedMove(params);
      }
      if (step.method().equals("move")) {
        front.notify("ae/tool/move", params);
        return front.untilMethod("ae/tool/preview");
      }
      return front.request("ae/tool/" + step.method(), params);
    }

    private JsonNode failQueuedMove(String params) throws Exception {
      Path hold = site.resolve("replay-hold");
      Path waiting = site.resolve("replay-waiting");
      Files.writeString(hold, "hold");
      front.notify("ae/tool/move", params);
      for (int attempt = 0; attempt < 1000 && !Files.exists(waiting); attempt++) {
        Thread.sleep(10);
      }
      require(Files.exists(waiting), "move did not reach barrier");
      worker.observeHeldMove();
      int queuedId = front.sendRequest("ae/tool/remove", failureParams("remove", sessionId));
      // The duplicate initialize is handled by the front after it has taken the queued remove.
      JsonNode barrier = front.request("initialize", "{}");
      requireErrorMessage(barrier, "Invalid Request", "queued move barrier");
      Files.delete(hold);
      return front.untilId(queuedId);
    }

    private void verify(FailureStep step, FailureExpectation expected, JsonNode response)
        throws Exception {
      String detail = step.line() + ": expected " + expected.token() + ", got " + response;
      JsonNode result = response.path("result");
      switch (expected.event()) {
        case START ->
            require(step.opening() || "Unknown session".equals(errorMessage(response)), detail);
        case VALIDATION -> require(step.reachesValidation(), detail);
        case CALLBACKS -> verifyCallbacks(expected.value(), step.line());
        case ERROR -> verifyFailureError(response, expected.value(), step.line());
        case STOPPED -> verifyStopped(expected, step.line());
        case SESSION -> {
          sessionId = Integer.parseInt(expected.value());
          require(Integer.toString(sessionId).equals(result.path("session").stringValue()), detail);
        }
        case HANDLES -> require(result.path("handles").isArray(), detail);
        case EDIT -> require(result.path("edit").toString().contains("width = 41"), detail);
        case PREVIEW -> {
          JsonNode preview = response.path("params");
          require(
              expected.value().equals(preview.path("session").stringValue())
                  && preview.path("edit").toString().contains("width = 41"),
              detail);
        }
      }
    }

    private void verifyCallbacks(String expected, String line) throws IOException {
      List<String> calls = Files.readAllLines(site.resolve("replay-events"));
      for (String call : expected.split(",", -1)) {
        require(
            eventCount < calls.size() && callbackName(calls.get(eventCount)).equals(call),
            line + ": expected callback " + (eventCount + 1) + " to be " + call + ", got " + calls);
        eventCount++;
      }
    }

    private void verifyStopped(FailureExpectation expected, String line) throws Exception {
      JsonNode notification = front.untilMethod("ae/worker/stopped").path("params");
      String[] stopped = expected.value().split(":sessions=", -1);
      require(stopped.length == 2, line + ": invalid worker stop expectation " + expected.token());
      String ids = stopped[1];
      String expectedIds = ids.equals("-") ? "[]" : "[\"" + ids + "\"]";
      require(
          stopped[0].equals(notification.path("reason").stringValue())
              && notification.path("sessions").toString().equals(expectedIds)
              && notification.path("jobs").isArray()
              && notification.path("jobs").isEmpty(),
          line + ": expected " + expected.token() + " and no jobs, got " + notification);
      worker.requireStopped(line);
    }
  }

  private static void verifyFailureError(JsonNode response, String expected, String line) {
    String[] error = expected.split(":", 2);
    if (!error[0].equals("Worker stopped")) {
      requireErrorMessage(response, expected, line);
      return;
    }
    String reason = error.length == 2 ? error[1] : "tool_failure";
    requireErrorMessage(response, error[0], line);
    JsonNode details = response.path("error");
    require(
        details.path("code").asInt() == -32803
            && reason.equals(details.path("data").path("reason").stringValue()),
        line + ": expected Worker stopped (-32803, " + reason + "), got " + response);
  }

  private static String failureParams(String method, int sessionId) {
    String id = Integer.toString(sessionId);
    return switch (method) {
      case "begin" -> BEGIN;
      case "scratch" -> SCRATCH;
      case "move", "insert" -> pointParams(id, 0, "10,20,30");
      case "remove" -> pointParams(id, "height", "0", Optional.empty());
      case "commit", "cancel" -> "{\"session\":\"" + id + "\"}";
      default -> throw new AssertionError("unknown request " + method);
    };
  }

  /// Replays the ordered refusal trace, observing real responses and callbacks.
  public static void dispatch(Path engine, Path site, Path fixture) throws Exception {
    Files.writeString(site.resolve("replay-config"), "xyz|1|-");
    Files.writeString(site.resolve("replay-outcome"), "ok");
    try (var front = new Front(engine, site)) {
      front.start();
      var replay = new DispatchReplay(engine, site, front);
      for (String line : Files.readAllLines(fixture.resolve("case.txt"))) {
        replay.run(line);
      }
      front.finish();
    }
  }

  /// The invalid file holds compilation stale while the trace changes document ownership.
  private static final class DispatchReplay {
    private static final String ORIGINAL = "bank bank1 { width = 41 }\n";
    private static final String CHANGED = "bank bank1 { width = 42 }\n";
    private final Path engine;
    private final Path site;
    private final Path bank;
    private final Path blocker;
    private final Front front;
    private final List<String> events = new ArrayList<>();
    private int sessionId;
    private boolean open;
    private boolean buffer;

    DispatchReplay(Path engine, Path site, Front front) {
      this.engine = engine;
      this.site = site;
      this.front = front;
      bank = front.site.resolve("bay/bank.ae");
      blocker = front.site.resolve("bay/block.ae");
    }

    void run(String line) throws Exception {
      String[] fields = line.split("\\|", -1);
      String expected = fields[fields.length - 1];
      switch (fields[0]) {
        case "text" -> {
          require(fields.length == 3 && expected.equals("ok"), line);
          changeText(fields[1], line);
        }
        case "compile" -> {
          require(fields.length == 2 && expected.equals("ok"), line);
          compile(line);
        }
        case "begin", "scratch" -> open(DispatchRequest.open(fields, line), expected, line);
        case "point" -> point(DispatchRequest.point(fields, sessionId, line), expected, line);
        case "cancel", "commit" -> {
          require(fields.length == 2, line);
          end(fields[0], expected, line);
        }
        default -> throw new AssertionError("unknown trace directive " + line);
      }
      List<String> calls = callbacks(site);
      List<String> names = calls.stream().map(ToolRuntimeReplay::callbackName).toList();
      require(names.equals(events), line + ": expected callbacks " + events + ", got " + calls);
    }

    private void changeText(String source, String line) throws Exception {
      switch (source) {
        case "buffer" -> {
          blockCompilation(line);
          front.notify(
              "textDocument/didOpen",
              "{\"textDocument\":{\"uri\":\""
                  + bank.toUri()
                  + "\",\"languageId\":\"ae\",\"version\":1,\"text\":"
                  + JSON.writeValueAsString(CHANGED)
                  + "}}");
          requireStale(true, line);
          buffer = true;
        }
        case "disk" -> {
          if (buffer) {
            blockCompilation(line);
            front.notify(
                "textDocument/didClose", "{\"textDocument\":{\"uri\":\"" + bank.toUri() + "\"}}");
            requireStale(true, line);
            buffer = false;
          }
          Files.writeString(bank, ORIGINAL);
        }
        case "missing" -> Files.delete(bank);
        case "changed" -> Files.writeString(bank, CHANGED);
        default -> throw new AssertionError(line);
      }
    }

    private void blockCompilation(String line) throws Exception {
      Files.writeString(blocker, "invalid");
      notifyFileChange(blocker, 1);
      requireStale(true, line);
    }

    private void compile(String line) throws Exception {
      if (Files.deleteIfExists(blocker)) {
        notifyFileChange(blocker, 3);
      }
      notifyFileChange(bank, 2);
      requireStale(false, line);
    }

    private void notifyFileChange(Path path, int type) throws Exception {
      front.notify(
          "workspace/didChangeWatchedFiles",
          "{\"changes\":[{\"uri\":\"" + path.toUri() + "\",\"type\":" + type + "}]}");
    }

    private void requireStale(boolean stale, String line) throws Exception {
      JsonNode elements = front.request("ae/elements", null);
      require(
          elements.path("result").path("stale").asBoolean(!stale) == stale,
          line + ": expected ae/elements stale=" + stale + ", got " + elements);
    }

    private void open(DispatchRequest request, String expected, String line) throws Exception {
      JsonNode response = send(request, expected);
      if (!expected.startsWith("call:")) {
        checkError(response, expected, line);
        return;
      }
      sessionId++;
      require(
          Integer.toString(sessionId).equals(response.path("result").path("session").stringValue()),
          line + ": expected session " + sessionId + ", got " + response);
      events.add(request.method());
      events.add("state");
      open = true;
    }

    private void point(DispatchRequest request, String expected, String line) throws Exception {
      JsonNode response = send(request, expected);
      if (expected.startsWith("error:")) {
        checkError(response, firstExpectation(expected), line);
      } else if (expected.startsWith("call:")) {
        events.add(request.method());
        boolean accepted =
            request.method().equals("move")
                ? "ae/tool/preview".equals(response.path("method").stringValue())
                : response.path("result").path("handles").isArray();
        require(accepted, line + ": expected " + expected + ", got " + response);
      } else {
        require(expected.startsWith("drop:move"), line);
      }
      if (expected.equals("error:Unknown session;session")) {
        verifyIndexRefusalOrder(line);
      }
      String retained = open ? ";session" : ";no-session";
      require(
          expected.endsWith(retained), line + ": observed session state " + retained.substring(1));
    }

    /// The same bad index takes a different path depending on whether the requested session exists.
    private void verifyIndexRefusalOrder(String line) throws Exception {
      String oversized = "2147483648";
      var position = Optional.of("1,2,3");
      JsonNode unknown =
          front.request("ae/tool/insert", pointParams("999", "height", oversized, position));
      requireErrorMessage(
          unknown, "Unknown session", line + ": oversized index on unknown session");
      JsonNode live =
          front.request(
              "ae/tool/insert",
              pointParams(Integer.toString(sessionId), "height", oversized, position));
      requireErrorMessage(live, "Invalid params", line + ": oversized index on live session");
    }

    private void end(String method, String expected, String line) throws Exception {
      JsonNode response = front.request("ae/tool/" + method, "{\"session\":\"" + sessionId + "\"}");
      if (expected.startsWith("error:")) {
        checkError(response, firstExpectation(expected), line);
      } else {
        require(
            expected.equals("call:cancel") && response.path("result").isNull(),
            line + ": expected cancel with a null result, got " + response);
        events.add("cancel");
      }
      open = false;
    }

    private JsonNode send(DispatchRequest request, String expected) throws Exception {
      String method = "ae/tool/" + request.method();
      if (!request.ready()) {
        try (var fresh = new Front(engine, site)) {
          return fresh.request(method, request.params());
        }
      }
      if (request.method().equals("move")) {
        front.notify(method, request.params());
        if (expected.startsWith("call:")) {
          return front.untilMethod("ae/tool/preview");
        }
        // A following worker request supplies a reply boundary for a dropped notification.
        return front.request(
            "ae/tool/remove",
            pointParams(Integer.toString(sessionId), "unknown", "0", Optional.empty()));
      }
      return front.request(method, request.params());
    }
  }

  private record DispatchRequest(String method, boolean ready, String params) {
    static DispatchRequest open(String[] fields, String line) {
      require(fields.length == 7, line);
      require(
          List.of("ready", "not-ready").contains(fields[1])
              && List.of("valid", "bad.kind").contains(fields[2])
              && List.of("valid", "bad name").contains(fields[3])
              && List.of("known", "unknown").contains(fields[4])
              && List.of("present", "unknown").contains(fields[5]),
          line);
      String method = fields[0];
      boolean ready = fields[1].equals("ready");
      String path = fields[4].equals("known") ? "bay/bank.ae" : "bay/missing.ae";
      if (method.equals("begin")) {
        int targetLine = fields[5].equals("present") ? 0 : 99;
        return new DispatchRequest(
            method,
            ready,
            "{"
                + TOOL
                + "\"target\":{\"path\":\""
                + path
                + "\",\"start\":{\"line\":"
                + targetLine
                + ",\"character\":0}}}");
      }
      String kind = fields[2].equals("valid") ? "bank" : fields[2];
      String name = fields[3].equals("valid") ? "bank2" : fields[3];
      return new DispatchRequest(
          method,
          ready,
          "{"
              + TOOL
              + "\"path\":\""
              + path
              + "\",\"kind\":\""
              + kind
              + "\",\"name\":\""
              + name
              + "\"}");
    }

    static DispatchRequest point(String[] fields, int sessionId, String line) {
      require(fields.length == 8, line);
      require(
          List.of("move", "insert", "remove").contains(fields[1])
              && List.of("ready", "not-ready").contains(fields[2])
              && List.of("valid", "invalid").contains(fields[3])
              && List.of("session", "unknown").contains(fields[4])
              && List.of("empty", "unknown").contains(fields[5]),
          line);
      String method = fields[1];
      boolean ready = fields[2].equals("ready");
      if (fields[3].equals("invalid")) {
        return new DispatchRequest(method, ready, "{}");
      }
      String id = fields[4].equals("session") ? Integer.toString(sessionId) : "999";
      String handle = fields[5].equals("empty") ? "height" : "unknown";
      Optional<String> position =
          method.equals("remove") ? Optional.empty() : Optional.of("10,20,30");
      return new DispatchRequest(method, ready, pointParams(id, handle, fields[6], position));
    }
  }

  private static String firstExpectation(String expected) {
    return expected.split(";", -1)[0];
  }

  private static List<String> callbacks(Path site) throws IOException {
    Path events = site.resolve("replay-events");
    return Files.exists(events) ? Files.readAllLines(events) : List.of();
  }

  private static String callbackName(String call) {
    return call.split(":", -1)[0];
  }

  private static void checkError(JsonNode response, String expected, String line) {
    String message = expected.substring("error:".length());
    if (message.equals("Not ready")) message = "Server not initialized";
    requireErrorMessage(response, message, line);
  }

  private static void requireErrorMessage(JsonNode response, String expected, String context) {
    require(
        expected.equals(errorMessage(response)),
        context + ": expected error " + expected + ", got " + response);
  }

  private static String errorMessage(JsonNode response) {
    return response.path("error").path("message").stringValue();
  }

  private static String pointParams(String id, int index, String position) {
    return pointParams(id, "height", Integer.toString(index), Optional.of(position));
  }

  private static String pointParams(
      String id, String handle, String index, Optional<String> position) {
    String coordinates = position.map(value -> ",\"position\":[" + value + "]").orElse("");
    return "{\"session\":\""
        + id
        + "\",\"handle\":\""
        + handle
        + "\",\"index\":"
        + index
        + coordinates
        + "}";
  }

  private static void require(boolean condition, String detail) {
    if (!condition) throw new AssertionError(detail);
  }

  /// Pins a worker once seen, so losing it from the front's descendant list cannot count as exit.
  private static final class WorkerLifetime {
    private static final String WORKER_MAIN =
        "org.assemblyengine.cli/org.assemblyengine.cli.ServeChild";
    private final ProcessHandle front;
    private Optional<ProcessHandle> observed = Optional.empty();

    WorkerLifetime(ProcessHandle front) {
      this.front = front;
    }

    void observe() {
      if (observed.isEmpty()) {
        observed = runningWorkers().stream().findFirst();
      }
    }

    void observeHeldMove() {
      observe();
      require(
          observed.filter(ProcessHandle::isAlive).isPresent(),
          "no live worker at the held move barrier");
    }

    void requireStopped(String line) throws InterruptedException {
      // A request can start and stop its first worker before any observation point.
      observe();
      if (observed.isPresent()) {
        ProcessHandle worker = observed.orElseThrow();
        for (int attempt = 0; attempt < 100 && worker.isAlive(); attempt++) {
          Thread.sleep(10);
        }
        require(
            !worker.isAlive(), line + ": worker " + worker.pid() + " remained alive after stop");
      }
      List<Long> running = runningWorkers().stream().map(ProcessHandle::pid).sorted().toList();
      require(running.isEmpty(), line + ": workers remained alive after stop " + running);
      observed = Optional.empty();
    }

    private List<ProcessHandle> runningWorkers() {
      try (var descendants = front.descendants()) {
        return descendants
            .filter(ProcessHandle::isAlive)
            .filter(
                child -> child.info().arguments().filter(WorkerLifetime::workerCommand).isPresent())
            .toList();
      }
    }

    private static boolean workerCommand(String[] arguments) {
      int count = arguments.length;
      return count >= 2
          && arguments[count - 2].equals(WORKER_MAIN)
          && arguments[count - 1].equals("worker");
    }
  }

  private static final class Front implements AutoCloseable {
    private final Path site;
    private final LspRuntimeProcess process;
    private int nextId = 2;

    Front(Path engine, Path site) throws IOException {
      this.site = site.toRealPath();
      process = LspRuntimeProcess.serve(engine, site);
    }

    void start() throws Exception {
      send(
          1,
          "initialize",
          "{\"rootUri\":\""
              + site.toUri()
              + "\",\"initializationOptions\":{\"ae\":{\"worldFormat\":2,\"world\":\"hall\",\"assembly\":\"bay\"}}}");
      untilId(1);
      notify("initialized", "{}");
      JsonNode bound = request("ae/elements", null);
      require(!bound.path("result").path("stale").asBoolean(true), bound.toString());
    }

    void send(int id, String method, String params) throws Exception {
      process.sendAll(
          List.of(
              "{\"jsonrpc\":\"2.0\",\"id\":"
                  + id
                  + ",\"method\":\""
                  + method
                  + "\""
                  + (params == null ? "" : ",\"params\":" + params)
                  + "}"));
    }

    void notify(String method, String params) throws Exception {
      process.sendAll(
          List.of("{\"jsonrpc\":\"2.0\",\"method\":\"" + method + "\",\"params\":" + params + "}"));
    }

    JsonNode request(String method, String params) throws Exception {
      return untilId(sendRequest(method, params));
    }

    int sendRequest(String method, String params) throws Exception {
      int id = nextId++;
      send(id, method, params);
      return id;
    }

    JsonNode read() throws Exception {
      return JSON.readTree(process.read().orElseThrow(() -> new IOException("server ended")));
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

    @Override
    public void close() throws IOException {
      process.close();
    }
  }
}
