package org.assemblyengine.serve;

import java.io.IOException;
import java.io.PrintStream;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Optional;
import java.util.Set;
import java.util.SortedMap;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.workspace.BoundSnapshot;
import org.assemblyengine.workspace.CheckpointCodec;
import org.jspecify.annotations.Nullable;

/// The reader's decisions and the state of the front: what the client sent and where it went, the
/// queue and the child process of each destination, what the front tells the client itself, and
/// what it keeps of the compile process so that a process taking its place starts where it ended.
///
/// The reader, the pumps and the timers call in from their own threads, one at a time under this
/// object's monitor, and none of them waits inside it: putting a message in a queue, handing a
/// child its next input and putting a message in the client queue are all done at once, and the
/// writing to a pipe happens on threads of its own.
///
/// The compile process takes one input at a time and asks for the next once it has acted on the
/// last, so each ask settles the input before it: every report that input caused has arrived. While
/// a compile is blocked or the open documents wait for their text, a message for the worker waits
/// for every earlier input change to settle. A tool commit also waits for those changes so it can
/// compare the current text. The reader still reads on.
final class Router implements Child.Listener {
  private static final @Nullable JobLedger NO_JOB_LEDGER = null;

  // The messages of the error a request gets when the process that would answer it is ended.
  private static final String COMPILE_STOPPED = "Compile stopped";
  private static final String WORKER_STOPPED = "Worker stopped";

  // The notifications that change what a compile reads, which a compile process that takes the
  // place of an ended one is still handed, after its seed and in order.
  private static final Set<String> CHANGES =
      Set.of(
          "textDocument/didOpen",
          "textDocument/didChange",
          "textDocument/didClose",
          "textDocument/didSave",
          "workspace/didChangeWatchedFiles");
  // A request that changes what a compile reads: a stop answers it, as it does every request.
  private static final String SET_CONTEXT = "ae/setContext";

  private static final Duration UNRESPONSIVE = Duration.ofSeconds(30);
  private static final Duration CANCEL_TIMEOUT = Duration.ofSeconds(10);
  private static final Duration STALL = Duration.ofSeconds(30);
  private static final int SERVER_ERROR = -32803;

  /// Where the session stands.
  private enum Phase {
    NEW,
    OPEN,
    SHUTDOWN,
    ENDED
  }

  /// Why a child process was ended.
  enum Reason {
    TIME_LIMIT,
    OVERFLOW,
    EXITED,
    TOOL_FAILURE,
    RESOURCE,
    UNRESPONSIVE,
    CANCEL_TIMEOUT;

    String word() {
      return name().toLowerCase(Locale.ROOT);
    }
  }

  /// How the session ended: with the status `ae serve` exits with, and whether what waits for the
  /// client is still written first.
  record End(int status, Drain drain) {}

  /// Whether the client queue is written before the session ends.
  enum Drain {
    WRITE,
    DROP
  }

  /// The queue of a destination, the requests its child took and has not answered, and its child.
  private static final class Destination {
    private final DestinationQueue queue = new DestinationQueue();
    private final Map<JsonValue, Relayed> taken = new LinkedHashMap<>();
    private final Set<JsonValue> calling = new LinkedHashSet<>();
    private @Nullable Child child;
    // The child asked for its next input and the queue had none.
    private boolean asked;
    // The input the child was last handed, until it asks for the next.
    private @Nullable Entry handed;
    private @Nullable SeedAttempt seedAttempt;
    // For a worker, the version of the retained snapshot and blocked state it last heard.
    private long heard = -1;
    private boolean heardCompleted;
  }

  /// A compile that started and has not ended: the versions of the buffers it compiles and the
  /// identity of its inputs, when the process could read them.
  private record Run(JsonObject versions, Optional<String> identity) {}

  /// The replacement input and the versions captured with its seed.
  private record SeedAttempt(Starting starting, JsonObject versions) {}

  /// A message for the worker that waits for the changes the client sent before it to settle, which
  /// they have once `settled` reaches `after`.
  private record Held(Relayed message, long after) {}

  /// An append in flight for one request object, even when its client id is reused.
  private record Registration(
      Child child, Relayed request, String job, CompletableFuture<Void> settled) {}

  /// Stores job ownership and cleans job data for a stopped worker.
  @FunctionalInterface
  interface JobStorage {
    /// Records one job before its directory may be created.
    void append(JobLedger ledger, String job) throws IOException;

    /// Removes data only after the worker that could write it has exited.
    default void remove(JobLedger ledger, String job) throws IOException {
      ledger.remove(job);
    }
  }

  /// Whether a message has already entered the worker queue while held for compile changes.
  private enum QueueStatus {
    NEW,
    HELD
  }

  /// Whether the compile process needs an acknowledgment before publishing.
  private enum CheckpointKind {
    BOUND,
    PREPARED
  }

  private final ClientProtocol protocol;
  private final Launcher launcher;
  private final Timers timers;
  private final ClientQueue client;
  private final PrintStream error;
  private final long bound;
  private final Destination compile = new Destination();
  private final Destination worker = new Destination();
  // The ids of the job starts put into the worker queue and not yet answered, first to last.
  private final Set<JsonValue> starts = new LinkedHashSet<>();
  private final SortedSet<String> jobs = new TreeSet<>(CodePointOrder.INSTANCE);
  private final SortedMap<String, JsonValue> completedJobs = new TreeMap<>(CodePointOrder.INSTANCE);
  private final @Nullable JobLedger jobLedger;
  private final JobStorage jobStorage;
  // The compiles that have started and not ended, by their run.
  private final NavigableMap<Integer, Run> running = new TreeMap<>();
  private final List<Held> held = new ArrayList<>();
  // What the compile process reported, which the next one is seeded with: each open buffer by
  // path, the paths of those that wait for their text, and the paths last published nonempty.
  private final SortedMap<String, Controls.Buffer> buffers = new TreeMap<>(CodePointOrder.INSTANCE);
  private final SortedSet<String> awaiting = new TreeSet<>(CodePointOrder.INSTANCE);
  private final SortedSet<String> published = new TreeSet<>(CodePointOrder.INSTANCE);
  private final SortedSet<String> syntax = new TreeSet<>(CodePointOrder.INSTANCE);
  private final CompletableFuture<End> end = new CompletableFuture<>();
  // Replacement can start before a retired compile exits, but shutdown still owns that process.
  private final Set<CompletableFuture<Void>> retiredCompiles = new LinkedHashSet<>();
  private CompletableFuture<Void> stoppedWorker = CompletableFuture.completedFuture(null);
  private @Nullable CompletableFuture<Void> finishing;
  private @Nullable Registration registration;
  private boolean workerStopping;
  private Phase phase = Phase.NEW;
  private Delivery.@Nullable Begin begin;
  private ServeOptions options = new ServeOptions(ServeOptions.DEFAULT_LIMIT);
  private @Nullable JsonObject context;
  private int compiled;
  private @Nullable String retained;
  private @Nullable JsonObject retainedSnapshot;
  private Delivery.@Nullable Load retainedLoad;
  private @Nullable Map<String, String> workerLoad;
  // A worker with a live tool session keeps its loaded part until that session ends.
  private @Nullable String toolSession;
  private long toolSessions;
  private long retainedVersion;
  private int pendingResynchronizations;
  private boolean resynchronizationAcknowledged;
  // The identity of the inputs a compile ran past the limit with, while the compile process has
  // not reported inputs of another.
  private @Nullable String blocked;
  // Whether the compile process last reported that the open documents wait for their text.
  private boolean waiting;
  // How many inputs that change what a compile reads went to the compile queue, how many of them a
  // compile process has settled, and the count up to the latest body that is not JSON.
  private long changes;
  private long settled;
  private long unreadable;
  private boolean replaying;

