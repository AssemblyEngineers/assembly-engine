package org.assemblyengine.cli;

import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import org.assemblyengine.authoring.Catalog;
import org.assemblyengine.authoring.JobEnd;
import org.assemblyengine.authoring.OfferedSolver;
import org.assemblyengine.authoring.SolveJob;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.lsp.ToolProjection;
import org.assemblyengine.serve.ChildChannel;
import org.assemblyengine.serve.Delivery;
import org.assemblyengine.serve.ToolBinding;
import org.assemblyengine.serve.Worker;

/// Runs registered solvers on the worker's serialized authoring executor.
final class WorkerJobs implements Worker.Jobs {
  static final int INVALID_PARAMS = -32602;
  private static final int METHOD_NOT_FOUND = -32601;
  static final int CONTENT_MODIFIED = -32801;
  static final int BLOCKED_REQUEST = -32803;
  private static final JobEnd.Failed INVALID_STORE =
      new JobEnd.Failed(
          IllegalArgumentException.class.getName() + ": " + WorkerResult.INVALID_STORE);

  private final Path site;
  private final WorkerTools tools;
  private final ExecutorService authoring;
  private final WorkerLog log;
  // Listing the pending solves decodes the captured snapshot, too slow for the reader, and takes
  // nothing a job holds, so it does not wait behind one on the authoring executor.
  private final ExecutorService listings;
  // The reader and the authoring executor access job state under this worker's monitor.
  private final Map<String, Running> running = new LinkedHashMap<>();
  private final Map<String, JsonObject> completed = new LinkedHashMap<>();
  private final Map<Delivery.Retained, List<JsonObject>> preparing = new LinkedHashMap<>();
  private final Set<String> discarded = new LinkedHashSet<>();

  /// Whether a start can share its preparation with other requests.
  private enum Preparation {
    SHARED,
    SEPARATE
  }

  /// Captured values used to resolve another start without loading authoring code.
  private record PinnedStart(
      Delivery.Retained retained, String element, ToolBinding binding, ToolProjection projection) {}

  /// A request past the snapshot guards can resolve its target against a running job's binding.
  private record ShareableStart(WorkerJobStart request, WorkerCheckpoint checkpoint) {
    /// Uses the directory's identity to check scope before resolving the requested position.
    boolean names(String job, PinnedStart pinned) {
      return job.equals(request.jobId(checkpoint, pinned.element()))
          && WorkerBinding.target(pinned.binding(), pinned.projection(), request.target())
              .filter(element -> pinned.element().equals(element.name()))
              .isPresent();
    }
  }

  /// A catalog and the solver it offers for this request.
  private record RegisteredSolver(Catalog catalog, OfferedSolver solver) {}

  /// The validated target and its declared output members.
  private record AdmittedTarget(WorkerSolveTarget target, Set<String> members) {}

  /// A solve and requests waiting for its actual exit.
  private record Running(
      PinnedStart start, SolveJob solve, List<ResultRequest> results, List<JsonObject> cancels) {}

  /// A result request and the editor state retained when the worker took it.
  private record ResultRequest(
      JsonObject message,
      Delivery.Retained retained,
      Optional<ToolText.Current> text,
      Map<String, ToolText.Current> designs) {}

  WorkerJobs(Path site, WorkerTools tools, ExecutorService authoring) {
    this(site, tools, authoring, new WorkerLog(OutputStream.nullOutputStream()));
  }

  /// Shares the process's serialized authoring executor and bounded output router.
  WorkerJobs(Path site, WorkerTools tools, ExecutorService authoring, WorkerLog log) {
    this.site = site;
    this.tools = tools;
    this.authoring = authoring;
    this.log = log;
    listings = Executors.newSingleThreadExecutor(listingThreads(log));
  }

  /// Threads for listings. A listing registers authoring parts while a job's log may be open, and
  /// what they print is no part of that job's output.
  private static ThreadFactory listingThreads(WorkerLog log) {
    var threads = Thread.ofPlatform().daemon().name("ae-pending").factory();
    return task ->
        threads.newThread(() -> {
          log.keepApart();
          task.run();
        });
  }

  @Override
  public synchronized void restore(JsonObject records) {
    records
        .members()
        .forEach((id, value) -> {
          if (value instanceof JsonObject record
              && !running.containsKey(id)
              && !discarded.contains(id)) completed.putIfAbsent(id, record);
        });
  }

