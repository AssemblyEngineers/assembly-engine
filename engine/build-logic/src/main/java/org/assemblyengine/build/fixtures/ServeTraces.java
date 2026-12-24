package org.assemblyengine.build.fixtures;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import org.assemblyengine.build.findings.Finding;
import org.assemblyengine.build.reference.ReferenceJson;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

/// A model of the reader, the destinations and their queues of `ae serve`, which replays a trace of
/// the `ae serve` fixtures: what the client sends, what the compile process and the worker take and
/// send, and what the client reads. After each event a trace may state part of the model's state,
/// and the model holds it to the contract's rules for routing, coalescing, the bounds of the
/// queues, cancels, `shutdown` and `exit`, the restarts of the compile process and the worker, the
/// state the front process keeps across a restart, and the life of tool sessions and jobs.
final class ServeTraces {
  private static final ObjectMapper JSON = new ObjectMapper();
  private static final int SHOWN_DIGITS = 12;
  private static final Set<String> CARRIED =
      Set.of(
          "textDocument/didOpen",
          "textDocument/didChange",
          "textDocument/didClose",
          "textDocument/didSave",
          "workspace/didChangeWatchedFiles");

  // A message in a queue: its label, its bytes, the request id when it is a request, and the key
  // it coalesces by when it has one.
  private record Entry(
      String label,
      long bytes,
      Optional<String> id,
      Optional<String> key,
      String method,
      Map<String, String> params) {
    boolean isTool() {
      return method.startsWith("ae/tool/");
    }

    boolean goesToWorker() {
      return isTool() || method.startsWith("ae/job/");
    }

    boolean isResynchronization() {
      return method.equals("resynchronize") || method.equals("overflow-resynchronize");
    }

    boolean carriedAfterCompileStop() {
      return id.isEmpty() && (CARRIED.contains(method) || isResynchronization());
    }
  }

  private enum WorkerReadiness {
    READY,
    PENDING_CONTROL,
    AWAITING_FULL_TEXT
  }

  private enum CompileStop {
    OVERFLOW("overflow"),
    TIME_LIMIT("time_limit"),
    EXITED("exited");

    private final String reason;

    CompileStop(String reason) {
      this.reason = reason;
    }
  }

  private final String path;
  private final long bound;
  // The requests of the compile queue that need a compile of the current inputs, the others being
  // answered from a tolerant parse, and those of the worker queue that name a target, all as the
  // contract lists them.
  private final Set<String> needsCompile = new TreeSet<>();
  private final Set<String> targeted = new TreeSet<>();
  private final List<Finding> findings;
  private final Set<String> facts = new TreeSet<>();
  private final List<Entry> compileQueue = new ArrayList<>();
  private final List<Entry> workerQueue = new ArrayList<>();
  private final List<Entry> clientQueue = new ArrayList<>();
  private final Map<String, Entry> compileTaken = new LinkedHashMap<>();
  private final Map<String, Entry> workerTaken = new LinkedHashMap<>();
  private final Set<String> stopped = new TreeSet<>(ReferenceJson::compareCodePoints);
  private final Set<String> sessions = new TreeSet<>(ReferenceJson::compareCodePoints);
  private final Map<String, String> jobs = new TreeMap<>(ReferenceJson::compareCodePoints);
  // The ids of the job starts put into the worker queue and not yet answered, first to last.
  private final Set<String> pendingStarts = new LinkedHashSet<>();
  private final Set<String> takenBehindStart = new TreeSet<>();
  private final Set<String> directories = new TreeSet<>(ReferenceJson::compareCodePoints);
  private final Set<String> files = new TreeSet<>(ReferenceJson::compareCodePoints);
  private final Set<String> published = new TreeSet<>(ReferenceJson::compareCodePoints);
  private final Set<String> thisCompile = new TreeSet<>(ReferenceJson::compareCodePoints);
  private final Set<String> openBuffers = new TreeSet<>(ReferenceJson::compareCodePoints);
  private final Set<String> waitingBuffers = new TreeSet<>(ReferenceJson::compareCodePoints);
  private Set<String> seedOpen = Set.of();
  private Set<String> seedWaiting = Set.of();
  private int sessionCount;
  private int compileProcesses = 1;
  private boolean compileRunning = true;
  private boolean firstAfterRestart;
  private int workerProcesses;
  private boolean workerRunning;
  private boolean initialized = true;
  private boolean shutdown;
  private Optional<Integer> exit = Optional.empty();
  private String current = "-";
  private String compiling = "-";
  private String blocked = "-";
  private boolean scheduled;
  private boolean stalled;
  private int compileNumber;
  private int retained;
  private long limit = 120;
  private String serve = "1";
  private int line;

  private ServeTraces(String path, long bound, Set<String> needingCompile, List<Finding> findings) {
    this.path = path;
    this.bound = bound;
    for (String method : needingCompile) {
      (method.startsWith("ae/tool/") || method.startsWith("ae/job/") ? targeted : needsCompile)
          .add(method);
    }
    this.findings = findings;
  }

  /// Replays a trace with the contract's bound of a queue and its list of the requests that need a
  /// compile, and returns the situations it shows.
  static Set<String> check(
      String path,
      List<String> lines,
      long bound,
      Set<String> needingCompile,
      List<Finding> findings) {
    var model = new ServeTraces(path, bound, needingCompile, findings);
    for (int i = 0; i < lines.size(); i++) {
      model.line = i + 1;
      String text = lines.get(i);
      if (text.isBlank() || text.startsWith("#")) {
        continue;
      }
      if (!model.step(text)) {
        break;
      }
    }
    return model.facts;
  }