  /// A front that writes to `client`, ends a destination queue past `bound` bytes of message body,
  /// and writes the line that ends a stalled session to `error`.
  Router(
      ClientProtocol protocol,
      Launcher launcher,
      Timers timers,
      ClientQueue client,
      PrintStream error,
      long bound) {
    this(protocol, launcher, timers, client, error, bound, NO_JOB_LEDGER);
  }

  /// A front with session-owned job storage.
  Router(
      ClientProtocol protocol,
      Launcher launcher,
      Timers timers,
      ClientQueue client,
      PrintStream error,
      long bound,
      @Nullable JobLedger jobLedger) {
    this(protocol, launcher, timers, client, error, bound, jobLedger, JobLedger::register);
  }

  /// A front with supplied job storage operations.
  Router(
      ClientProtocol protocol,
      Launcher launcher,
      Timers timers,
      ClientQueue client,
      PrintStream error,
      long bound,
      @Nullable JobLedger jobLedger,
      JobStorage jobStorage) {
    this.protocol = protocol;
    this.launcher = launcher;
    this.timers = timers;
    this.client = client;
    this.error = error;
    this.bound = bound;
    this.jobLedger = jobLedger;
    this.jobStorage = jobStorage;
  }

  /// Starts the compile process, which waits for the session to begin.
  synchronized void start() {
    startCompile();
  }

  /// Completes when the session has ended, with how it ended, or fails when a pipe of the front
  /// failed.
  CompletableFuture<End> end() {
    return end;
  }

  /// Takes one message the client sent.
  synchronized void fromClient(byte[] body) {
    if (phase == Phase.ENDED) {
      return;
    }
    switch (protocol.envelope(body)) {
      case ClientProtocol.Unreadable _ -> unreadable(body);
      case ClientProtocol.Invalid _ ->
          send(Messages.error(JsonNull.NULL, -32600, "Invalid Request"));
      case ClientProtocol.Request request -> request(body, request);
      case ClientProtocol.Notification notification -> notification(body, notification);
    }
  }

  /// The client's stream ended, which ends the session as `exit` does.
  synchronized void clientEnded() {
    exit();
  }

  /// A pipe of the front failed, which ends the session with the failure.
  synchronized void failed(IOException failure) {
    phase = Phase.ENDED;
    end.completeExceptionally(failure);
  }

  /// Ends both child processes.
  void finish() {
    finishAsync().join();
  }

  /// Ends the current children and waits for all current and retired processes and job cleanup.
  synchronized CompletableFuture<Void> finishAsync() {
    if (finishing != null) return finishing;
    phase = Phase.ENDED;
    var exits = new ArrayList<>(retiredCompiles);
    exits.add(stoppedWorker);
    if (registration != null) exits.add(registration.settled());
    for (Destination destination : List.of(compile, worker)) {
      Child child = destination.child;
      if (child != null) {
        child.end();
        exits.add(child.exited());
        destination.child = null;
      }
    }
    var result = CompletableFuture.allOf(exits.toArray(CompletableFuture[]::new));
    finishing = result;
    return result;
  }

  // The client's messages.

  /// Answers a body that is not JSON and tells the compile process to wait for fresh buffer text.
  private void unreadable(byte[] body) {
    send(Messages.error(JsonNull.NULL, -32700, "Parse error"));
    send(Messages.notification("ae/resync"));
    pendingResynchronizations++;
    toCompile(new Unparsed(body.length));
  }

  /// Answers a request of the session's lifecycle, and routes any other once the session is open:
  /// after `shutdown` every request is invalid, and before `initialize` every other request is
  /// refused.
  private void request(byte[] body, ClientProtocol.Request request) {
    JsonValue id = request.id();
    if (phase == Phase.SHUTDOWN) {
      send(Messages.error(id, -32600, "Invalid Request"));
    } else if (request.method().equals("initialize")) {
      initialize(id, new Params(request.params()));
    } else if (phase == Phase.NEW) {
      send(Messages.error(id, -32002, "Server not initialized"));
    } else if (request.method().equals("shutdown")) {
      phase = Phase.SHUTDOWN;
      send(Messages.result(id, JsonNull.NULL));
    } else {
      route(Relayed.request(body, request));
    }
  }

  /// Acts on `exit` and a cancel itself, and routes any other notification of an open session.
  /// Before `initialize` and after `shutdown` a notification has no effect, as in `ae lsp`.
  private void notification(byte[] body, ClientProtocol.Notification notification) {
    String method = notification.method();
    if (method.equals("exit")) {
      exit();
    } else if (phase != Phase.OPEN || method.equals("ae/tool/gesture")) {
      return;
    } else if (method.equals("$/cancelRequest")) {
      cancel(body, notification);
    } else {
      Delivery.Begin begun = begin;
      if (method.equals("initialized") && begun != null) {
        begin = new Delivery.Begin(begun.params(), true, begun.seed());
      }
      route(Relayed.notification(body, notification));
    }
  }

