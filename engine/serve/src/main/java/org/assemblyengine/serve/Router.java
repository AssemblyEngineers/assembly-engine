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
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.serve.RetainedPublication.CheckpointKind;
import org.assemblyengine.workspace.KeptErrors;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/// Routes client messages and supervises the compile and worker processes. Captures accepted
/// compile state for a replacement and keeps worker resources fenced until their owner exits.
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
  private static final Logger LOG = LoggerFactory.getLogger(Router.class);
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

  /// A destination's delivery queue and its current connection to a child.
  private static final class Destination {
    private final Launcher.Role role;
    private final DestinationQueue queue = new DestinationQueue();
    private final Map<Relayed, RoutedRequests.Request> cancels = new LinkedHashMap<>();
    private @Nullable Child child;
    // The child asked for its next input and the queue had none.
    private boolean asked;
    // The input the child was last handed, until it asks for the next.
    private @Nullable Entry handed;
    private @Nullable SeedAttempt seedAttempt;
    private @Nullable WorkerPublication heard;
    private boolean heardCompleted;

    private Destination(Launcher.Role role) {
      this.role = role;
    }

    /// A forwarded cancel has queue priority only while its original request has reply ownership.
    private void queueCancel(Relayed cancel, RoutedRequests.Request request) {
      cancels.put(cancel, request);
      queue.addFirst(cancel);
    }

    /// Unsent cancellations no longer count toward the bound once their request is answered.
    private void removeCancels(RoutedRequests.Request request) {
      var iterator = cancels.entrySet().iterator();
      while (iterator.hasNext()) {
        var cancel = iterator.next();
        if (cancel.getValue() == request) {
          queue.remove(cancel.getKey());
          iterator.remove();
        }
      }
    }

    private void clearQueue() {
      queue.clear();
      cancels.clear();
    }

    /// Discards all delivery state so a new child must ask for its own first input.
    private void forgetDelivery() {
      clearQueue();
      asked = false;
      handed = null;
      seedAttempt = null;
      heardCompleted = false;
    }
  }

  /// A compile that started and has not ended: the versions of the buffers it compiles and the
  /// identity of its inputs, when the process could read them.
  private record Run(JsonObject versions, Optional<String> identity) {}

  /// The replacement input and the versions captured with its seed.
  private record SeedAttempt(Starting starting, JsonObject versions) {}

  /// The revisions that determine which retained state must precede the worker's next input.
  private record WorkerPublication(long retained, long toolSessions, long completedJobs) {}

  /// A message for the worker that waits for the changes the client sent before it to settle, which
  /// they have once `settled` reaches `after`.
  private record Held(Relayed message, long after) {}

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

  private final ClientProtocol protocol;
  private final Launcher launcher;
  private final Timers timers;
  private final ClientQueue client;
  private final PrintStream error;
  private final long bound;
  private final Destination compile = new Destination(Launcher.Role.COMPILE);
  private final Destination worker = new Destination(Launcher.Role.WORKER);
  private final RoutedRequests requests = new RoutedRequests();
  private final WorkerJobState jobs;
  private @Nullable ClientHandshake handshake;
  private @Nullable JobLedger clientLedger;
  private final RetainedPublication publication = new RetainedPublication();
  // The compiles that have started and not ended, by their run.
  private final NavigableMap<Integer, Run> running = new TreeMap<>();
  private final List<Held> held = new ArrayList<>();
  private final CompletableFuture<End> end = new CompletableFuture<>();
  // Replacement can start before a retired compile exits, but shutdown still owns that process.
  private final Set<CompletableFuture<Void>> retiredCompiles = new LinkedHashSet<>();
  private CompletableFuture<Void> stoppedWorker = CompletableFuture.completedFuture(null);
  private @Nullable CompletableFuture<Void> finishing;
  private boolean workerStopping;
  private Phase phase = Phase.NEW;
  // Exit closes admission before the writer is done. The final write still needs a deadline.
  private boolean draining;
  private Delivery.@Nullable Begin begin;
  private ServeOptions options = new ServeOptions(ServeOptions.DEFAULT_LIMIT);
  private @Nullable Map<String, String> workerLoad;
  // A worker with a live tool session keeps its loaded part until that session ends.
  private @Nullable String toolSession;
  private long toolSessions;
  private int pendingResynchronizations;
  // The acknowledgment belongs to compile.handed until the next take or detachment.
  private boolean resynchronizationAcknowledged;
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
    jobs = new WorkerJobState(jobLedger, jobStorage);
  }

  /// Starts the compile process, which waits for the session to begin.
  synchronized void start() {
    startCompile();
  }

  /// A world session cannot launch a compiler, recover or create its ledger until initialize.
  synchronized void expectHandshake(ClientHandshake selected) {
    handshake = selected;
  }

  /// Close the ledger after finishAsync has waited for all outstanding job operations.
  synchronized void closeClientLedger() throws IOException {
    if (clientLedger != null) clientLedger.close();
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
    closeSession();
    end.completeExceptionally(failure);
  }

  /// Ends both child processes.
  void finish() {
    finishAsync().join();
  }

  /// Ends the current children and waits for all current and retired processes and job cleanup.
  synchronized CompletableFuture<Void> finishAsync() {
    if (finishing != null) return finishing;
    draining = false;
    closeSession();
    var exits = new ArrayList<>(retiredCompiles);
    exits.add(stoppedWorker);
    var registration = jobs.registration();
    if (registration != null) exits.add(registration);
    Child compiler = end(compile);
    Child author = end(worker);
    if (compiler != null) exits.add(compiler.exited());
    if (author != null) exits.add(author.exited());
    var result = CompletableFuture.allOf(exits.toArray(CompletableFuture[]::new));
    finishing = result;
    return result;
  }

  // The client's messages.

  /// Answers a body that is not JSON and tells the compile process to wait for fresh buffer text.
  private void unreadable(byte[] body) {
    LOG.warn("refused a message that is not JSON");
    send(Messages.error(JsonNull.NULL, -32700, "Parse error"));
    send(Messages.notification("ae/resync"));
    if (phase == Phase.ENDED) return;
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
      LOG.warn("refused a request that came before the session started");
      send(Messages.error(id, -32002, "Server not initialized"));
    } else if (request.method().equals("shutdown")) {
      if (requests.find(id) != null) {
        invalidRequest(id);
      } else {
        phase = Phase.SHUTDOWN;
        send(Messages.result(id, JsonNull.NULL));
      }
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
    } else if (phase != Phase.OPEN
        || method.equals("ae/tool/gesture")
        || method.equals("ae/tool/preview-sequence")) {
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
    if (handshake != null) {
      Optional<String> refusal = handshake.refusal(params);
      if (refusal.isPresent()) {
        LOG.warn("refused to start the session: {}", refusal.orElseThrow());
        send(Messages.error(id, -32602, refusal.orElseThrow()));
        return;
      }
    }
    Optional<ServeOptions> serve = params.value().flatMap(ServeOptions::read);
    Optional<JsonObject> result = params.value().flatMap(protocol::initialize);
    if (serve.isEmpty() || result.isEmpty()) {
      LOG.warn("refused to start the session: the parameters are not valid");
      send(Messages.error(id, -32602, "Invalid params"));
      return;
    }

    if (handshake != null && !openClient(handshake)) return;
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

  /// The first accepted initialization owns the ledger until every child has exited.
  private boolean openClient(ClientHandshake selected) {
    try {
      clientLedger = selected.open();
      jobs.attach(clientLedger);
      startCompile();
      return phase != Phase.ENDED;
    } catch (IOException failure) {
      failed(failure);
      return false;
    }
  }

  /// Puts a message in the queue of its destination. A message for the worker waits first while the
  /// open documents wait for their text or a compile is blocked, until every change the client sent
  /// before it has settled.
  private void route(Relayed message) {
    String method = message.method();
    Destination destination =
        method.startsWith("ae/tool/") || method.startsWith("ae/job/") ? worker : compile;
    if (destination == worker && (refuseUnreadyWorker(message) || refuseQueuedJob(message))) {
      return;
    }
    if (!requests.admit(message, destination.role)) {
      invalidRequest(message.request().orElseThrow());
    } else if (destination == compile) {
      toCompile(message);
    } else {
      routeWorker(message);
    }
  }

  private void invalidRequest(JsonValue id) {
    send(Messages.error(id, -32600, "Invalid Request"));
  }

  /// Readiness takes precedence over a job barrier when refusing a worker request.
  private boolean refuseUnreadyWorker(Relayed message) {
    Optional<JsonValue> id = message.request();
    if (id.isEmpty() || !resynchronizing()) return false;
    send(Messages.error(id.orElseThrow(), -32801, "Content modified"));
    return true;
  }

  /// Accounts for held and deliverable inputs against the same worker bound.
  private void routeWorker(Relayed message) {
    if (waitsForCompile(message.method())) {
      DestinationQueue combined = workerQueue();
      if (combined.holding(message) > bound) {
        stopWorker(Reason.OVERFLOW);
        return;
      }
      combined.replacedEntry(message).ifPresent(this::removeWorkerEntry);
      held.add(new Held(message, changes));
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
            && (publication.blocked()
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
    return publication.waitingForText() || pendingResynchronizations > 0 || settled < unreadable;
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
    if (phase == Phase.ENDED) return;
    if (compile.queue.bytes() + entry.size() > bound) {
      stopCompile(Reason.OVERFLOW, null, null);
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
      var request = requests.find(id.orElseThrow());
      if (request == null || request.taken()) {
        throw new IllegalStateException("refusing a worker request outside its queue");
      }
      completeRequest(worker, request);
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
      stopWorker(Reason.OVERFLOW);
      return;
    }
    if (status == QueueStatus.HELD) {
      worker.queue.append(message);
    } else {
      worker.queue.add(message);
    }
    hand(worker);
  }

  /// Refuses a tool message at arrival while a job start is queued.
  private boolean refuseQueuedJob(Relayed message) {
    if (!message.method().startsWith("ae/tool/")) return false;
    Optional<JsonValue> start = requests.firstStart();
    if (start.isEmpty() && !jobs.running()) return false;
    Optional<JsonValue> id = message.request();
    // Name the first queued start until there is a running job to name.
    if (id.isPresent()) {
      var data =
          jobs.running()
              ? new JsonObject(Map.of("job", new JsonString(jobs.firstRunning())))
              : new JsonObject(Map.of("start", start.orElseThrow()));
      send(Messages.error(id.orElseThrow(), SERVER_ERROR, "Job running", data));
    }
    return true;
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
    Optional<JsonValue> id = new Params(notification.params()).member("id");
    if (id.isEmpty()) return;
    var request = requests.find(id.orElseThrow());
    if (request == null) return;
    Destination destination = request.role() == Launcher.Role.COMPILE ? compile : worker;
    if (request.taken()) {
      forwardCancel(destination, request, Relayed.notification(body, notification));
    } else {
      cancelQueued(destination, request);
    }
  }

  /// Counts a cancel against the entire destination, including worker inputs held for compile.
  private void forwardCancel(
      Destination destination, RoutedRequests.Request request, Relayed cancel) {
    long queued = destination == worker ? workerQueue().bytes() : destination.queue.bytes();
    if (queued + cancel.size() > bound) {
      stop(destination, Reason.OVERFLOW);
      return;
    }
    destination.queueCancel(cancel, request);
    hand(destination);
  }

  /// Releases a queued occurrence before any worker inputs it held back can be delivered.
  private void cancelQueued(Destination destination, RoutedRequests.Request request) {
    JsonValue id = request.id();
    long change =
        destination == compile && request.method().equals(SET_CONTEXT) ? queuedChange(id) : 0;
    if (destination.queue.removeRequest(id).isEmpty()
        && !(destination == worker
            && held.removeIf(item -> item.message().request().filter(id::equals).isPresent()))) {
      throw new IllegalStateException("cancelling a request outside its queue");
    }
    completeRequest(destination, request);
    if (change != 0) removeChange(change);
    send(Messages.error(id, -32800, "Request cancelled"));
  }

  /// Only changes at or after a cancelled context move back, including an unreadable input.
  private long queuedChange(JsonValue id) {
    long change = changes;
    for (Entry entry : compile.queue.entries().reversed()) {
      if (entry.request().filter(id::equals).isPresent()) return change;
      if (changes(entry)) change--;
    }
    throw new IllegalStateException("a queued context has no compile change");
  }

  /// Reindexes barriers before releasing work that is now ready.
  private void removeChange(long change) {
    changes--;
    if (unreadable >= change) unreadable--;
    held.replaceAll(
        item -> item.after() < change ? item : new Held(item.message(), item.after() - 1));
    release();
  }

  /// `exit` writes what waits for the client, ends the children and ends with status 0 after
  /// `shutdown` and 1 otherwise.
  private void exit() {
    if (phase == Phase.ENDED) {
      return;
    }
    int status = phase == Phase.SHUTDOWN ? 0 : 1;
    draining = true;
    closeSession();
    end.complete(new End(status, Drain.WRITE));
  }

  /// Ends admission and delivery immediately. The server may still drain client output, and
  /// finishing still waits for children and ledger operations that own resources.
  private void closeSession() {
    if (phase == Phase.ENDED) return;
    phase = Phase.ENDED;
    requests.clear();
    compile.forgetDelivery();
    worker.forgetDelivery();
    held.clear();
    running.clear();
    client.close();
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
      case Frames.Message message -> relay(destination, child, message.body());
      case Frames.Oversized oversized -> oversized(destination, child, oversized.id());
    }
  }

  /// Only the end of a child that still serves the session is told on standard error. The front
  /// detaches a child before it ends one, so a shutdown, restart or cancel stays silent.
  @Override
  public synchronized void ended(Child child) {
    if (phase == Phase.ENDED) return;
    Optional<Destination> from = current(child);
    if (from.isEmpty()) return;
    Destination destination = from.orElseThrow();
    LOG.warn("the {} {}", child.name(destination.role), child.account());
    error.println("ae serve: the " + child.name(destination.role) + " " + child.account());
    stop(destination, Reason.EXITED);
  }

  /// Ends a child that broke a rule of the pipe, after naming it and the rule on standard error.
  /// Only the current child reports, so the destination has one.
  private void broke(Destination destination, String rule) {
    Child child = Objects.requireNonNull(destination.child);
    LOG.warn("ended the {}, which broke a rule: {}", child.name(destination.role), rule);
    error.println(
        "ae serve: ended the " + child.name(destination.role) + ", which broke a rule: " + rule);
    stop(destination, Reason.EXITED);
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
      // The message can quote the control, which an extension in the child can have written.
      LOG.warn("a child process wrote a control it cannot: {}", failure.getClass().getName());
      error.println("ae serve: a child process wrote a control it cannot: " + failure.getMessage());
      stop(destination, Reason.EXITED);
      return;
    }
    if (destination == worker && updatesCompileState(report)) {
      broke(worker, "only a compile process reports " + report.getClass().getSimpleName());
      return;
    }
    switch (report) {
      case Controls.Take _ -> asked(destination);
      case Controls.ToolSession state -> toolSession(destination, state);
      case Controls.ToolCalling calling -> toolCalling(destination, calling.request());
      case Controls.JobRegister job -> registerJob(destination, job.request(), job.job());
      case Controls.JobEnded job -> endedJob(destination, job.job(), job.record());
      case Controls.JobDiscard job -> beginDiscard(destination, job.job());
      case Controls.JobDiscarded job -> discardedJob(destination, job.job());
      case Controls.ToolFailed _ -> toolFailed(destination);
      case Controls.InputResourceFailed _ -> {
        SeedAttempt attempt = destination.seedAttempt;
        if (destination == compile
            && attempt != null
            && sameStarting(attempt, destination.handed)) {
          stopCompile(Reason.RESOURCE, null, attempt.versions());
        } else {
          broke(destination, "an input it cannot represent is not the start it was handed");
        }
      }
      case Controls.Started started -> {
        if (destination == compile) started(started);
      }
      case Controls.Ended ended -> {
        if (destination == compile) running.remove(ended.run());
      }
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
      case Controls.ResourceFailed failed -> resourceFailed(destination, failed);
      case Controls.Compiled done -> compiled(done.compile());
      case Controls.Published diagnostics -> publication.diagnostics(diagnostics);
      case Controls.Resynchronization resync ->
          publication.resynchronization(
              resync.waiting() ? Controls.Waiting.YES : Controls.Waiting.NO);
      case Controls.ResynchronizationTaken taken -> acknowledgeResynchronization(taken);
      case Controls.Buffer buffer -> publication.accepted(buffer);
      case Controls.Closed closed -> publication.closed(closed.path());
      case Controls.Context accepted -> publication.selected(accepted.value());
      case Controls.Unblocked _ -> publication.unblock();
    }
  }

  /// Reports that would update the replacement seed or acknowledge compile input.
  private static boolean updatesCompileState(Controls.Report report) {
    return switch (report) {
      case Controls.Compiled _,
          Controls.Published _,
          Controls.Resynchronization _,
          Controls.ResynchronizationTaken _,
          Controls.Buffer _,
          Controls.Closed _,
          Controls.Context _,
          Controls.Unblocked _ ->
          true;
      case Controls.Take _,
          Controls.Started _,
          Controls.Ended _,
          Controls.Bound _,
          Controls.PrepareBound _,
          Controls.InputResourceFailed _,
          Controls.ResourceFailed _,
          Controls.ToolSession _,
          Controls.ToolCalling _,
          Controls.ToolFailed _,
          Controls.JobRegister _,
          Controls.JobEnded _,
          Controls.JobDiscard _,
          Controls.JobDiscarded _ ->
          false;
    };
  }

  /// A checkpoint encoding failure must name a compile whose number is still available.
  private void resourceFailed(Destination destination, Controls.ResourceFailed failed) {
    if (destination != compile) {
      broke(destination, "only a compile process reports a resource failure");
    } else if (!publication.canPrepare(failed.compile())) {
      broke(
          destination,
          "resource failure of compile " + failed.compile() + " after " + publication.compile());
    } else {
      stopCompile(Reason.RESOURCE, null, failed.versions());
    }
  }

  /// A compile handed to the client cannot come before one handed to it already.
  private void compiled(int number) {
    int last = publication.compile();
    if (!publication.compiled(number)) broke(compile, "compiled " + number + " after " + last);
  }

  /// Only a worker executing a tool request can report a tool failure.
  private void toolFailed(Destination destination) {
    if (destination == worker
        && !destination.asked
        && destination.handed instanceof Relayed request
        && request.method().startsWith("ae/tool/")) {
      stopWorker(Reason.TOOL_FAILURE);
    } else {
      broke(destination, "a tool failure outside a tool request it took");
    }
  }

  /// The committed checkpoint survives even if sending its acknowledgment fails.
  private void retainBound(
      Destination destination, int number, String snapshot, JsonObject value, CheckpointKind kind) {
    try {
      if (destination != compile) {
        throw new IllegalStateException("bound checkpoint does not match its report");
      }
      publication.retain(number, snapshot, value, kind);
    } catch (IllegalArgumentException | IllegalStateException failure) {
      // The message can quote the checkpoint, which holds the design.
      LOG.warn("a child process wrote an invalid checkpoint: {}", failure.getClass().getName());
      error.println(
          "ae serve: a child process wrote an invalid checkpoint: " + failure.getMessage());
      stop(destination, Reason.EXITED);
      return;
    }
    retireChangedWorker();
    Child child = destination.child;
    if (kind == CheckpointKind.PREPARED && child != null) {
      child.send(List.of(new Outbound.Control(Controls.boundAck(number, snapshot))), this);
    }
  }

  /// Only the unreadable input currently handed to the compiler can consume a pending obligation.
  private void acknowledgeResynchronization(Controls.ResynchronizationTaken taken) {
    if (!(compile.handed instanceof Unparsed)) {
      broke(compile, "a resynchronization taken while it was handed no unreadable input");
      return;
    }
    if (resynchronizationAcknowledged || pendingResynchronizations <= 0) {
      broke(
          compile,
          "a resynchronization taken "
              + (resynchronizationAcknowledged ? "twice for one input" : "with none pending"));
      return;
    }
    pendingResynchronizations--;
    resynchronizationAcknowledged = true;
    publication.resynchronization(taken.waiting() ? Controls.Waiting.YES : Controls.Waiting.NO);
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
    if (destination == compile) resynchronizationAcknowledged = false;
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
      stopCompile(Reason.TIME_LIMIT, stuck, null);
    }
  }

  /// A message for the client: a response answers the request its child took, and a notification
  /// takes the place of the unsent one of its key.
  private void relay(Destination destination, Child child, byte[] body) {
    Optional<Messages.Sent> sent = Messages.sent(body);
    if (sent.isEmpty()) {
      LOG.warn("a child process wrote a message that is neither a response nor a notification");
      error.println(
          "ae serve: a child process wrote a message that is neither a response nor a"
              + " notification");
      Reason reason =
          destination == worker
                  && destination.handed instanceof Relayed request
                  && request.method().startsWith("ae/tool/")
              ? Reason.TOOL_FAILURE
              : Reason.EXITED;
      stop(destination, reason);
      return;
    }
    switch (sent.orElseThrow()) {
      case Messages.Response response -> reply(destination, child, response, body);
      case Messages.Notice notice -> {
        if (validWorkerMessage(destination, notice)) {
          Coalescing.key(notice).ifPresentOrElse(key -> replace(body, key), () -> client(body));
        }
      }
    }
  }

  /// Preserves relay for a child reply with no matching request. When the id is reserved, only its
  /// owning child can use it, and only after the request has been handed.
  private void reply(
      Destination destination, Child child, Messages.Response response, byte[] body) {
    var request = requests.find(response.id());
    if (request != null && !request.takenBy(child)) return;
    if (request != null
        && request.method().equals("ae/tool/preview-sequence")
        && response.answer() == Messages.Answer.RESULT
        && !ToolOverlay.validSequencePreview(response.content(), toolSession)) {
      stopWorker(Reason.TOOL_FAILURE);
      return;
    }
    if (!validWorkerMessage(destination, response)) return;
    if (request != null) completeRequest(destination, request);
    client(body);
  }

  /// A worker that publishes malformed tool state loses its session.
  private boolean validWorkerMessage(Destination destination, Messages.Sent message) {
    if (destination != worker || ToolOverlay.valid(message)) return true;
    stopWorker(Reason.TOOL_FAILURE);
    return false;
  }

  /// An oversized reply consumes the same request occurrence as a normal reply.
  private void oversized(Destination destination, Child child, JsonValue id) {
    var request = requests.find(id);
    if (request != null && !request.takenBy(child)) return;
    if (request != null) completeRequest(destination, request);
    var data = new JsonObject(Map.of("limit", new JsonInteger(bound)));
    send(Messages.error(id, SERVER_ERROR, "Response too large", data));
  }

  /// Records the worker's lifecycle before its potentially oversized response.
  private void toolSession(Destination destination, Controls.ToolSession state) {
    Child child = destination.child;
    if (destination != worker
        || child == null
        || destination.asked
        || !(destination.handed instanceof Relayed request)
        || request.request().filter(id -> requests.taken(child, id) != null).isEmpty()) {
      broke(destination, "a tool session report outside a tool request it took");
      return;
    }
    if (state.session().isEmpty()) {
      closeToolSession(request);
      return;
    }
    String id = state.session().orElseThrow();
    if (!(request.method().equals("ae/tool/begin") || request.method().equals("ae/tool/scratch"))) {
      broke(destination, "a tool session opened by a request that does not open one");
    } else if (toolSession != null) {
      broke(destination, "a tool session opened while " + toolSession + " is open");
    } else if (toolSessions == Long.MAX_VALUE || !id.equals(Long.toString(toolSessions + 1))) {
      broke(destination, "a tool session opened out of order after " + toolSessions);
    } else {
      toolSessions++;
      toolSession = id;
    }
  }

  /// A commit or cancel can release only the session named by its request.
  private void closeToolSession(Relayed request) {
    String session = toolSession;
    if (session == null) {
      broke(worker, "a tool session closed while none is open");
    } else if (!(request.method().equals("ae/tool/commit")
            || request.method().equals("ae/tool/cancel"))
        || request.session().filter(session::equals).isEmpty()) {
      broke(worker, "tool session " + session + " closed by a request that does not close it");
    } else {
      toolSession = null;
    }
  }

  /// Completing a request can release the last barrier to retiring an idle worker.
  private void completeRequest(Destination destination, RoutedRequests.Request request) {
    destination.removeCancels(request);
    requests.complete(request);
    if (destination == worker) {
      retireChangedWorker();
    }
  }

  /// Starts the tool clock only once its request begins execution in the worker.
  private void toolCalling(Destination destination, JsonValue id) {
    Child child = destination.child;
    var request = destination == worker && child != null ? requests.beginToolCall(child, id) : null;
    if (request == null) {
      broke(destination, "a tool call for a request it did not take");
      return;
    }
    timers.after(UNRESPONSIVE, () -> overdue(request, Reason.UNRESPONSIVE));
  }

  /// Records a worker's job before acknowledging permission to create its directory.
  private void registerJob(Destination destination, JsonValue requestId, String job) {
    Child child = destination.child;
    var request = child == null ? null : requests.taken(child, requestId);
    if (destination != worker
        || child == null
        || request == null
        || !request.method().equals("ae/job/start")
        || !jobs.register(
            new WorkerJobState.Registration(child, request, job), this::registrationSettled)) {
      broke(destination, "a job registered outside a job start it took");
    }
  }

  /// Acknowledges under the monitor only after the append and its exit fence have been published.
  private synchronized void registrationSettled(
      WorkerJobState.Registration pending, @Nullable Throwable failure) {
    if (failure != null) {
      failed(resourceFailure("job registration failed", failure));
      return;
    }
    if (worker.child == pending.child() && phase != Phase.ENDED) acknowledgeJob(pending);
    jobs.registrationSettled();
  }

  /// A reused client id cannot authorize the job reserved for the previous occurrence.
  private void acknowledgeJob(WorkerJobState.Registration pending) {
    if (requests.taken(pending.child(), pending.request().id()) != pending.request()) {
      broke(worker, "a job registered for a start that was answered before it was recorded");
      return;
    }
    jobs.started(pending.job());
    pending.child().send(List.of(new Outbound.Control(Controls.jobAck(pending.job()))), this);
  }

  /// Releases the tool barrier when a registered solve has actually ended.
  private void endedJob(Destination destination, String job, JsonObject record) {
    if (destination != worker || !jobs.ended(job, record)) {
      broke(destination, "the end of a job it does not run");
    }
  }

  /// The worker may remove files only after the front has invalidated the transferable result.
  private void beginDiscard(Destination destination, String job) {
    Child child = destination.child;
    if (destination != worker || child == null || !jobs.beginDiscard(job)) {
      broke(destination, "a discard of a job it cannot discard");
      return;
    }
    child.send(List.of(new Outbound.Control(Controls.jobDiscardAck(job))), this);
  }

  private void discardedJob(Destination destination, String job) {
    if (destination != worker || !jobs.finishDiscard(job)) {
      broke(destination, "a discarded job it was not discarding");
    }
  }

  // Handing children their inputs.

  /// Hands a child that asked its next input, if its queue holds one. A worker hears the retained
  /// snapshot and whether a compile is blocked first when either changed since it last heard them.
  private void hand(Destination destination) {
    // Work can finish asynchronously after the worker asks. Recheck before taking from its queue.
    if (destination == worker) retireChangedWorker();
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
    if (destination == worker) addWorkerState(frames);
    destination.handed = entry;
    frames.add(entry.outbound());
    if (entry instanceof Relayed relayed) {
      destination.cancels.remove(relayed);
      relayed.request().ifPresent(id -> handRequest(destination, child, id));
    }
    child.send(List.copyOf(frames), this);
  }

  /// Places retained state ahead of the first worker input that can observe its new version.
  private void addWorkerState(List<Outbound> frames) {
    var stamp =
        new WorkerPublication(publication.revision(), toolSessions, jobs.completedVersion());
    if (stamp.equals(worker.heard)) return;
    worker.heard = stamp;
    var retained =
        publication.forWorker(
            begin == null ? JsonNull.NULL : begin.params(), toolSessions, jobs.sessionNumber());
    if (toolSession == null && retained.load().isPresent()) {
      workerLoad = retained.load().orElseThrow().fingerprints();
    }
    frames.add(new Outbound.Control(Controls.retained(retained)));
    JsonObject completed = jobs.completed();
    boolean hasCompleted = !completed.members().isEmpty();
    if (hasCompleted || worker.heardCompleted) {
      frames.add(new Outbound.Control(Controls.completedJobs(completed)));
      worker.heardCompleted = hasCompleted;
    }
  }

  /// A job cancel's deadline starts on delivery. A tool's starts when the worker reports its call.
  private void handRequest(Destination destination, Child child, JsonValue id) {
    var request = requests.hand(id, destination.role, child);
    if (request.method().equals("ae/job/cancel")) {
      timers.after(CANCEL_TIMEOUT, () -> overdue(request, Reason.CANCEL_TIMEOUT));
    }
  }

  /// Ends the worker if the session is live and it still holds the timed request.
  private synchronized void overdue(RoutedRequests.Request request, Reason reason) {
    if (phase != Phase.ENDED && request.taken()) {
      stopWorker(reason);
    }
  }

  // Ending and starting children.

  /// Ends a destination's child, for a compile process with no compile past its limit.
  private void stop(Destination destination, Reason reason) {
    if (destination == compile) {
      stopCompile(reason, null, null);
    } else {
      stopWorker(reason);
    }
  }

  /// Answers the interrupted generation before announcing the stop and replaying its changes. A
  /// resource failure can supply versions from its failed checkpoint instead of live buffers.
  private void stopCompile(Reason reason, @Nullable Run stuck, @Nullable JsonObject captured) {
    List<Entry> carried = carriedInputs();
    List<JsonValue> answered = requests.stop(compile.role);
    JsonObject versions =
        captured != null ? captured : stuck != null ? stuck.versions() : stoppedVersions();
    retireCompile();
    running.clear();
    answer(answered, COMPILE_STOPPED, reason);
    if (phase == Phase.ENDED) return;
    announce(reason, versions);
    if (phase == Phase.ENDED) return;
    if (stuck != null) {
      publication.block(stuck.identity().orElse(null));
    }
    replayCompile(carried, reason);
  }

  /// An overflow loses an input, so its replacement also waits for fresh open-buffer text.
  private void replayCompile(List<Entry> carried, Reason reason) {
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
    if (phase == Phase.ENDED) return;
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
    Child child = end(compile);
    if (child == null) return;
    // Keep failed waits visible to shutdown alongside the still-running processes.
    retiredCompiles.removeIf(exit -> exit.isDone() && !exit.isCompletedExceptionally());
    retiredCompiles.add(child.exited());
  }

  /// Carries only changes. A handed document change may have been accepted, but is safe to replay
  /// because the new process rejects versions already in its seed.
  private List<Entry> carriedInputs() {
    var kept = new ArrayList<Entry>();
    if (compile.handed != null
        && carried(compile.handed)
        && !(compile.handed instanceof Unparsed && resynchronizationAcknowledged)) {
      kept.add(compile.handed);
    }
    compile.queue.entries().stream().filter(Router::carried).forEach(kept::add);
    long resynchronizations = kept.stream().filter(Unparsed.class::isInstance).count();
    for (long i = resynchronizations; i < pendingResynchronizations; i++) {
      kept.add(new Unparsed(0));
    }
    return kept;
  }

  /// Detaches the child before requesting its exit so its final reports have no owner.
  private @Nullable Child end(Destination destination) {
    Child child = destination.child;
    destination.child = null;
    destination.forgetDelivery();
    if (child != null) {
      child.end();
    }
    if (destination == worker) {
      workerLoad = null;
      toolSession = null;
    } else {
      resynchronizationAcknowledged = false;
    }
    return child;
  }

  /// Retires an idle worker whose registered load changed, leaving queued requests for its
  /// successor.
  private void retireChangedWorker() {
    Child child = worker.child;
    if (child == null
        || !worker.asked
        || toolSession != null
        || jobs.running()
        || jobs.discarding()
        || !publication.registrationChanged(workerLoad)
        || requests.firstStart().isPresent()
        || requests.hasTaken(child)) {
      return;
    }
    worker.child = null;
    worker.asked = false;
    workerLoad = null;
    child.end();
    awaitWorkerExit(child, () -> workerExited(null));
  }

  /// Answers each request with the error of a stopped process and the reason.
  private void answer(List<JsonValue> requests, String message, Reason reason) {
    var data = new JsonObject(Map.of("reason", new JsonString(reason.word())));
    for (JsonValue id : requests) {
      if (phase == Phase.ENDED) return;
      send(Messages.error(id, SERVER_ERROR, message, data));
    }
  }

  /// The versions of the latest compile still running, or else of the buffers the compile process
  /// last accepted, which a compile that the stop kept from starting would have compiled.
  private JsonObject stoppedVersions() {
    if (!running.isEmpty()) {
      return running.lastEntry().getValue().versions();
    }
    return publication.bufferVersions();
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
  private void stopWorker(Reason reason) {
    List<JsonValue> answered = requests.stop(worker.role);
    held.clear();
    if (workerStopping) {
      worker.clearQueue();
      answer(answered, WORKER_STOPPED, reason);
      return;
    }
    List<JsonValue> sessions =
        toolSession == null ? List.of() : List.of(new JsonString(toolSession));
    WorkerJobState.Retired retired = jobs.retire();
    List<JsonValue> stoppedJobs =
        retired.running().stream().<JsonValue>map(JsonString::new).toList();
    Child child = end(worker);

    var params =
        new JsonObject(
            Map.of(
                "reason", new JsonString(reason.word()),
                "sessions", new JsonArray(sessions),
                "jobs", new JsonArray(stoppedJobs)));
    // A reply may disconnect the client. Shutdown must then already own this child's exit.
    if (child != null) awaitWorkerExit(child, () -> cleanupStopped(retired, params));
    answer(answered, WORKER_STOPPED, reason);
    if (child == null) send(Messages.notification("ae/worker/stopped", params));
  }

  /// Both the process and its last ledger append must be done before a replacement can start.
  /// Completion runs off the monitor even when the process has already exited.
  private void awaitWorkerExit(Child child, Runnable afterExit) {
    workerStopping = true;
    CompletableFuture<Void> pending = jobs.registration();
    CompletableFuture<Void> exited = child.exited();
    if (pending != null) exited = CompletableFuture.allOf(exited, pending);
    stoppedWorker =
        exited
            .thenRunAsync(afterExit)
            .whenComplete((_, failure) -> {
              if (failure == null) return;
              KeptErrors.raiseMachineError(failure);
              failed(resourceFailure("worker exit failed", failure));
            });
  }

  /// Preserves the I/O cause across a future boundary, while still reporting unexpected failures.
  private static IOException resourceFailure(String message, Throwable failure) {
    Throwable cause =
        failure instanceof CompletionException completion && completion.getCause() != null
            ? completion.getCause()
            : failure;
    return cause instanceof IOException io ? io : new IOException(message, cause);
  }

  /// Cleans a stopped generation after its process exits, then releases the replacement fence.
  private void cleanupStopped(WorkerJobState.Retired retired, JsonObject params) {
    jobs.cleanup(retired);
    synchronized (this) {
      jobs.recordStopped(retired);
      workerExited(params);
    }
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

  /// A successor must hear retained state on its first delivery.
  private void startWorker() {
    if (phase == Phase.ENDED) return;
    worker.child = launch(Launcher.Role.WORKER);
    worker.heard = null;
    worker.heardCompleted = false;
  }

  /// Starts a compile process and, once the session has begun, begins its session first, seeded
  /// with what the ended one reported.
  private void startCompile() {
    if (phase == Phase.ENDED || compile.child != null) return;
    compile.child = launch(Launcher.Role.COMPILE);
    Delivery.Begin begun = begin;
    if (compile.child != null && begun != null) {
      var seeded = new Delivery.Begin(begun.params(), begun.initialized(), publication.seed());
      var starting = new Starting(seeded);
      compile.seedAttempt = new SeedAttempt(starting, publication.bufferVersions());
      compile.queue.addFirst(starting);
      changes++;
      // The start goes ahead of every change not yet settled, a body that is not JSON among them.
      if (unreadable > settled) {
        unreadable++;
      }
      waitForAll();
    }
  }

  /// Starts a child, or ends the session when no child can be started.
  private @Nullable Child launch(Launcher.Role role) {
    try {
      Child child = Child.start(launcher, role, bound, this);
      LOG.info("started the {}", child.name(role));
      return child;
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

  /// Watches each write for progress, including writes started after exit while the queue drains.
  synchronized void writing(long progress) {
    if (watchingClient()) {
      timers.after(STALL, () -> stallCheck(progress));
    }
  }

  private synchronized void stallCheck(long progress) {
    if (watchingClient() && client.stallSince(progress) && client.unread() > bound) {
      disconnect();
    }
  }

  /// After teardown starts, a writer the client unblocks can no longer arm the timer.
  private boolean watchingClient() {
    return phase != Phase.ENDED || draining;
  }

  /// Ends a session whose client has read nothing for 30 seconds while more than the bound waited
  /// for it.
  private void disconnect() {
    if (phase == Phase.ENDED) {
      return;
    }
    closeSession();
    LOG.warn("ended the session, since the client read nothing for 30 seconds");
    error.println(
        "ae serve: ended the session, since the client read nothing for 30 seconds while more than "
            + bound
            + " bytes waited for it");
    end.complete(new End(1, Drain.DROP));
  }
}