  @Override
  public void handle(ChildChannel channel, JsonObject message, Delivery.Retained retained)
      throws IOException {
    if (!message.members().containsKey("id")) return;
    String method = ((JsonString) Objects.requireNonNull(message.members().get("method"))).value();
    if (method.equals("ae/job/start")) {
      queueStart(channel, message, retained);
    } else if (method.equals("ae/job/pending")) {
      listings.execute(() -> listUnchecked(channel, message, retained));
    } else {
      handleExisting(channel, message, retained, method);
    }
  }

  /// Keeps authoring preparation off the reader so it can take requests for active jobs.
  private void queueStart(ChildChannel channel, JsonObject message, Delivery.Retained retained)
      throws IOException {
    var request = shareableStart(message, retained);
    if (request.isPresent() && joinStart(channel, message, retained, request.orElseThrow())) return;
    var preparation = request.isPresent() ? Preparation.SHARED : Preparation.SEPARATE;
    authoring.execute(() -> startUnchecked(channel, message, retained, preparation));
  }

  /// Joins a running job or its generation's preparation, otherwise reserves the preparation.
  private synchronized boolean joinStart(
      ChildChannel channel, JsonObject message, Delivery.Retained retained, ShareableStart request)
      throws IOException {
    for (var entry : running.entrySet()) {
      if (request.names(entry.getKey(), entry.getValue().start())) {
        started(channel, message, entry.getKey());
        return true;
      }
    }
    var waiting = preparing.get(retained);
    if (waiting != null) {
      waiting.add(message);
      return true;
    }
    preparing.put(retained, new ArrayList<>());
    return false;
  }

  /// Checks request shape before looking up any job state.
  private void handleExisting(
      ChildChannel channel, JsonObject message, Delivery.Retained retained, String method)
      throws IOException {
    if (!(message.members().get("params") instanceof JsonObject params)
        || !(params.members().get("job") instanceof JsonString(String job))) {
      error(channel, message, INVALID_PARAMS, "Invalid params", Map.of());
      return;
    }
    answerExisting(channel, message, retained, method, job);
  }

  /// Keeps lookup and the decision to wait atomic with respect to job completion.
  private synchronized void answerExisting(
      ChildChannel channel,
      JsonObject message,
      Delivery.Retained retained,
      String method,
      String job)
      throws IOException {
    Running active = running.get(job);
    JsonObject record = completed.get(job);
    if (active == null && record == null) {
      error(channel, message, INVALID_PARAMS, "Unknown job", Map.of("job", new JsonString(job)));
      return;
    }
    switch (method) {
      case "ae/job/result" -> {
        if (active == null) {
          result(
              channel,
              message,
              WorkerResult.response(site, Objects.requireNonNull(record), retained));
        } else {
          var start = active.start();
          var text = WorkerResult.current(site, start.binding(), start.element(), retained);
          var designs = WorkerResult.designs(site, start.binding(), retained);
          active.results().add(new ResultRequest(message, retained, text, designs));
        }
      }
      case "ae/job/cancel", "ae/job/discard" -> {
        if (active == null) {
          if (method.equals("ae/job/discard")) discard(channel, job);
          result(channel, message, JsonNull.NULL);
        } else {
          active.solve().cancel();
          active.cancels().add(message);
        }
      }
      default -> error(channel, message, METHOD_NOT_FOUND, "Method not found", Map.of());
    }
  }

  /// Lets an asynchronous preparation failure end the worker.
  private void startUnchecked(
      ChildChannel channel,
      JsonObject message,
      Delivery.Retained retained,
      Preparation preparation) {
    try {
      start(channel, message, retained);
      List<JsonObject> waiting;
      synchronized (this) {
        waiting = preparation == Preparation.SHARED ? preparing.remove(retained) : null;
      }
      if (waiting != null) {
        for (JsonObject request : waiting) handle(channel, request, retained);
      }
    } catch (IOException failure) {
      throw ended(channel, failure);
    }
  }

  /// Lets a listing that cannot be sent end the worker.
  private void listUnchecked(ChildChannel channel, JsonObject message, Delivery.Retained retained) {
    try {
      WorkerPending.answer(site, channel, message, retained);
    } catch (IOException failure) {
      throw ended(channel, failure);
    }
  }