  /// Answers `initialize` with the language server's result and the namespaces of `ae serve`, and
  /// begins the compile process's session with the same parameters.
  private void initialize(JsonValue id, Params params) {
    if (phase != Phase.NEW) {
      send(Messages.error(id, -32600, "Invalid Request"));
      return;
    }
    Optional<ServeOptions> serve = params.value().flatMap(ServeOptions::read);
    Optional<JsonObject> result = params.value().flatMap(protocol::initialize);
    if (serve.isEmpty() || result.isEmpty()) {
      send(Messages.error(id, -32602, "Invalid params"));
      return;
    }

    phase = Phase.OPEN;
    options = serve.orElseThrow();
    begin = new Delivery.Begin(params.value().orElseThrow(), false, JsonNull.NULL);
    // A process that ended by itself before the session began is replaced by the next request for
    // one, which begins the new process first, so the session is begun there once.
    if (compile.child != null) {
      toCompile(new Starting(begin));
    } else {
      replaying = true;
      toCompile(new Activating());
    }
    send(Messages.result(id, Capabilities.withServe(result.orElseThrow())));
  }

  /// Puts a message in the queue of its destination. A message for the worker waits first while the
  /// open documents wait for their text or a compile is blocked, until every change the client sent
  /// before it has settled.
  private void route(Relayed message) {
    String method = message.method();
    if (!method.startsWith("ae/tool/") && !method.startsWith("ae/job/")) {
      toCompile(message);
      return;
    }
    if (message.request().isPresent() && resynchronizing()) {
      send(Messages.error(message.request().orElseThrow(), -32801, "Content modified"));
      return;
    }
    if (refuseQueuedJob(message)) {
      return;
    }
    if (waitsForCompile(method)) {
      DestinationQueue combined = workerQueue();
      if (combined.holding(message) > bound) {
        stop(worker, Reason.OVERFLOW, message.request().stream().toList());
        return;
      }
      combined.replacedEntry(message).ifPresent(this::removeWorkerEntry);
      held.add(new Held(message, changes));
      if (method.equals("ae/job/start")) {
        message.request().ifPresent(starts::add);
      }
      // A request starts the compile process needed to settle the changes it waits for.
      if (compile.child == null && message.request().isPresent()) {
        startCompile();
      }
      return;
    }
    toWorker(message, QueueStatus.NEW);
  }

  /// A worker request cannot pass queued work or use a compile that has yet to settle.
  private boolean waitsForCompile(String method) {
    return !held.isEmpty()
        || replaying
        || (settled < changes
            && (blocked != null
                || resynchronizing()
                || method.equals("ae/tool/commit")
                || method.equals("ae/tool/gesture")
                || method.equals("ae/job/result")));
  }

  /// Hands on each held message for the worker whose changes have settled, in the order they came.
  private void release() {
    while (phase != Phase.ENDED
        && !replaying
        && !held.isEmpty()
        && held.getFirst().after() <= settled) {
      toWorker(held.removeFirst().message(), QueueStatus.HELD);
    }
  }

  /// Whether the open documents wait for their text: the compile process last said so, or a body
  /// that is not JSON, after which they will, has not settled.
  private boolean resynchronizing() {
    return waiting || pendingResynchronizations > 0 || settled < unreadable;
  }

  /// Whether an input changes what a compile reads, so a message for the worker after it waits for
  /// it to settle while a compile is blocked or the documents wait for their text.
  private static boolean changes(Entry entry) {
    return switch (entry) {
      case Starting _, Unparsed _, Activating _ -> true;
      case Relayed relayed ->
          relayed.request().isPresent()
              ? relayed.method().equals(SET_CONTEXT)
              : CHANGES.contains(relayed.method());
    };
  }

  /// Whether an input a stopped compile process had not acted on is handed to the one that takes
  /// its place: a change of a document or of watched files, and a body that is not JSON. A request
  /// is answered by the stop instead, and a cancel or any other notification has nothing left to
  /// act on.
  private static boolean carried(Entry entry) {
    return entry instanceof Unparsed
        || (entry instanceof Relayed relayed
            && relayed.request().isEmpty()
            && CHANGES.contains(relayed.method()));
  }

  /// Puts an entry in the compile queue, starting a compile process for a request when the last one
  /// ended by itself, or ends the process when the entry would overflow its queue.
  private void toCompile(Entry entry) {
    if (compile.child == null && entry.request().isPresent()) {
      startCompile();
    }
    if (compile.queue.bytes() + entry.size() > bound) {
      stop(compile, Reason.OVERFLOW, entry.request().stream().toList());
      return;
    }
    compile.queue.add(entry);
    if (changes(entry)) {
      changes++;
      if (entry instanceof Unparsed && phase == Phase.OPEN) {
        unreadable = changes;
      }
    }
    hand(compile);
  }

  /// Hands a message to the worker queue unless the open documents wait for their text. Starts a
  /// worker when none runs, or ends it when a new message would overflow its queue.
  private void toWorker(Relayed message, QueueStatus status) {
    Optional<JsonValue> id = message.request();
    if (id.isPresent() && resynchronizing()) {
      starts.remove(id.orElseThrow());
      send(Messages.error(id.orElseThrow(), -32801, "Content modified"));
      return;
    }
    if (worker.child == null && !workerStopping) {
      startWorker();
      if (worker.child == null) {
        return;
      }
    }
    if (status == QueueStatus.NEW && worker.queue.holding(message) > bound) {
      stop(worker, Reason.OVERFLOW, message.request().stream().toList());
      return;
    }
    if (status == QueueStatus.HELD) {
      worker.queue.append(message);
    } else {
      worker.queue.add(message);
    }
    if (message.method().equals("ae/job/start")) {
      message.request().ifPresent(starts::add);
    }
    hand(worker);
  }

  /// Refuses a tool message at arrival while a job start is queued.
  private boolean refuseQueuedJob(Relayed message) {
    Optional<JsonValue> id = message.request();
    if (message.method().startsWith("ae/tool/") && (!starts.isEmpty() || !jobs.isEmpty())) {
      // A queued start or running solve keeps tools out until the solve ends.
      if (id.isPresent()) {
        var data =
            jobs.isEmpty()
                ? new JsonObject(Map.of("start", starts.iterator().next()))
                : new JsonObject(Map.of("job", new JsonString(jobs.first())));
        send(Messages.error(id.orElseThrow(), SERVER_ERROR, "Job running", data));
      }
      return true;
    }
    return false;
  }

  /// Combines both parts of the worker's queue for coalescing and byte accounting.
  private DestinationQueue workerQueue() {
    var combined = new DestinationQueue();
    worker.queue.entries().forEach(combined::append);
    held.forEach(item -> combined.append(item.message()));
    return combined;
  }

  private void removeWorkerEntry(Entry entry) {
    worker.queue.remove(entry);
    held.removeIf(item -> item.message() == entry);
  }