  private boolean step(String text) {
    String[] parts = text.split(" ");
    if (exit.isPresent() && !parts[0].equals("=")) {
      return problem("an event after `ae serve` ended");
    }
    return switch (parts[0]) {
      case "=" -> state(parts);
      case "limit" -> setting(parts, "limit");
      case "serve" -> setting(parts, "serve");
      case "uninitialized" -> {
        initialized = false;
        yield true;
      }
      case "client" -> client(parts);
      case "compile" -> compile(parts);
      case "worker" -> worker(parts);
      case "old" -> late(parts);
      case "front" -> front(parts);
      default -> problem("is not an event, a state or a setting");
    };
  }

  // A front process the virtual machine fails sends nothing more, so what the client queue holds is
  // lost with it.
  private boolean front(String[] parts) {
    if (parts.length != 2 || !parts[1].equals("fails")) {
      return problem("a front line is `front fails`");
    }
    facts.add("front-failed");
    clientQueue.clear();
    exit = Optional.of(3);
    return true;
  }

  private boolean setting(String[] parts, String name) {
    if (parts.length != 2 || !parts[1].matches("[1-9][0-9]*")) {
      return problem("a setting line is `" + name + " <number>`");
    }
    if (name.equals("limit")) {
      limit = Long.parseLong(parts[1]);
    } else {
      serve = parts[1];
    }
    return true;
  }

  // What the client sends, and the client reading the head of its queue.
  private boolean client(String[] parts) {
    if (parts.length >= 5 && parts[1].equals("request")) {
      return message(Optional.of(parts[2]), parts[3], parts[4], params(parts, 5));
    }
    if (parts.length >= 4 && parts[1].equals("notify")) {
      return message(Optional.empty(), parts[2], parts[3], params(parts, 4));
    }
    if (parts.length == 4 && parts[1].equals("cancel")) {
      return cancel(parts[2], Long.parseLong(parts[3]));
    }
    if (parts.length == 3 && parts[1].equals("garbage")) {
      facts.add("resync-started");
      toClient(response("null", "error -32700 Parse error", 0));
      toClient(
          new Entry("ae/resync", 0, Optional.empty(), Optional.empty(), "ae/resync", Map.of()));
      compileQueue.add(
          new Entry(
              "resynchronize", 0, Optional.empty(), Optional.empty(), "resynchronize", Map.of()));
      return true;
    }
    if (parts.length == 2 && parts[1].equals("reads")) {
      if (clientQueue.isEmpty()) {
        return problem("the client reads an empty queue");
      }
      clientQueue.removeFirst();
      stalled = false;
      return true;
    }
    if (parts.length == 2 && parts[1].equals("stalls")) {
      facts.add("client-stalled");
      stalled = true;
      disconnectIfStalled();
      return true;
    }
    return problem(
        "a client line is `client request <id> <method> <bytes> [<name>=<value>...]`, `client notify <method> <bytes> [...]`, `client cancel <id> <bytes>`, `client garbage <bytes>`, `client reads` or `client stalls`");
  }

  private Map<String, String> params(String[] parts, int from) {
    Map<String, String> params = new TreeMap<>();
    for (int i = from; i < parts.length; i++) {
      int equals = parts[i].indexOf('=');
      if (equals <= 0) {
        problem("a parameter is `<name>=<value>`");
        return params;
      }
      params.put(parts[i].substring(0, equals), parts[i].substring(equals + 1));
    }
    return params;
  }

  private boolean message(
      Optional<String> id, String method, String bytes, Map<String, String> params) {
    if (!bytes.matches("0|[1-9][0-9]*")) {
      return problem("the bytes of a message are a whole number");
    }
    long size = Long.parseLong(bytes);
    Optional<String> key =
        method.equals("ae/tool/move")
            ? Optional.of(
                params.get("session") + "/" + params.get("handle") + "/" + params.get("index"))
            : Optional.empty();
    String label =
        id.map(i -> "#" + i + " " + method).orElse(method + key.map(k -> " " + k).orElse(""));
    var entry = new Entry(label, size, id, key, method, params);
    if (params.containsKey("identity")) {
      current = params.get("identity");
    }

    switch (method) {
      case "initialize" -> {
        initialized = true;
        id.ifPresent(i -> toClient(response(i, "result", 0)));
        return true;
      }
      case "initialized" -> {
        return true;
      }
      case "shutdown" -> {
        facts.add("shutdown-at-once");
        if (!compileQueue.isEmpty()
            || !workerQueue.isEmpty()
            || !compileTaken.isEmpty()
            || !workerTaken.isEmpty()) {
          facts.add("shutdown-with-work-waiting");
        }
        shutdown = true;
        id.ifPresent(i -> toClient(response(i, "result", 0)));
        return true;
      }
      case "exit" -> {
        exit();
        return true;
      }
      default -> {}
    }
    return route(entry);
  }

  // The reader answers what no destination may take, and hands the rest to its queue.
  private boolean route(Entry entry) {
    if (refuseOutsideSession(entry)) {
      return true;
    }
    return entry.goesToWorker() ? routeWorker(entry) : toCompile(entry);
  }

  private boolean refuseOutsideSession(Entry entry) {
    if (entry.id().isEmpty()) {
      return false;
    }
    String prefix = entry.goesToWorker() ? "worker-" : "";
    String id = entry.id().orElseThrow();
    if (!initialized) {
      facts.add(prefix + "request-before-initialize");
      toClient(response(id, "error -32002 Server not initialized", 0));
      return true;
    }
    if (shutdown) {
      facts.add(prefix + "request-after-shutdown");
      toClient(response(id, "error -32600 Invalid Request", 0));
      return true;
    }
    return false;
  }