  /// Closes the channel to the front, which ends the worker, and gives what to throw for it.
  private static UncheckedIOException ended(ChildChannel channel, IOException failure) {
    try {
      channel.close();
    } catch (IOException closeFailure) {
      failure.addSuppressed(closeFailure);
    }
    return new UncheckedIOException(failure);
  }

  /// Only a request for the currently usable checkpoint may join a running or preparing start.
  private static Optional<ShareableStart> shareableStart(
      JsonObject message, Delivery.Retained retained) {
    if (retained.blocked()) return Optional.empty();
    return WorkerJobStart.read(message)
        .flatMap(request ->
            WorkerCheckpoint.current(retained, request.target().snapshot().orElse(null))
                .map(checkpoint -> new ShareableStart(request, checkpoint)));
  }

  /// Orders the refusals before any job is registered with the front.
  private void start(ChildChannel channel, JsonObject message, Delivery.Retained retained)
      throws IOException {
    var parsed = WorkerJobStart.read(message);
    if (parsed.isEmpty()) {
      error(channel, message, INVALID_PARAMS, "Invalid params", Map.of());
      return;
    }
    if (retained.blocked()) {
      error(
          channel,
          message,
          BLOCKED_REQUEST,
          "Compile stopped",
          Map.of("reason", new JsonString("time_limit")));
      return;
    }
    var request = parsed.orElseThrow();
    var current = WorkerCheckpoint.current(retained, request.target().snapshot().orElse(null));
    if (current.isEmpty()) {
      error(channel, message, CONTENT_MODIFIED, "Content modified", Map.of());
      return;
    }
    var checkpoint = current.orElseThrow();
    var inputs = request.capture(checkpoint);
    if (inputs.isEmpty()) {
      error(channel, message, CONTENT_MODIFIED, "Content modified", Map.of());
      return;
    }
    var captured = inputs.orElseThrow();
    var offered = registeredSolver(checkpoint.load(), request, captured.solve());
    if (offered.isEmpty()) {
      error(
          channel,
          message,
          INVALID_PARAMS,
          "Unknown solver",
          Map.of("solver", new JsonString(request.solver())));
      return;
    }
    var registered = offered.orElseThrow();
    var admitted = admitTarget(channel, message, captured, registered.solver());
    if (admitted.isEmpty()
        || !admitLaunch(channel, message, request.component(), captured.binding())) {
      return;
    }
    var selection = admitted.orElseThrow();
    String element = selection.target().element().name();
    var start = new PinnedStart(retained, element, captured.binding(), captured.projection());
    launch(channel, message, request.jobId(checkpoint, element), start, registered, selection);
  }

  /// Loads a validated checkpoint's catalog only if this generation can register authoring parts.
  private Optional<RegisteredSolver> registeredSolver(
      Delivery.Load load, WorkerJobStart request, WorkerSolve.Capture capture) {
    if (tools.registrationUnavailable(load)) return Optional.empty();
    return WorkerSolve.loadCatalog(capture)
        .catalog()
        .flatMap(catalog ->
            catalog.solvers().stream()
                .filter(value ->
                    value.component().equals(request.component())
                        && value.declaration().name().text().equals(request.solver())
                        && load.uses().contains(value.component()))
                .findFirst()
                .map(solver -> new RegisteredSolver(catalog, solver)));
  }

  /// A registered solver must exist before an unknown target can be refused.
  private static Optional<AdmittedTarget> admitTarget(
      ChildChannel channel,
      JsonObject message,
      WorkerJobStart.Captured capture,
      OfferedSolver solver)
      throws IOException {
    if (capture.target().isEmpty()) {
      error(channel, message, INVALID_PARAMS, "Unknown element", Map.of());
      return Optional.empty();
    }
    var target = capture.target().orElseThrow();
    var element = target.element();
    var members =
        WorkerSolveTarget.declaredKind(capture.binding(), element)
            .flatMap(EditorResult.Kind::solved);
    if (members.isEmpty()) {
      error(channel, message, CONTENT_MODIFIED, "Content modified", Map.of());
      return Optional.empty();
    }
    if (!target.accepts(solver)) {
      error(
          channel,
          message,
          INVALID_PARAMS,
          "Wrong kind",
          Map.of("kind", new JsonString(element.kind())));
      return Optional.empty();
    }
    if (target.locked(capture.binding())) {
      error(
          channel,
          message,
          BLOCKED_REQUEST,
          "Locked library",
          Map.of("path", new JsonString(element.start().path())));
      return Optional.empty();
    }
    return Optional.of(new AdmittedTarget(target, members.orElseThrow()));
  }