  /// A cancel of a queued or held request removes it and answers it; one of a request a child took
  /// goes to the front of that child's queue; any other has no effect.
  private void cancel(byte[] body, ClientProtocol.Notification notification) {
    // An id of a type no request can have is found in no queue, and has no effect.
    Optional<JsonValue> id = new Params(notification.params()).member("id");
    if (id.isEmpty()) {
      return;
    }
    for (Destination destination : List.of(compile, worker)) {
      Optional<Relayed> removed = destination.queue.removeRequest(id.orElseThrow());
      if (removed.isPresent()) {
        unqueued(removed.orElseThrow());
        starts.remove(id.orElseThrow());
        send(Messages.error(id.orElseThrow(), -32800, "Request cancelled"));
        return;
      }
    }
    if (held.removeIf(waiting -> waiting.message().request().equals(id))) {
      starts.remove(id.orElseThrow());
      send(Messages.error(id.orElseThrow(), -32800, "Request cancelled"));
      return;
    }

    for (Destination destination : List.of(compile, worker)) {
      if (destination.taken.containsKey(id.orElseThrow())) {
        Relayed forwarded = Relayed.notification(body, notification);
        if ((destination == worker ? workerQueue().bytes() : destination.queue.bytes())
                + forwarded.size()
            > bound) {
          stop(destination, Reason.OVERFLOW, List.of());
          return;
        }
        destination.queue.addFirst(forwarded);
        hand(destination);
        return;
      }
    }
  }

  /// A cancel removed a request from its queue. A context the process will never act on settles
  /// nothing, so what waits for it waits no longer than the changes that remain.
  private void unqueued(Relayed removed) {
    if (changes(removed)) {
      changes--;
      held.replaceAll(waiting -> new Held(waiting.message(), Math.min(waiting.after(), changes)));
      release();
    }
  }

  /// `exit` writes what waits for the client, ends the children and ends with status 0 after
  /// `shutdown` and 1 otherwise.
  private void exit() {
    if (phase == Phase.ENDED) {
      return;
    }
    int status = phase == Phase.SHUTDOWN ? 0 : 1;
    phase = Phase.ENDED;
    end.complete(new End(status, Drain.WRITE));
  }

  // The children's messages.

  @Override
  public synchronized void received(Child child, Frames.Frame frame) {
    Optional<Destination> from = current(child);
    if (from.isEmpty() || phase == Phase.ENDED) {
      // A message of a process the front has ended: its requests are answered already, and a
      // newer process speaks for the session.
      return;
    }
    Destination destination = from.orElseThrow();
    switch (frame) {
      case Frames.Control control -> report(destination, control.value());
      case Frames.Message message -> relay(destination, message.body());
      case Frames.Oversized oversized -> {
        // The client is answered with an error in its place, so a start it answers starts nothing.
        answered(destination, oversized.id());
        var data = new JsonObject(Map.of("limit", new JsonInteger(bound)));
        send(Messages.error(oversized.id(), SERVER_ERROR, "Response too large", data));
      }
    }
  }

  @Override
  public synchronized void ended(Child child) {
    if (phase != Phase.ENDED) {
      current(child).ifPresent(destination -> stop(destination, Reason.EXITED, List.of()));
    }
  }

  /// The destination whose current child this is, or empty for a child the front has ended.
  private Optional<Destination> current(Child child) {
    if (compile.child == child) {
      return Optional.of(compile);
    }
    return worker.child == child ? Optional.of(worker) : Optional.empty();
  }

  /// What a child reports about itself.
  private void report(Destination destination, JsonObject control) {
    Controls.Report report;
    try {
      report = Controls.report(control);
    } catch (IOException failure) {
      error.println("ae serve: a child process wrote a control it cannot: " + failure.getMessage());
      stop(destination, Reason.EXITED, List.of());
      return;
    }
    switch (report) {
      case Controls.Take _ -> asked(destination);
      case Controls.ToolSession state -> toolSession(destination, state);
      case Controls.ToolCalling calling -> toolCalling(destination, calling.request());
      case Controls.JobRegister job -> registerJob(destination, job.request(), job.job());
      case Controls.JobEnded job -> endedJob(destination, job.job(), job.record());
      case Controls.JobDiscarded job -> discardedJob(destination, job.job());
      case Controls.ToolFailed _ -> toolFailed(destination);
      case Controls.InputResourceFailed _ -> {
        SeedAttempt attempt = destination.seedAttempt;
        if (destination == compile
            && attempt != null
            && sameStarting(attempt, destination.handed)) {
          stopCompile(Reason.RESOURCE, List.of(), null, attempt.versions());
        } else {
          stop(destination, Reason.EXITED, List.of());
        }
      }
      case Controls.Started started -> started(started);
      case Controls.Ended ended -> running.remove(ended.run());
      case Controls.Compiled done -> compiled = done.compile();
      case Controls.Published publication -> recordPublication(publication);
      case Controls.Bound bound ->
          retainBound(
              destination,
              bound.compile(),
              bound.snapshot(),
              bound.retained(),
              CheckpointKind.BOUND);
      case Controls.PrepareBound candidate ->
          retainBound(
              destination,
              candidate.compile(),
              candidate.snapshot(),
              candidate.retained(),
              CheckpointKind.PREPARED);
      case Controls.ResourceFailed failed -> {
        if (destination != compile || failed.compile() <= compiled) {
          stop(destination, Reason.EXITED, List.of());
          return;
        }
        stopCompile(Reason.RESOURCE, List.of(), null, failed.versions());
      }
      case Controls.Resynchronization resync -> {
        waiting = resync.waiting();
        resynchronization();
      }
      case Controls.ResynchronizationTaken resync -> {
        pendingResynchronizations--;
        resynchronizationAcknowledged = true;
        waiting = resync.waiting();
        resynchronization();
      }
      case Controls.Buffer buffer -> {
        buffers.put(buffer.path(), buffer);
        accepted(buffer.path());
      }
      case Controls.Closed closed -> {
        buffers.remove(closed.path());
        accepted(closed.path());
      }
      case Controls.Context accepted -> context = accepted.value();
      case Controls.Unblocked _ -> {
        blocked = null;
        retainedVersion++;
      }
    }
  }

  /// Keeps the published paths for compile restarts and updates the syntax state workers read.
  private void recordPublication(Controls.Published publication) {
    if (publication.diagnostics()) {
      published.add(publication.path());
    } else {
      published.remove(publication.path());
    }
    if (publication.syntax()) syntax.add(publication.path());
    else syntax.remove(publication.path());
    retainedVersion++;
  }

  /// Only a worker executing a tool request can report a tool failure.
  private void toolFailed(Destination destination) {
    if (destination == worker
        && !destination.asked
        && destination.handed instanceof Relayed request
        && request.method().startsWith("ae/tool/")) {
      stopWorker(Reason.TOOL_FAILURE, List.of());
    } else {
      stop(destination, Reason.EXITED, List.of());
    }
  }