  private boolean routeWorker(Entry entry) {
    // Readiness takes precedence over a solve or a blocked compile.
    WorkerReadiness readiness = workerReadiness();
    if (readiness != WorkerReadiness.READY && entry.id().isPresent()) {
      refuseWhileResynchronizing(entry, readiness);
      return true;
    }
    // A queued start reserves the worker before it answers, so a later tool call is refused.
    if (entry.isTool()) {
      Optional<String> running = firstRunningJob();
      if (running.isPresent() || !pendingStarts.isEmpty()) {
        refuseToolDuringSolve(entry, running);
        return true;
      }
    }
    if (isBlocked() && targeted.contains(entry.method()) && entry.id().isPresent()) {
      refuseWhileBlocked(entry, "target-refused-while-blocked");
      return true;
    }
    return toWorker(entry);
  }

  private WorkerReadiness workerReadiness() {
    if (compileQueue.stream().anyMatch(Entry::isResynchronization)) {
      return WorkerReadiness.PENDING_CONTROL;
    }
    return waitingBuffers.isEmpty() ? WorkerReadiness.READY : WorkerReadiness.AWAITING_FULL_TEXT;
  }

  private Optional<String> firstRunningJob() {
    return jobs.entrySet().stream()
        .filter(e -> e.getValue().equals("running"))
        .map(Map.Entry::getKey)
        .findFirst();
  }

  private void refuseWhileResynchronizing(Entry entry, WorkerReadiness readiness) {
    facts.add("worker-request-while-resyncing");
    if (entry.isTool()) {
      String stage = readiness == WorkerReadiness.PENDING_CONTROL ? "pending" : "accepted";
      if (jobs.containsValue("running")) {
        facts.add("readiness-" + stage + "-before-running-job");
      }
      if (!pendingStarts.isEmpty()) {
        facts.add("readiness-" + stage + "-before-queued-start");
      }
    }
    toClient(response(entry.id().orElseThrow(), "error -32801 Content modified", 0));
  }

  private void refuseToolDuringSolve(Entry entry, Optional<String> running) {
    if (entry.id().isEmpty()) {
      facts.add("move-dropped-while-job-runs");
      return;
    }
    facts.add(
        running.isPresent() ? "tool-refused-while-job-runs" : "tool-refused-while-start-queued");
    if (jobs.values().stream().filter("running"::equals).count() > 1) {
      facts.add("tool-refused-while-jobs-run");
    }
    String job = running.orElseGet(() -> "start=" + pendingStarts.iterator().next());
    toClient(response(entry.id().orElseThrow(), "error -32803 Job running " + job, 0));
  }

  // The current inputs are those a compile ran past the limit with, so none is started for them.
  private boolean isBlocked() {
    return !blocked.equals("-") && current.equals(blocked);
  }

  private boolean toCompile(Entry entry) {
    if (!blocked.equals("-") && !current.equals(blocked)) {
      facts.add("unblocked-by-change");
      blocked = "-";
    }
    if (isBlocked() && entry.id().isPresent()) {
      if (needsCompile.contains(entry.method())) {
        refuseWhileBlocked(entry, "refused-while-blocked");
        return true;
      }
      facts.add("tolerant-while-blocked");
    }
    restartCompileOnDemand(entry);
    if (bytes(compileQueue) + entry.bytes() > bound) {
      facts.add(entry.id().isPresent() ? "overflow-compile" : "overflow-compile-by-change");
      stopCompile(CompileStop.OVERFLOW, Optional.of(entry));
      return true;
    }

    if (!workerQueue.isEmpty() || !workerTaken.isEmpty()) {
      facts.add("compile-queued-past-busy-worker");
    }
    if (!compileTaken.isEmpty()) {
      facts.add("read-while-compile-busy");
    }
    keptBeside(compileQueue, entry);
    compileQueue.add(entry);
    return true;
  }

  private void refuseWhileBlocked(Entry entry, String fact) {
    facts.add(fact);
    facts.add("blocked-refused " + entry.method());
    toClient(response(entry.id().orElseThrow(), "error -32803 Compile stopped time_limit", 0));
  }

  private void restartCompileOnDemand(Entry entry) {
    if (compileRunning) {
      return;
    }
    if (entry.id().isEmpty()) {
      facts.add("exited-waits-for-request");
      return;
    }
    facts.add("compile-restarted-on-demand");
    compileRunning = true;
    seedCompileReplacement();
    if (scheduled) {
      facts.add("scheduled-after-exited-restart");
    }
  }

  // Seed only accepted buffers. Pending controls and changes stay in queue order for replay.
  private void seedCompileReplacement() {
    compileProcesses++;
    seedOpen = Set.copyOf(openBuffers);
    seedWaiting = Set.copyOf(waitingBuffers);
    firstAfterRestart = true;
    scheduled = !isBlocked();
  }