  /// Checks mutable admission state on the shared authoring executor before requesting a job.
  private boolean admitLaunch(
      ChildChannel channel, JsonObject message, String component, ToolBinding binding)
      throws IOException {
    var session = tools.openSession();
    if (session.isPresent()) {
      error(
          channel,
          message,
          BLOCKED_REQUEST,
          "Session open",
          Map.of("session", new JsonString(session.orElseThrow())));
      return false;
    }
    var refusal = SolverStore.admission(site, component, binding.facts().elements());
    if (refusal.isPresent()) {
      var finding = refusal.orElseThrow();
      error(
          channel,
          message,
          BLOCKED_REQUEST,
          finding.message(),
          Map.of("code", new JsonString(finding.code().text())));
      return false;
    }
    return true;
  }

  /// Runs the solver only once its owned directory and running record are ready.
  private void launch(
      ChildChannel channel,
      JsonObject message,
      String job,
      PinnedStart start,
      RegisteredSolver registered,
      AdmittedTarget admitted)
      throws IOException {
    var solve =
        new SolveJob(registered.catalog(), (done, total) -> progress(channel, job, done, total));
    Path directory =
        openJob(channel, Objects.requireNonNull(message.members().get("id")), job, start, solve);
    started(channel, message, job);
    var pinned = admitted.target().problem().forSolver(registered.solver().declaration());
    JobEnd end;
    log.begin(directory);
    try (log) {
      end =
          run(
              site,
              solve,
              registered.solver(),
              pinned,
              new Name(start.element()),
              start.binding(),
              WorkerSolveTarget.orderedMembers(admitted.members()));
    }
    finish(channel, job, end, registered.solver().component(), pinned);
  }

  /// Keeps registration and directory reuse ordered with discard under the jobs monitor.
  private synchronized Path openJob(
      ChildChannel channel, JsonValue request, String job, PinnedStart start, SolveJob solve)
      throws IOException {
    channel.registerJob(request, job);
    Path directory = directory(job);
    remove(directory);
    Files.createDirectories(directory);
    completed.remove(job);
    discarded.remove(job);
    running.put(job, new Running(start, solve, new ArrayList<>(), new ArrayList<>()));
    var waiting = preparing.get(start.retained());
    if (waiting == null) return directory;
    var iterator = waiting.iterator();
    while (iterator.hasNext()) {
      JsonObject pending = iterator.next();
      var candidate = shareableStart(pending, start.retained());
      if (candidate.filter(value -> value.names(job, start)).isPresent()) {
        started(channel, pending, job);
        iterator.remove();
      }
    }
    return directory;
  }

  /// Captures the registering component's store after allocation and before invoking the solver.
  static JobEnd run(
      Path site,
      SolveJob solve,
      OfferedSolver solver,
      WorkerProblem problem,
      Name element,
      ToolBinding binding,
      List<Name> dataFiles) {
    return run(site, solve, solver, problem, element, binding, dataFiles, Map.of());
  }

  /// Captures the store with the files earlier jobs of a run staged standing in place of those on
  /// disk, then invokes the solver.
  static JobEnd run(
      Path site,
      SolveJob solve,
      OfferedSolver solver,
      WorkerProblem problem,
      Name element,
      ToolBinding binding,
      List<Name> dataFiles,
      Map<String, byte[]> staged) {
    try {
      problem.captureStore(site, solver.component(), staged);
    } catch (IOException | IllegalArgumentException _) {
      return INVALID_STORE;
    }

    return StopSubjects.checked(solve.run(solver, problem, element, dataFiles), binding);
  }