  /// A prepared checkpoint advances the compile number only after its generation is validated.
  private void retainBound(
      Destination destination, int number, String snapshot, JsonObject value, CheckpointKind kind) {
    BoundSnapshot checkpoint;
    try {
      checkpoint = CheckpointCodec.read(value);
      if (destination != compile
          || !checkpoint.id().equals(snapshot)
          || checkpoint.compile().filter(generation -> generation != number).isPresent()
          || (kind == CheckpointKind.PREPARED
              && (checkpoint.compile().isEmpty() || number <= compiled))) {
        throw new IllegalStateException("bound checkpoint does not match its report");
      }
    } catch (IllegalArgumentException | IllegalStateException failure) {
      error.println(
          "ae serve: a child process wrote an invalid checkpoint: " + failure.getMessage());
      stop(destination, Reason.EXITED, List.of());
      return;
    }
    retained = snapshot;
    retainedSnapshot = value;
    retainedLoad = registeredLoad(checkpoint);
    retainedVersion++;
    retireChangedWorker();
    if (kind == CheckpointKind.PREPARED) {
      compiled = number;
      Child child = destination.child;
      if (child != null) {
        child.send(List.of(new Outbound.Control(Controls.boundAck(number, snapshot))), this);
      }
    }
  }

  /// Marks changed buffers for the worker and settles resynchronization of this path.
  private void accepted(String path) {
    retainedVersion++;
    if (awaiting.remove(path) && awaiting.isEmpty()) {
      waiting = false;
    }
  }

  /// Records the documents that must supply text after a resynchronization starts.
  private void resynchronization() {
    awaiting.clear();
    if (waiting) {
      awaiting.addAll(buffers.keySet());
    }
  }

  /// A child asked for its next input, so it has acted on the one it was last handed, and every
  /// report that input caused has arrived before the ask.
  private void asked(Destination destination) {
    Entry last = destination.handed;
    destination.handed = null;
    if (destination.seedAttempt != null && sameStarting(destination.seedAttempt, last)) {
      destination.seedAttempt = null;
    }
    destination.asked = true;
    if (destination == worker) {
      retireChangedWorker();
    }
    if (destination == compile && last != null && changes(last)) {
      settled++;
    }
    if (destination == compile && last instanceof Activating) {
      replaying = false;
    }
    hand(destination);
    if (destination == compile) {
      release();
    }
  }

  /// A compile started, and the clock of the limit with it.
  private void started(Controls.Started started) {
    running.put(started.run(), new Run(started.versions(), started.identity()));
    Child child = compile.child;
    timers.after(Duration.ofSeconds(options.compileLimit()), () -> pastLimit(child, started.run()));
  }

  /// Ends the compile process if the compile its clock was started for is still running in it.
  private synchronized void pastLimit(@Nullable Child child, int run) {
    Run stuck = running.get(run);
    if (phase != Phase.ENDED && child != null && compile.child == child && stuck != null) {
      stopCompile(Reason.TIME_LIMIT, List.of(), stuck);
    }
  }

  /// A message for the client: a response answers the request its child took, and a notification
  /// takes the place of the unsent one of its key.
  private void relay(Destination destination, byte[] body) {
    Optional<Messages.Sent> sent = Messages.sent(body);
    if (sent.isEmpty()) {
      error.println(
          "ae serve: a child process wrote a message that is neither a response nor a"
              + " notification");
      Reason reason =
          destination == worker
                  && destination.handed instanceof Relayed request
                  && request.method().startsWith("ae/tool/")
              ? Reason.TOOL_FAILURE
              : Reason.EXITED;
      stop(destination, reason, List.of());
      return;
    }
    if (destination == worker && !ToolOverlay.valid(sent.orElseThrow())) {
      stopWorker(Reason.TOOL_FAILURE, List.of());
      return;
    }
    switch (sent.orElseThrow()) {
      case Messages.Response response -> {
        answered(destination, response.id());
        client(body);
      }
      case Messages.Notice notice ->
          Coalescing.key(notice).ifPresentOrElse(key -> replace(body, key), () -> client(body));
    }
  }

  /// Records the worker's lifecycle before its potentially oversized response.
  private void toolSession(Destination destination, Controls.ToolSession state) {
    if (destination != worker
        || destination.asked
        || !(destination.handed instanceof Relayed request)
        || request.request().filter(destination.taken::containsKey).isEmpty()) {
      stop(destination, Reason.EXITED, List.of());
      return;
    }
    if (state.session().isEmpty()) {
      String session = toolSession;
      if (session == null
          || !(request.method().equals("ae/tool/commit")
              || request.method().equals("ae/tool/cancel"))
          || request.session().filter(session::equals).isEmpty()) {
        stop(destination, Reason.EXITED, List.of());
      } else {
        toolSession = null;
      }
      return;
    }
    String id = state.session().orElseThrow();
    if (!(request.method().equals("ae/tool/begin") || request.method().equals("ae/tool/scratch"))
        || toolSession != null
        || toolSessions == Long.MAX_VALUE
        || !id.equals(Long.toString(toolSessions + 1))) {
      stop(destination, Reason.EXITED, List.of());
      return;
    }
    toolSessions++;
    toolSession = id;
    retainedVersion++;
  }

  /// A request a child took is answered. A start answered with an error holds no tool request back;
  /// one answered with its job holds them until the job ends.
  private void answered(Destination destination, JsonValue id) {
    destination.taken.remove(id);
    destination.calling.remove(id);
    if (destination == worker) {
      starts.remove(id);
      retireChangedWorker();
    }
  }

  /// Starts the tool clock only once its request begins execution in the worker.
  private void toolCalling(Destination destination, JsonValue id) {
    Relayed request = destination.taken.get(id);
    Child child = destination.child;
    if (destination != worker
        || child == null
        || request == null
        || !request.method().startsWith("ae/tool/")
        || !destination.calling.add(id)) {
      stop(destination, Reason.EXITED, List.of());
      return;
    }
    timers.after(UNRESPONSIVE, () -> overdue(child, request, Reason.UNRESPONSIVE));
  }

  /// Records a worker's job before acknowledging permission to create its directory.
  private void registerJob(Destination destination, JsonValue requestId, String job) {
    JobLedger ledger = jobLedger;
    Relayed request = destination.taken.get(requestId);
    Child child = destination.child;
    if (destination != worker
        || ledger == null
        || child == null
        || !starts.contains(requestId)
        || request == null
        || !request.method().equals("ae/job/start")
        || registration != null
        || jobs.contains(job)
        || !job.matches("[0-9a-f]{64}")) {
      stop(destination, Reason.EXITED, List.of());
      return;
    }
    var settled = new CompletableFuture<Void>();
    var pending = new Registration(child, request, job, settled);
    registration = pending;
    Thread.ofVirtual().start(() -> appendJob(ledger, pending));
  }