  private boolean toWorker(Entry entry) {
    if (!workerRunning) {
      workerRunning = true;
      workerProcesses++;
      facts.add(workerProcesses > 1 ? "worker-restarted-on-demand" : "worker-started-on-demand");
    }
    int replaced = entry.key().isPresent() ? coalescible(workerQueue, entry) : -1;
    long held = bytes(workerQueue) - (replaced < 0 ? 0 : workerQueue.get(replaced).bytes());
    if (replaced >= 0
        && bytes(workerQueue) + entry.bytes() > bound
        && held + entry.bytes() <= bound) {
      facts.add("bound-after-replaced-move");
    }
    if (held + entry.bytes() > bound) {
      facts.add("overflow-worker");
      stopWorker("overflow", Optional.of(entry));
      return true;
    }

    if (!compileQueue.isEmpty() || !compileTaken.isEmpty()) {
      facts.add("worker-queued-past-busy-compile");
    }
    if (!workerTaken.isEmpty()) {
      facts.add("read-while-worker-busy");
    }
    if (entry.key().isPresent()) {
      coalesce(workerQueue, entry, "move");
    } else {
      keptBeside(workerQueue, entry);
      workerQueue.add(entry);
    }
    if (entry.method().equals("ae/job/start")) {
      entry.id().ifPresent(pendingStarts::add);
    }
    return true;
  }

  // A message with no key stays beside one of the same method, which a queue that coalesced every
  // notification would drop.
  private void keptBeside(List<Entry> queue, Entry entry) {
    if (entry.id().isEmpty() && queue.stream().anyMatch(e -> e.method().equals(entry.method()))) {
      facts.add("same-method-kept");
    }
  }

  // The index of the unsent message an entry takes the place of, or -1: the latest of its key, and
  // for a move one with no request of the same session after it, since an insert or a remove
  // renumbers the points.
  private int coalescible(List<Entry> queue, Entry entry) {
    int older = queue.size() - 1;
    while (older >= 0 && !queue.get(older).key().equals(entry.key())) {
      older--;
    }
    if (older < 0 || !entry.method().equals("ae/tool/move")) {
      return older;
    }
    String session = entry.params().get("session");
    boolean barrier =
        queue.subList(older + 1, queue.size()).stream()
            .anyMatch(e -> e.id().isPresent() && session.equals(e.params().get("session")));
    if (barrier) {
      facts.add("move-kept-across-barrier");
      return -1;
    }
    if (queue.subList(older + 1, queue.size()).stream().anyMatch(e -> e.id().isPresent())) {
      facts.add("move-coalesced-past-other-request");
    }
    return older;
  }

  private static long bytes(List<Entry> queue) {
    return queue.stream().mapToLong(Entry::bytes).sum();
  }

  // Removes the unsent message the entry takes the place of and puts the entry at the end.
  private void coalesce(List<Entry> queue, Entry entry, String kind) {
    int older = coalescible(queue, entry);
    if (older >= 0) {
      facts.add("coalesced-" + kind);
      if (older < queue.size() - 1) {
        facts.add("coalesced-to-end-" + kind);
      }
      queue.remove(older);
    }
    queue.add(entry);
  }

  // Puts a message in the client queue. A client that is still reading may hold more than the
  // bound;
  // one that has stopped reading is disconnected once its unread messages pass it.
  private void toClient(Entry entry) {
    if (exit.isPresent()) {
      return;
    }
    if (entry.key().isPresent()) {
      String method = entry.method();
      coalesce(
          clientQueue,
          entry,
          method.equals("textDocument/publishDiagnostics")
              ? "diagnostics"
              : method.substring(method.lastIndexOf('/') + 1));
    } else {
      clientQueue.add(entry);
    }
    if (bytes(clientQueue) > bound && !stalled) {
      facts.add("client-past-bound-reading");
    }
    disconnectIfStalled();
  }

  private void disconnectIfStalled() {
    if (stalled && bytes(clientQueue) > bound) {
      facts.add("client-disconnected");
      clientQueue.clear();
      exit = Optional.of(1);
    }
  }

  private boolean cancel(String id, long size) {
    for (List<Entry> queue : List.of(compileQueue, workerQueue)) {
      Optional<Entry> queued =
          queue.stream().filter(e -> e.id().equals(Optional.of(id))).findFirst();
      if (queued.isPresent()) {
        facts.add("cancel-queued");
        queue.remove(queued.get());
        if (pendingStarts.contains(id)) {
          facts.add("start-cancelled-queued");
        }
        pendingStarts.remove(id);
        toClient(response(id, "error -32800 Request cancelled", 0));
        return true;
      }
    }

    var cancel =
        new Entry(
            "$/cancelRequest #" + id,
            size,
            Optional.empty(),
            Optional.empty(),
            "$/cancelRequest",
            Map.of());
    if (compileTaken.containsKey(id)) {
      facts.add("cancel-taken");
      if (bytes(compileQueue) + size > bound) {
        facts.add("cancel-overflows-compile");
        stopCompile(CompileStop.OVERFLOW, Optional.empty());
        return true;
      }
      compileQueue.addFirst(cancel);
    } else if (workerTaken.containsKey(id)) {
      facts.add("cancel-taken");
      if (bytes(workerQueue) + size > bound) {
        facts.add("cancel-overflows-worker");
        stopWorker("overflow", Optional.empty());
        return true;
      }
      workerQueue.addFirst(cancel);
    } else {
      facts.add("cancel-unknown");
    }
    return true;
  }

  // On exit the writer writes what the client queue holds, and ae serve removes the directory of
  // each job of this session.
  private void exit() {
    facts.add(shutdown ? "exit-after-shutdown" : "exit-without-shutdown");
    if (!compileQueue.isEmpty() || !workerQueue.isEmpty()) {
      facts.add("exit-with-work-waiting");
    }
    if (!clientQueue.isEmpty()) {
      facts.add("exit-drains-client");
    }
    if (!directories.isEmpty()) {
      facts.add("exit-removes-directories");
    }
    clientQueue.clear();
    directories.clear();
    files.clear();
    exit = Optional.of(shutdown ? 0 : 1);
  }