  /// Retains the end before releasing waiting requests and the front's job barrier.
  private synchronized void finish(
      ChildChannel channel, String job, JobEnd end, String component, WorkerProblem problem)
      throws IOException {
    Running active = Objects.requireNonNull(running.get(job));
    if (!active.cancels().isEmpty()) end = new JobEnd.Ended();
    Optional<JsonObject> acceptance = Optional.empty();
    if (end instanceof JobEnd.Done done) {
      try {
        var offered =
            WorkerResult.done(
                site,
                job,
                active.start().binding(),
                active.start().element(),
                component,
                problem,
                done.solution(),
                ToolText.texts(active.start().retained().load().orElseThrow().current()));
        acceptance = Optional.of(offered.acceptance());
      } catch (IllegalArgumentException invalid) {
        remove(directory(job));
        Files.createDirectories(directory(job));
        end = new JobEnd.Failed(invalid.getClass().getName() + ": " + invalid.getMessage());
      }
    }
    String outcome =
        end instanceof JobEnd.Done
            ? "done"
            : end instanceof JobEnd.Stopped
                ? "stopped"
                : end instanceof JobEnd.Ended ? "cancelled" : "failed";
    JsonArray files;
    if (end instanceof JobEnd.Ended) {
      remove(directory(job));
      files = new JsonArray(List.of());
    } else {
      files = WorkerResult.files(site, job, WorkerResult.Retention.LIVE);
    }

    var base =
        new JsonObject(
            Map.of(
                "job",
                new JsonString(job),
                "outcome",
                new JsonString(outcome),
                "files",
                files,
                "report",
                JobReport.wire(end),
                "edit",
                JsonNull.NULL));
    var members = new LinkedHashMap<>(base.members());
    acceptance.ifPresent(value -> members.put("acceptance", value));
    var record = new JsonObject(members);
    channel.jobEnded(job, record);
    running.remove(job);
    completed.put(job, record);
    for (ResultRequest request : active.results())
      result(
          channel,
          request.message(),
          WorkerResult.response(
              site,
              record,
              new WorkerResult.Request(
                  request.retained(),
                  Optional.empty(),
                  request.text(),
                  Map.of(),
                  request.designs())));
    boolean discarded = false;
    for (JsonObject request : active.cancels()) {
      if (!discarded
          && ((JsonString) Objects.requireNonNull(request.members().get("method")))
              .value()
              .equals("ae/job/discard")) {
        discard(channel, job);
        discarded = true;
      }
      result(channel, request, JsonNull.NULL);
    }
  }

  /// Publishes progress supplied before cancellation.
  private void progress(ChildChannel channel, String job, long done, OptionalLong total) {
    try {
      channel.send(
          new JsonObject(
              Map.of(
                  "jsonrpc",
                  new JsonString("2.0"),
                  "method",
                  new JsonString("ae/job/progress"),
                  "params",
                  new JsonObject(
                      Map.of(
                          "job",
                          new JsonString(job),
                          "done",
                          new JsonInteger(done),
                          "total",
                          total.isPresent()
                              ? new JsonInteger(total.getAsLong())
                              : JsonNull.NULL)))));
    } catch (IOException failure) {
      throw new UncheckedIOException(failure);
    }
  }

  /// Drops the result before unlinking, with the front holding cleanup until the final report.
  private void discard(ChildChannel channel, String job) throws IOException {
    channel.beginJobDiscard(job);
    completed.remove(job);
    discarded.add(job);
    remove(directory(job));
    channel.jobDiscarded(job);
  }

  private Path directory(String job) {
    return site.resolve(".ae/jobs").resolve(job);
  }

  /// Answers a successful start with its owned directory.
  private static void started(ChildChannel channel, JsonObject request, String job)
      throws IOException {
    result(
        channel,
        request,
        new JsonObject(
            Map.of(
                "job", new JsonString(job), "directory", new JsonString(".ae/jobs/" + job + "/"))));
  }

  /// Removes the job directory and its contents.
  private static void remove(Path directory) throws IOException {
    if (!Files.exists(directory, LinkOption.NOFOLLOW_LINKS)) return;
    try (var paths = Files.walk(directory)) {
      for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) Files.delete(path);
    }
  }

  /// Sends a successful response to a request.
  static void result(ChildChannel channel, JsonObject request, JsonValue value) throws IOException {
    channel.send(
        new JsonObject(
            Map.of(
                "jsonrpc",
                new JsonString("2.0"),
                "id",
                request.members().get("id"),
                "result",
                value)));
  }

  /// Answers a request with its refusal.
  static void error(
      ChildChannel channel,
      JsonObject request,
      int code,
      String message,
      Map<String, JsonValue> data)
      throws IOException {
    var detail = new LinkedHashMap<String, JsonValue>();
    detail.put("code", new JsonInteger(code));
    detail.put("message", new JsonString(message));
    if (!data.isEmpty()) detail.put("data", new JsonObject(data));
    channel.send(
        new JsonObject(
            Map.of(
                "jsonrpc",
                new JsonString("2.0"),
                "id",
                request.members().get("id"),
                "error",
                new JsonObject(detail))));
  }
}