  /// Appends without holding the monitor, then acknowledges only the original outstanding request.
  private void appendJob(JobLedger ledger, Registration pending) {
    try {
      jobStorage.append(ledger, pending.job());
      synchronized (this) {
        if (pending.equals(registration)) {
          if (worker.child == pending.child() && phase != Phase.ENDED) acknowledgeJob(pending);
          registration = null;
        }
      }
      pending.settled().complete(null);
    } catch (IOException failure) {
      failed(failure);
      pending.settled().completeExceptionally(failure);
    }
  }

  /// A reused client id cannot authorize the job reserved for the previous request object.
  private void acknowledgeJob(Registration pending) {
    JsonValue id = pending.request().request().orElseThrow();
    if (worker.taken.get(id) != pending.request() || !starts.contains(id)) {
      stopWorker(Reason.EXITED, List.of());
      return;
    }
    if (completedJobs.remove(pending.job()) != null) retainedVersion++;
    jobs.add(pending.job());
    pending.child().send(List.of(new Outbound.Control(Controls.jobAck(pending.job()))), this);
  }

  /// Releases the tool barrier when a registered solve has actually ended.
  private void endedJob(Destination destination, String job, JsonObject record) {
    if (destination != worker || !jobs.remove(job)) {
      stop(destination, Reason.EXITED, List.of());
      return;
    }
    completedJobs.put(job, record);
    retainedVersion++;
  }

  /// Forgets a completed job only after the worker removes its directory.
  private void discardedJob(Destination destination, String job) {
    if (destination != worker || completedJobs.remove(job) == null) {
      stop(destination, Reason.EXITED, List.of());
      return;
    }
    retainedVersion++;
  }

  // Handing children their inputs.

  /// Hands a child that asked its next input, if its queue holds one. A worker hears the retained
  /// snapshot and whether a compile is blocked first when either changed since it last heard them.
  private void hand(Destination destination) {
    Child child = destination.child;
    if (child == null || !destination.asked) {
      return;
    }
    Optional<Entry> next = destination.queue.poll();
    if (next.isEmpty()) {
      return;
    }

    destination.asked = false;
    var frames = new ArrayList<Outbound>();
    Entry entry = next.orElseThrow();
    if (destination == worker && destination.heard != retainedVersion) {
      addWorkerState(frames);
    }
    destination.handed = entry;
    if (destination == compile && entry instanceof Unparsed) {
      resynchronizationAcknowledged = false;
    }
    frames.add(entry.outbound());
    if (entry instanceof Relayed relayed && relayed.request().isPresent()) {
      destination.taken.put(relayed.request().orElseThrow(), relayed);
      watch(destination, child, relayed);
    }
    child.send(List.copyOf(frames), this);
  }

  /// Places retained state ahead of the first worker input that can observe its new version.
  private void addWorkerState(List<Outbound> frames) {
    worker.heard = retainedVersion;
    var current =
        new Delivery.Current(
            begin == null ? JsonNull.NULL : begin.params(),
            buffers.values().stream().map(Controls.Buffer::value).toList(),
            List.copyOf(syntax));
    Delivery.Load load = retainedLoad;
    Optional<Delivery.Load> delivered =
        load == null
            ? Optional.empty()
            : Optional.of(
                new Delivery.Load(
                    load.fingerprints(),
                    load.uses(),
                    load.kinds(),
                    Optional.ofNullable(retainedSnapshot),
                    toolSessions,
                    current,
                    jobLedger == null ? 0 : jobLedger.number()));
    var heard = new Delivery.Retained(Optional.ofNullable(retained), blocked != null, delivered);
    if (load != null && toolSession == null) {
      workerLoad = load.fingerprints();
    }
    frames.add(new Outbound.Control(Controls.retained(heard)));
    if (!completedJobs.isEmpty() || worker.heardCompleted) {
      frames.add(new Outbound.Control(Controls.completedJobs(new JsonObject(completedJobs))));
      worker.heardCompleted = !completedJobs.isEmpty();
    }
  }

  /// Starts the clock of a worker's call: 30 seconds for a tool request and 10 for a job's cancel,
  /// from when the worker takes it.
  private void watch(Destination destination, Child child, Relayed request) {
    if (destination != worker) {
      return;
    }
    if (request.method().equals("ae/job/cancel")) {
      timers.after(CANCEL_TIMEOUT, () -> overdue(child, request, Reason.CANCEL_TIMEOUT));
    }
  }

  /// Ends the worker if the session is live and it still holds the timed request.
  private synchronized void overdue(Child child, Relayed request, Reason reason) {
    JsonValue id = request.request().orElseThrow();
    if (phase != Phase.ENDED && worker.child == child && worker.taken.get(id) == request) {
      stop(worker, reason, List.of());
    }
  }

  // Ending and starting children.

  /// Ends a destination's child, for a compile process with no compile past its limit.
  private void stop(Destination destination, Reason reason, List<JsonValue> overflowed) {
    if (destination == compile) {
      stopCompile(reason, overflowed, null);
    } else {
      stopWorker(reason, overflowed);
    }
  }

  /// Ends the compile process: every request it took and every request in its queue, and the
  /// request that overflowed the queue when one did, is answered with the reason, and the client is
  /// told why, with the versions of the compile that was stopped, of the latest running, or of the
  /// buffers the overflow kept from compiling. After an overflow the client is asked for the text
  /// of its documents again, since a change that overflowed is lost. The changes the process had
  /// not acted on go to the process that takes its place, after its seed: one that ran past the
  /// limit or overflowed is replaced at once, and one that ended by itself by the next request for
  /// it. A compile past the limit blocks the identity of its inputs. A process that ends before the
  /// session is initialized ends unannounced: a server sends no notification before its answer to
  /// `initialize`, and no request or document of the client's waited on it.
  private void stopCompile(Reason reason, List<JsonValue> overflowed, @Nullable Run stuck) {
    stopCompile(reason, overflowed, stuck, null);
  }