  private boolean compile(String[] parts) {
    String event = parts.length > 1 ? parts[1] : "";
    if (!compileRunning && !event.isEmpty()) {
      return problem("the compile process acts while none runs");
    }
    switch (event) {
      case "takes" -> {
        return take(compileQueue, compileTaken, "compile");
      }
      case "answers" -> {
        return answer(compileTaken, parts, "compile");
      }
      case "publishes", "clears" -> {
        return publish(parts, event.equals("clears"));
      }
      case "status" -> {
        return status(parts);
      }
      case "starts" -> {
        if (parts.length != 3) {
          return problem("a compile start is `compile starts <identity>`");
        }
        if (parts[2].equals(blocked)) {
          return problem(
              "a compile of the inputs a stuck compile had starts again, which the contract forbids");
        }
        compiling = parts[2];
        current = parts[2];
        scheduled = false;
        return true;
      }
      case "past-limit" -> {
        facts.add("compile-time-limit");
        stopCompile(CompileStop.TIME_LIMIT, Optional.empty());
        return true;
      }
      case "exits" -> {
        facts.add("compile-exited");
        stopCompile(CompileStop.EXITED, Optional.empty());
        return true;
      }
      default -> {
        return problem(
            "a compile line is `compile takes`, `answers <id> [<bytes>]`, `publishes <uri>`, `clears <uri>`, `status [bound]`, `starts <identity>`, `past-limit` or `exits`");
      }
    }
  }

  private boolean publish(String[] parts, boolean cleared) {
    if (parts.length != 3) {
      return problem("a publication is `compile publishes <uri>` or `compile clears <uri>`");
    }
    String uri = parts[2];
    if (thisCompile.stream()
        .anyMatch(earlier -> ReferenceJson.compareCodePoints(earlier, uri) >= 0)) {
      return problem(
          "the compile publishes "
              + uri
              + " after a path that does not come before it in code point order");
    }
    thisCompile.add(uri);
    if (cleared) {
      // The paths a new process was handed are the old process's; clearing one is what keeps the
      // client from holding diagnostics no compile stands behind.
      if (firstAfterRestart && published.contains(uri)) {
        facts.add("restart-clears-stale");
      }
      published.remove(uri);
    } else {
      published.add(uri);
    }
    toClient(diagnostics(uri, cleared));
    return true;
  }

  private static Entry diagnostics(String uri, boolean cleared) {
    return new Entry(
        "textDocument/publishDiagnostics " + uri + (cleared ? " []" : ""),
        0,
        Optional.empty(),
        Optional.of("diagnostics " + uri),
        "textDocument/publishDiagnostics",
        Map.of());
  }

  // A compile's status, after its diagnostics. Every compile, the first of a new compile process
  // among them since it is handed the paths published before, publishes each path the session has
  // published, and a compile that bound is the one retained.
  private boolean status(String[] parts) {
    if (parts.length > 3 || (parts.length == 3 && !parts[2].equals("bound"))) {
      return problem("a status is `compile status` or `compile status bound`");
    }
    for (String uri : published) {
      if (!thisCompile.contains(uri)) {
        return problem(
            "the compile does not publish " + uri + ", which an earlier compile published");
      }
    }
    compileNumber++;
    if (compileProcesses > 1) {
      facts.add("compile-number-after-restart");
    }
    firstAfterRestart = false;
    if (parts.length == 3) {
      retained = compileNumber;
    } else if (compileProcesses > 1 && retained > 0) {
      facts.add("retained-across-restart");
    }
    thisCompile.clear();
    toClient(
        new Entry(
            "ae/status", 0, Optional.empty(), Optional.of("ae/status"), "ae/status", Map.of()));
    return true;
  }

  private boolean take(List<Entry> queue, Map<String, Entry> taken, String destination) {
    if (queue.isEmpty()) {
      return problem("the " + destination + " takes from an empty queue");
    }
    Entry entry = queue.removeFirst();
    if (destination.equals("compile")) {
      acceptCompile(entry);
      // Building a scene request's files holds up nothing behind it in the queue.
      if (taken.values().stream().anyMatch(ServeTraces::scene)) {
        facts.add("taken-past-scene");
      }
    }
    // A tool request the worker takes after a start, behind a solve; the reader refuses any that
    // arrives once a start is queued, so none should be here.
    boolean behindStart =
        jobs.containsValue("running")
            || taken.values().stream().anyMatch(e -> e.method().equals("ae/job/start"));
    if (entry.method().startsWith("ae/tool/") && behindStart) {
      entry.id().ifPresent(takenBehindStart::add);
    }
    entry.id().ifPresent(id -> taken.put(id, entry));
    if (entry.method().equals("$/cancelRequest")) {
      facts.add("cancel-taken-first");
    }
    return true;
  }

  private void acceptCompile(Entry entry) {
    String uri = entry.params().get("uri");
    if (entry.isResynchronization()) {
      waitingBuffers.clear();
      waitingBuffers.addAll(openBuffers);
    } else if (uri != null && entry.method().equals("textDocument/didOpen")) {
      openBuffers.add(uri);
    } else if (uri != null && entry.method().equals("textDocument/didClose")) {
      openBuffers.remove(uri);
      waitingBuffers.remove(uri);
    } else if (uri != null
        && entry.method().equals("textDocument/didChange")
        && entry.params().containsKey("full")) {
      waitingBuffers.remove(uri);
    }
  }

  private static boolean scene(Entry entry) {
    return entry.method().startsWith("ae/scene/");
  }

  // Whether a scene request the process took before the request with this id is still unanswered.
  // The taken requests are kept in the order they were taken.
  private static boolean behindScene(Map<String, Entry> taken, String id) {
    for (Map.Entry<String, Entry> held : taken.entrySet()) {
      if (held.getKey().equals(id)) {
        return false;
      }
      if (scene(held.getValue())) {
        return true;
      }
    }
    return false;
  }

  private boolean answer(Map<String, Entry> taken, String[] parts, String destination) {
    if (parts.length < 3
        || parts.length > 4
        || !taken.containsKey(parts[2])
        || (parts.length == 4 && !parts[3].matches("0|[1-9][0-9]*"))) {
      return problem("the " + destination + " answers a request it has not taken");
    }
    if (destination.equals("compile") && behindScene(taken, parts[2])) {
      facts.add(scene(taken.get(parts[2])) ? "scene-answered-past-scene" : "answered-past-scene");
    }
    Entry request = taken.remove(parts[2]);
    pendingStarts.remove(parts[2]);
    takenBehindStart.remove(parts[2]);
    long size = parts.length == 4 ? Long.parseLong(parts[3]) : 0;
    if (!clientQueue.isEmpty()) {
      facts.add("response-behind-unread");
    }
    String result = destination.equals("worker") ? workerResult(request) : "result";
    if (size > bound) {
      // A response no client queue could hold is answered with the limit, and the session goes on.
      facts.add("oversize-response-replaced");
      toClient(response(parts[2], "error -32803 Response too large " + bound, 0));
      return true;
    }
    toClient(response(parts[2], result, size));
    return true;
  }

  // A message that an ended process sent before it ended, which the pump reads after: ae serve has
  // answered that process's requests already and a newer process speaks for the session, so the
  // message is dropped.
  private boolean late(String[] parts) {
    boolean process = parts.length == 4 && Set.of("compile", "worker").contains(parts[1]);
    if (process && parts[2].equals("answers") && stopped.contains(parts[3])) {
      facts.add("late-response-dropped");
      return true;
    }
    boolean ended =
        parts.length == 4
            && (parts[1].equals("compile")
                ? compileProcesses > 1 || !compileRunning
                : workerProcesses > 1 || !workerRunning && workerProcesses > 0);
    if (process && ended && Set.of("publishes", "previews", "progress").contains(parts[2])) {
      facts.add("late-notification-dropped");
      return true;
    }
    return problem(
        "a late message is `old compile answers <id>` or `old worker answers <id>` of a request a stop answered, or `old compile publishes <uri>`, `old worker previews <session>` or `old worker progress <job>` of a process that ended");
  }

  // Ends the compile process: each request it had taken and each request in its queue is answered
  // with the error, and the client learns why. Queued changes and pending controls follow the seed
  // to the replacement. A process that ran past the limit or overflowed is replaced at once; one
  // that ended by itself is replaced by the next request for it.
  private void stopCompile(CompileStop stop, Optional<Entry> overflowed) {
    answerStoppedCompileRequests(stop, overflowed);
    List<Entry> carried = carriedCompileNotifications();
    compileTaken.clear();
    compileQueue.clear();
    compileQueue.addAll(carried);
    thisCompile.clear();
    announceCompileStop(stop);

    if (stop == CompileStop.TIME_LIMIT) {
      blocked = compiling;
    }
    if (stop == CompileStop.EXITED) {
      compileRunning = false;
      return;
    }

    seedCompileReplacement();
    facts.add("compile-restarted-" + stop.reason);
    if (scheduled && stop == CompileStop.TIME_LIMIT) {
      facts.add("scheduled-after-change-during-stuck");
    }
  }

  // The client sees replies in take order, then queue order, then the request that overflowed.
  private void answerStoppedCompileRequests(CompileStop stop, Optional<Entry> overflowed) {
    var answered = new ArrayList<String>(compileTaken.keySet());
    compileQueue.stream().flatMap(e -> e.id().stream()).forEach(answered::add);
    overflowed.flatMap(Entry::id).ifPresent(answered::add);
    for (String id : answered) {
      toClient(response(id, "error -32803 Compile stopped " + stop.reason, 0));
    }
    stopped.addAll(answered);
    if (!answered.isEmpty()) {
      facts.add("compile-stop-answers-" + stop.reason);
    }
  }

  private List<Entry> carriedCompileNotifications() {
    List<Entry> carried = compileQueue.stream().filter(Entry::carriedAfterCompileStop).toList();
    if (!carried.isEmpty()) {
      facts.add("notification-carried-after-stop");
    }
    carried.forEach(e -> facts.add("carried " + e.method()));
    if (compileQueue.stream().anyMatch(e -> e.id().isEmpty() && !carried.contains(e))) {
      facts.add("notification-dropped-after-stop");
    }
    if (!waitingBuffers.isEmpty() && waitingBuffers.size() < openBuffers.size()) {
      facts.add("partial-wait-restored");
    }

    return carried;
  }

  private void announceCompileStop(CompileStop stop) {
    toClient(
        new Entry(
            "ae/compile/stopped " + stop.reason + " " + limit,
            0,
            Optional.empty(),
            Optional.empty(),
            "ae/compile/stopped",
            Map.of()));
    if (stop == CompileStop.OVERFLOW) {
      facts.add("overflow-resync");
      toClient(
          new Entry("ae/resync", 0, Optional.empty(), Optional.empty(), "ae/resync", Map.of()));
      compileQueue.add(
          new Entry(
              "overflow-resynchronize",
              0,
              Optional.empty(),
              Optional.empty(),
              "overflow-resynchronize",
              Map.of()));
    }
  }