  /// Stops a compile with captured versions when the failed checkpoint supplied them.
  private void stopCompile(
      Reason reason,
      List<JsonValue> overflowed,
      @Nullable Run stuck,
      @Nullable JsonObject captured) {
    List<Entry> kept = unsettled();
    long keptResynchronizations = kept.stream().filter(Unparsed.class::isInstance).count();
    for (long i = keptResynchronizations; i < pendingResynchronizations; i++) {
      kept.add(new Unparsed(0));
    }
    var answered = new ArrayList<JsonValue>(compile.taken.keySet());
    kept.stream().flatMap(entry -> entry.request().stream()).forEach(answered::add);
    answered.addAll(overflowed);
    retireCompile();

    answer(answered, COMPILE_STOPPED, reason);
    JsonObject versions =
        captured != null ? captured : stuck != null ? stuck.versions() : stoppedVersions();
    running.clear();
    announce(reason, versions);
    if (stuck != null) {
      blocked = stuck.identity().orElse(null);
      retainedVersion++;
    }

    var carried = new ArrayList<>(kept.stream().filter(Router::carried).toList());
    if (reason == Reason.OVERFLOW) {
      carried.add(new Unparsed(0));
      pendingResynchronizations++;
    }
    // An earlier worker message need not wait for a replacement when only the old start and
    // activation barriers were left. A new message still waits for the new activation barrier.
    if (carried.isEmpty() && (reason == Reason.EXITED || reason == Reason.RESOURCE)) {
      replaying = false;
      handOn(carried);
      release();
    }
    if (phase == Phase.OPEN) {
      carried.add(new Activating());
      replaying = true;
    }
    handOn(carried);
    if (reason != Reason.EXITED && reason != Reason.RESOURCE) {
      startCompile();
    }
    // With nothing left to settle, what waited for the ended process goes on now; no process may
    // start to ask for it.
    release();
  }

  /// Keeps a stopped compile in shutdown's ownership while its replacement can start immediately.
  private void retireCompile() {
    Child child = compile.child;
    end(compile);
    if (child == null) return;
    // Keep failed waits visible to shutdown alongside the still-running processes.
    retiredCompiles.removeIf(exit -> exit.isDone() && !exit.isCompletedExceptionally());
    retiredCompiles.add(child.exited());
  }

  /// What the compile process had not acted on, first to last: the input it was handed and had not
  /// asked past, which may or may not have been acted on, and then its queue. A change of a
  /// document is refused when the seed already holds it, so the handed one can go to the next
  /// process again.
  private List<Entry> unsettled() {
    var unsettled = new ArrayList<Entry>();
    if (compile.handed != null
        && carried(compile.handed)
        && !(compile.handed instanceof Unparsed && resynchronizationAcknowledged)) {
      unsettled.add(compile.handed);
    }
    unsettled.addAll(compile.queue.drain());
    return unsettled;
  }

  /// Ends a destination's child and forgets what it took, asked for and was handed.
  private void end(Destination destination) {
    Child child = destination.child;
    if (child != null) {
      child.end();
    }
    destination.child = null;
    destination.heardCompleted = false;
    destination.asked = false;
    destination.handed = null;
    destination.seedAttempt = null;
    destination.taken.clear();
    destination.calling.clear();
    destination.queue.clear();
    if (destination == worker) {
      workerLoad = null;
      toolSession = null;
    }
  }

  /// Retires an idle worker whose registered load changed, leaving queued requests for its
  /// successor.
  private void retireChangedWorker() {
    Child child = worker.child;
    if (child == null
        || !worker.asked
        || !worker.taken.isEmpty()
        || toolSession != null
        || !starts.isEmpty()
        || !jobs.isEmpty()
        || workerLoad == null
        || retainedLoad == null
        || workerLoad.equals(retainedLoad.fingerprints())) {
      return;
    }
    child.end();
    worker.child = null;
    worker.asked = false;
    workerLoad = null;
    awaitWorkerExit(child, () -> workerExited(null));
  }

  /// A legacy checkpoint may not have captured a registered load.
  private static Delivery.@Nullable Load registeredLoad(BoundSnapshot checkpoint) {
    var registered = checkpoint.registeredLoad();
    if (registered.isEmpty()) {
      return null;
    }
    var load = registered.orElseThrow();
    List<Delivery.Kind> kinds =
        checkpoint.metadata().orElseThrow().kinds().stream().map(Delivery.Kind::of).toList();
    return new Delivery.Load(load.fingerprints(), load.uses(), kinds);
  }

  /// Answers each request with the error of a stopped process and the reason.
  private void answer(List<JsonValue> requests, String message, Reason reason) {
    var data = new JsonObject(Map.of("reason", new JsonString(reason.word())));
    for (JsonValue id : requests) {
      send(Messages.error(id, SERVER_ERROR, message, data));
    }
  }

  /// The versions of the latest compile still running, or else of the buffers the compile process
  /// last accepted, which a compile that the stop kept from starting would have compiled.
  private JsonObject stoppedVersions() {
    if (!running.isEmpty()) {
      return running.lastEntry().getValue().versions();
    }
    return bufferVersions();
  }

  private JsonObject bufferVersions() {
    var versions = new TreeMap<String, JsonValue>(CodePointOrder.INSTANCE);
    buffers.forEach((path, buffer) -> versions.put(path, new JsonInteger(buffer.version())));
    return new JsonObject(versions);
  }

  /// Each current child has at most one starting entry, which is not carried across a stop.
  private static boolean sameStarting(SeedAttempt attempt, @Nullable Entry entry) {
    return attempt.starting().equals(entry);
  }

  /// Tells the client why the compile process ended, and after an overflow asks for the text of its
  /// documents again.
  private void announce(Reason reason, JsonObject versions) {
    if (phase == Phase.NEW) {
      return;
    }
    var params =
        new JsonObject(
            Map.of(
                "reason", new JsonString(reason.word()),
                "seconds", new JsonInteger(options.compileLimit()),
                "versions", versions));
    send(Messages.notification("ae/compile/stopped", params));
    if (reason == Reason.OVERFLOW) {
      send(Messages.notification("ae/resync"));
    }
  }

  /// Queues the changes a stopped process had not acted on for the next one, all of them unsettled.
  private void handOn(List<Entry> kept) {
    kept.forEach(compile.queue::add);
    changes = settled + kept.size();
    unreadable = settled;
    if (kept.stream().anyMatch(Unparsed.class::isInstance)) {
      unreadable = changes;
    }
    waitForAll();
  }

  /// Makes every held message wait for every change now queued for the compile process. The order
  /// of those changes against the held messages was lost when they moved, and waiting longer only
  /// holds a message back, never lets one by early.
  private void waitForAll() {
    held.replaceAll(waiting -> new Held(waiting.message(), changes));
  }