  private boolean worker(String[] parts) {
    String event = parts.length > 1 ? parts[1] : "";
    if (!workerRunning && !event.isEmpty()) {
      return problem("the worker acts while no worker runs");
    }
    switch (event) {
      case "takes" -> {
        return take(workerQueue, workerTaken, "worker");
      }
      case "answers" -> {
        return answer(workerTaken, parts, "worker");
      }
      case "previews" -> {
        return notify(parts, "ae/tool/preview", "session");
      }
      case "progress" -> {
        return notify(parts, "ae/job/progress", "job");
      }
      case "writes" -> {
        if (parts.length != 4 || !"running".equals(jobs.get(parts[2]))) {
          return problem("a job writes a file as `worker writes <job> <file>`, while it runs");
        }
        files.add(parts[2] + "/" + parts[3]);
        return true;
      }
      case "ends" -> {
        if (parts.length != 4
            || !"running".equals(jobs.get(parts[2]))
            || !Set.of("done", "failed", "stopped").contains(parts[3])) {
          return problem("a job end is `worker ends <job> <done|failed|stopped>` of a running job");
        }
        jobs.put(parts[2], parts[3]);
        return true;
      }
      case "exits" -> {
        facts.add("worker-exited");
        stopWorker("exited", Optional.empty());
        return true;
      }
      case "unresponsive" -> {
        if (workerTaken.values().stream().noneMatch(e -> e.method().startsWith("ae/tool/"))) {
          return problem("the worker is unresponsive only while it holds a tool request");
        }
        if (workerTaken.values().stream()
            .filter(e -> e.method().startsWith("ae/tool/"))
            .allMatch(e -> e.id().map(takenBehindStart::contains).orElse(false))) {
          return problem(
              "the worker is unresponsive in a tool call it took behind a start, which no tool request reaches");
        }
        facts.add("worker-unresponsive");
        if (!pendingStarts.isEmpty() || jobs.containsValue("running")) {
          // A call taken ahead of a start can hang like any other, and ending the worker ends the
          // start or its job with it.
          facts.add("worker-unresponsive-ahead-of-start");
        }
        stopWorker("unresponsive", Optional.empty());
        return true;
      }
      case "cancel-overdue" -> {
        if (workerTaken.values().stream().noneMatch(e -> e.method().equals("ae/job/cancel"))) {
          return problem("a cancel is overdue only while the worker holds one");
        }
        facts.add("worker-cancel-overdue");
        stopWorker("cancel_timeout", Optional.empty());
        return true;
      }
      default -> {
        return problem(
            "a worker line is `worker takes`, `answers <id> [<bytes>]`, `previews <session>`, `progress <job>`, `writes <job> <file>`, `ends <job> <outcome>`, `exits`, `unresponsive` or `cancel-overdue`");
      }
    }
  }

  private boolean notify(String[] parts, String method, String what) {
    if (parts.length != 3) {
      return problem("a notification names its " + what);
    }
    String label = method + " " + parts[2];
    toClient(new Entry(label, 0, Optional.empty(), Optional.of(label), method, Map.of()));
    return true;
  }

  // What the worker answers a request: one session at a time, counted from 1 across the life of ae
  // serve, a job named by a digest of what it ran on and the session of ae serve, and a session or
  // job that is not open is unknown.
  private String workerResult(Entry request) {
    Map<String, String> params = request.params();
    String session = params.getOrDefault("session", "");
    String job = params.getOrDefault("job", "");
    return switch (request.method()) {
      case "ae/tool/begin", "ae/tool/scratch" -> begin();
      case "ae/tool/commit", "ae/tool/cancel" -> {
        if (!sessions.remove(session)) {
          facts.add("session-unknown-after-end");
          yield "error -32602 Unknown session";
        }
        facts.add("session-ended-by-" + request.method().substring("ae/tool/".length()));
        yield "result";
      }
      case "ae/tool/insert", "ae/tool/remove" ->
          sessions.contains(session) ? "result" : "error -32602 Unknown session";
      case "ae/job/start" -> start(params);
      case "ae/job/cancel" -> cancelJob(job, false);
      case "ae/job/discard" -> cancelJob(job, true);
      case "ae/job/result" -> result(job);
      default -> "result";
    };
  }

  private String begin() {
    if (!sessions.isEmpty()) {
      facts.add("second-session-refused");
      return "error -32803 Session open";
    }
    sessionCount++;
    sessions.add(Integer.toString(sessionCount));
    facts.add(sessionCount > 1 ? "session-counted" : "session-first");
    if (workerProcesses > 1 && sessionCount > 1) {
      facts.add("session-counted-across-workers");
    }
    return "result session=" + sessionCount;
  }

  private String start(Map<String, String> params) {
    ObjectNode named = JSON.createObjectNode();
    for (String member : List.of("component", "element", "snapshot", "solver")) {
      named.put(member, params.getOrDefault(member, ""));
    }
    named.put("serve", Long.parseLong(serve));
    String id =
        ReferenceJson.fingerprint(ServeValues.canonical(named).getBytes(StandardCharsets.UTF_8))
            .substring("sha256:".length(), "sha256:".length() + SHOWN_DIGITS);
    if ("running".equals(jobs.get(id))) {
      facts.add("job-start-running-same");
      return "result job=" + id;
    }
    if (files.removeIf(f -> f.startsWith(id + "/"))) {
      facts.add("job-start-empties-directory");
    }
    jobs.put(id, "running");
    directories.add(id);
    facts.add(jobs.size() > 1 ? "job-second" : "job-first");
    return "result job=" + id;
  }