  /// Ends the worker: every request it took and every request in its queue, and the request that
  /// overflowed the queue when one did, is answered with the reason, and the client is told why. A
  /// start it held is answered, so no tool request waits behind it any longer.
  private void stopWorker(Reason reason, List<JsonValue> overflowed) {
    List<JsonValue> answered = clearWorkerRequests(overflowed);
    if (workerStopping) {
      answer(answered, WORKER_STOPPED, reason);
      return;
    }
    List<JsonValue> sessions =
        toolSession == null ? List.of() : List.of(new JsonString(toolSession));
    Child child = worker.child;
    List<String> stopped = List.copyOf(jobs);
    List<JsonValue> stoppedJobs = stopped.stream().<JsonValue>map(JsonString::new).toList();
    end(worker);
    jobs.clear();

    answer(answered, WORKER_STOPPED, reason);
    var params =
        new JsonObject(
            Map.of(
                "reason", new JsonString(reason.word()),
                "sessions", new JsonArray(sessions),
                "jobs", new JsonArray(stoppedJobs)));
    if (child == null) {
      send(Messages.notification("ae/worker/stopped", params));
      return;
    }
    awaitWorkerExit(child, () -> cleanupStopped(stopped, params));
  }

  /// Collects errors in delivery order and drops queued work from the stopped generation.
  private List<JsonValue> clearWorkerRequests(List<JsonValue> overflowed) {
    var answered = new ArrayList<JsonValue>(worker.taken.keySet());
    answered.addAll(worker.queue.requests());
    held.stream().flatMap(item -> item.message().request().stream()).forEach(answered::add);
    answered.addAll(overflowed);
    worker.queue.clear();
    held.clear();
    starts.clear();
    return answered;
  }

  /// Both the process and its last ledger append must be done before a replacement can start.
  /// Completion runs off the monitor even when the process has already exited.
  private void awaitWorkerExit(Child child, Runnable afterExit) {
    workerStopping = true;
    Registration pending = registration;
    CompletableFuture<Void> exited = child.exited();
    if (pending != null) exited = CompletableFuture.allOf(exited, pending.settled());
    stoppedWorker =
        exited
            .thenRunAsync(afterExit)
            .whenComplete((_, failure) -> {
              if (failure instanceof CompletionException completion
                  && completion.getCause() instanceof IOException io) {
                failed(io);
              } else if (failure != null) {
                failed(new IOException("worker exit failed", failure));
              }
            });
  }

  /// Cleans a stopped generation after its process exits, then releases the replacement fence.
  private void cleanupStopped(List<String> stopped, JsonObject params) {
    JobLedger ledger = jobLedger;
    if (ledger != null) {
      try {
        for (String job : stopped) jobStorage.remove(ledger, job);
      } catch (IOException failure) {
        throw new CompletionException(failure);
      }
    }
    workerExited(params);
  }

  /// A changed load retires its worker quietly. A stop announces after cleanup and before launch.
  private synchronized void workerExited(@Nullable JsonObject params) {
    workerStopping = false;
    if (phase == Phase.ENDED) return;
    if (params != null) send(Messages.notification("ae/worker/stopped", params));
    if (phase != Phase.ENDED && !worker.queue.entries().isEmpty()) {
      startWorker();
      hand(worker);
    }
  }

  private void startWorker() {
    worker.child = launch(Launcher.Role.WORKER);
    worker.heard = -1;
    worker.heardCompleted = false;
  }

  /// Starts a compile process and, once the session has begun, begins its session first, seeded
  /// with what the ended one reported.
  private void startCompile() {
    compile.child = launch(Launcher.Role.COMPILE);
    Delivery.Begin begun = begin;
    if (compile.child != null && begun != null) {
      var seeded = new Delivery.Begin(begun.params(), begun.initialized(), seed());
      var starting = new Starting(seeded);
      compile.seedAttempt = new SeedAttempt(starting, bufferVersions());
      compile.queue.addFirst(starting);
      changes++;
      // The start goes ahead of every change not yet settled, a body that is not JSON among them.
      if (unreadable > settled) {
        unreadable++;
      }
      waitForAll();
    }
  }

  /// What a compile process that takes the place of an ended one starts from.
  private JsonObject seed() {
    var members = new TreeMap<String, JsonValue>(CodePointOrder.INSTANCE);
    members.put("awaiting", strings(awaiting));
    members.put("blocked", blocked == null ? JsonNull.NULL : new JsonString(blocked));
    members.put(
        "buffers",
        new JsonArray(buffers.values().stream().<JsonValue>map(Controls.Buffer::value).toList()));

    members.put("compile", new JsonInteger(compiled));
    members.put("context", context == null ? JsonNull.NULL : context);
    members.put("published", strings(published));
    members.put("retained", retainedSnapshot == null ? JsonNull.NULL : retainedSnapshot);
    return new JsonObject(members);
  }

  private static JsonArray strings(Set<String> values) {
    return new JsonArray(values.stream().<JsonValue>map(JsonString::new).toList());
  }

  /// Starts a child, or ends the session when no child can be started.
  private @Nullable Child launch(Launcher.Role role) {
    try {
      return Child.start(launcher, role, bound, this);
    } catch (IOException failure) {
      failed(failure);
      return null;
    }
  }

  // Writing to the client.

  private void send(JsonObject message) {
    client(Messages.bytes(message));
  }

  /// Puts a message in the client queue.
  private void client(byte[] body) {
    client.add(body);
    stalledPastBound();
  }

  /// Puts a message in the client queue in place of the unsent one of its key.
  private void replace(byte[] body, String key) {
    client.replace(body, key);
    stalledPastBound();
  }

  /// Ends a session whose client has stopped reading once what it has not read passes the bound.
  private void stalledPastBound() {
    if (client.stalled() && client.unread() > bound) {
      disconnect();
    }
  }

  /// Watches a part of a message the writer is writing: if the client has read nothing 30 seconds
  /// later, it has stalled. Once the session has ended there is nothing to watch, and the timers'
  /// scheduler is shut down: a writer that a client unblocks after a give-up sets no timer.
  synchronized void writing(long progress) {
    if (phase != Phase.ENDED) {
      timers.after(STALL, () -> stallCheck(progress));
    }
  }

  private synchronized void stallCheck(long progress) {
    if (client.stallSince(progress) && client.unread() > bound) {
      disconnect();
    }
  }

  /// Ends a session whose client has read nothing for 30 seconds while more than the bound waited
  /// for it.
  private void disconnect() {
    if (phase == Phase.ENDED) {
      return;
    }
    phase = Phase.ENDED;
    error.println(
        "ae serve: ended the session, since the client read nothing for 30 seconds while more than "
            + bound
            + " bytes waited for it");
    end.complete(new End(1, Drain.DROP));
  }
}