  // A cancel ends a running job and removes its directory; a discard does that too, and removes the
  // directory of an ended job.
  private String cancelJob(String job, boolean discard) {
    if (!jobs.containsKey(job)) {
      facts.add("job-unknown");
      return "error -32602 Unknown job";
    }
    boolean running = jobs.get(job).equals("running");
    if (running) {
      facts.add(discard ? "job-discarded-running" : "job-cancelled");
      jobs.put(job, "cancelled");
    } else {
      facts.add(discard ? "job-discarded-ended" : "job-cancel-ended");
    }
    if (running || discard) {
      directories.remove(job);
      files.removeIf(f -> f.startsWith(job + "/"));
    }
    return "result";
  }

  private String result(String job) {
    if (!jobs.containsKey(job)) {
      facts.add("job-unknown");
      return "error -32602 Unknown job";
    }
    if (jobs.get(job).equals("running")) {
      problem("the worker answers the result of a job that runs, which is answered when it ends");
    }
    facts.add("job-result-" + jobs.get(job));
    // Only a job that ended done can be accepted, so any other outcome has no edit to offer.
    if (!jobs.get(job).equals("done")) {
      facts.add("result-without-edit");
      return "result " + jobs.get(job) + " edit=null";
    }
    return "result " + jobs.get(job);
  }

  // Ends the worker: each request it had taken and each in its queue is answered with the error,
  // the session and every running job end, and the directory of each job that had not ended goes.
  private void stopWorker(String reason, Optional<Entry> overflowed) {
    var answered = new ArrayList<String>(workerTaken.keySet());
    workerQueue.stream().flatMap(e -> e.id().stream()).forEach(answered::add);
    overflowed.flatMap(Entry::id).ifPresent(answered::add);
    for (String id : answered) {
      toClient(response(id, "error -32803 Worker stopped " + reason, 0));
    }
    stopped.addAll(answered);
    if (!answered.isEmpty()) {
      facts.add("worker-stop-answers-" + reason);
    }

    var ended = new TreeSet<String>(ReferenceJson::compareCodePoints);
    jobs.forEach((id, state) -> {
      if (state.equals("running")) {
        ended.add(id);
      }
    });
    ended.forEach(id -> {
      jobs.put(id, "stopped");
      directories.remove(id);
      files.removeIf(f -> f.startsWith(id + "/"));
    });
    if (!sessions.isEmpty() && !ended.isEmpty()) {
      facts.add("worker-stop-ends-sessions-and-jobs");
    }

    toClient(
        new Entry(
            "ae/worker/stopped " + reason + " sessions=" + list(sessions) + " jobs=" + list(ended),
            0,
            Optional.empty(),
            Optional.empty(),
            "ae/worker/stopped",
            Map.of()));
    sessions.clear();
    workerTaken.clear();
    workerQueue.clear();
    if (!pendingStarts.isEmpty()) {
      facts.add("start-answered-by-stop");
    }
    pendingStarts.clear();
    takenBehindStart.clear();
    workerRunning = false;
  }

  private static String list(Set<String> ids) {
    return ids.isEmpty() ? "-" : String.join(",", ids);
  }

  private static Entry response(String id, String text, long bytes) {
    return new Entry(
        "#" + id + " " + text, bytes, Optional.empty(), Optional.empty(), "", Map.of());
  }

  private boolean state(String[] parts) {
    if (parts.length < 3) {
      return problem("a state line is `= <part> <value>`");
    }
    String stated = String.join(" ", List.of(parts).subList(2, parts.length));
    String actual =
        switch (parts[1]) {
          case "compile" -> labels(compileQueue);
          case "worker" -> labels(workerQueue);
          case "client" -> labels(clientQueue);
          case "taken" ->
              parts[2].equals("compile")
                  ? "compile " + ids(compileTaken)
                  : "worker " + ids(workerTaken);
          case "sessions" -> list(sessions);
          case "jobs" ->
              jobs.isEmpty()
                  ? "-"
                  : String.join(
                      " ",
                      jobs.entrySet().stream().map(e -> e.getKey() + ":" + e.getValue()).toList());
          case "directories" -> list(directories);
          case "files" -> list(files);
          case "open" -> list(openBuffers);
          case "waiting" -> list(waitingBuffers);
          case "seed-open" -> list(new TreeSet<>(seedOpen));
          case "seed-waiting" -> list(new TreeSet<>(seedWaiting));
          case "started" ->
              parts[2].equals("compile")
                  ? "compile " + compileProcesses
                  : "worker " + workerProcesses;
          case "blocked" -> blocked;
          case "scheduled" -> scheduled ? "yes" : "no";
          case "compile-number" -> Integer.toString(compileNumber);
          case "retained" -> Integer.toString(retained);
          case "exit" -> exit.map(String::valueOf).orElse("-");
          default -> null;
        };
    if (actual == null) {
      return problem("`" + parts[1] + "` is no part of the state");
    }
    if (!actual.equals(stated)) {
      findings.add(
          new Finding(
              path, line, "the " + parts[1] + " must be `" + actual + "`, not `" + stated + "`"));
    }
    return true;
  }

  private static String labels(List<Entry> queue) {
    return queue.isEmpty() ? "-" : String.join(" | ", queue.stream().map(Entry::label).toList());
  }

  private static String ids(Map<String, Entry> taken) {
    return taken.isEmpty() ? "-" : String.join(",", taken.keySet());
  }

  private boolean problem(String message) {
    findings.add(new Finding(path, line, message));
    return false;
  }
}
