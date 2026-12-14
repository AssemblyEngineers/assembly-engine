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
import org.assemblyengine.authoring.JobEnd;
import org.assemblyengine.authoring.OfferedSolver;
import org.assemblyengine.authoring.SolveJob;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.lsp.ToolProjection;
import org.assemblyengine.serve.ChildChannel;
import org.assemblyengine.serve.Delivery;
import org.assemblyengine.serve.ToolBinding;
import org.assemblyengine.serve.Worker;

/// Runs registered solvers on the worker's serialized authoring executor.
final class WorkerJobs implements Worker.Jobs {
  private static final int INVALID_PARAMS = -32602;
  private static final int METHOD_NOT_FOUND = -32601;
  private static final int CONTENT_MODIFIED = -32801;
  private static final int BLOCKED_REQUEST = -32803;
  private static final JobEnd.Failed INVALID_STORE =
      new JobEnd.Failed(
          IllegalArgumentException.class.getName() + ": " + WorkerResult.INVALID_STORE);

  private final Path site;
  private final WorkerTools tools;
  private final ExecutorService authoring;
  private final WorkerLog log;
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
  private record StartKey(
      Delivery.Retained retained,
      String component,
      String solver,
      String element,
      ToolBinding binding,
      ToolProjection projection) {}

  /// A solve and requests waiting for its actual exit.
  private record Running(
      StartKey key, SolveJob solve, List<ResultRequest> results, List<JsonObject> cancels) {}

  /// A result request and the editor state retained when the worker took it.
  private record ResultRequest(
      JsonObject message, Delivery.Retained retained, Optional<ToolText.Current> text) {}

  WorkerJobs(Path site, WorkerTools tools, ExecutorService authoring) {
    this(site, tools, authoring, new WorkerLog(OutputStream.nullOutputStream()));
  }

  /// Shares the process's serialized authoring executor and bounded output router.
  WorkerJobs(Path site, WorkerTools tools, ExecutorService authoring, WorkerLog log) {
    this.site = site;
    this.tools = tools;
    this.authoring = authoring;
    this.log = log;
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
      var request = startRequest(message, retained);
      synchronized (this) {
        for (var entry : running.entrySet()) {
          if (request.isPresent()
              && matches(entry.getValue().key(), retained, request.orElseThrow())) {
            started(channel, message, entry.getKey());
            return;
          }
        }
        if (request.isPresent()) {
          var waiting = preparing.get(retained);
          if (waiting != null) {
            waiting.add(message);
            return;
          }
          preparing.put(retained, new ArrayList<>());
        }
      }
      var preparation = request.isPresent() ? Preparation.SHARED : Preparation.SEPARATE;
      authoring.execute(() -> startUnchecked(channel, message, retained, preparation));
      return;
    }
    if (!(message.members().get("params") instanceof JsonObject params)
        || !(params.members().get("job") instanceof JsonString(String job))) {
      error(channel, message, INVALID_PARAMS, "Invalid params", Map.of());
      return;
    }
    synchronized (this) {
      Running active = running.get(job);
      JsonObject record = completed.get(job);
      if (active == null && record == null) {
        error(channel, message, INVALID_PARAMS, "Unknown job", Map.of("job", new JsonString(job)));
      } else if (method.equals("ae/job/result")) {
        if (active == null)
          result(
              channel,
              message,
              WorkerResult.response(site, Objects.requireNonNull(record), retained));
        else
          active
              .results()
              .add(
                  new ResultRequest(
                      message,
                      retained,
                      WorkerResult.current(
                          site, active.key().binding(), active.key().element(), retained)));
      } else if (method.equals("ae/job/cancel") || method.equals("ae/job/discard")) {
        if (active == null) {
          if (method.equals("ae/job/discard")) discard(channel, job);
          result(channel, message, JsonNull.NULL);
        } else {
          active.solve().cancel();
          active.cancels().add(message);
        }
      } else {
        error(channel, message, METHOD_NOT_FOUND, "Method not found", Map.of());
      }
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
      try {
        channel.close();
      } catch (IOException closeFailure) {
        failure.addSuppressed(closeFailure);
      }
      throw new UncheckedIOException(failure);
    }
  }

  /// Parses starts eligible to share work on this exact captured generation.
  private static Optional<ToolRequest.Begin> startRequest(
      JsonObject message, Delivery.Retained retained) {
    if (retained.blocked()
        || retained.snapshot().isEmpty()
        || retained.load().isEmpty()
        || retained.load().orElseThrow().checkpoint().isEmpty()
        || !(message.members().get("params") instanceof JsonObject params)
        || !(params.members().get("solver") instanceof JsonString solver)) return Optional.empty();
    var translated = new LinkedHashMap<>(params.members());
    translated.put("tool", solver);
    var parsed = ToolRequest.read("ae/tool/begin", new JsonObject(translated));
    if (parsed.isEmpty()
        || !(parsed.orElseThrow() instanceof ToolRequest.Begin request)
        || request
            .target()
            .snapshot()
            .filter(value -> !value.equals(retained.snapshot().orElseThrow()))
            .isPresent()) return Optional.empty();
    return Optional.of(request);
  }

  /// Resolves a request using only the values validated for the running solve.
  private static boolean matches(
      StartKey key, Delivery.Retained retained, ToolRequest.Begin request) {
    return key.retained().equals(retained)
        && key.component().equals(request.component())
        && key.solver().equals(request.tool())
        && WorkerBinding.target(key.binding(), key.projection(), request.target())
            .filter(element -> element.name().equals(key.element()))
            .isPresent();
  }

  /// Prepares, registers and runs a solve from the request's captured generation.
  private void start(ChildChannel channel, JsonObject message, Delivery.Retained retained)
      throws IOException {
    if (!(message.members().get("params") instanceof JsonObject params)
        || !(params.members().get("solver") instanceof JsonString solver)) {
      error(channel, message, INVALID_PARAMS, "Invalid params", Map.of());
      return;
    }
    var translated = new LinkedHashMap<>(params.members());
    translated.put("tool", solver);
    Optional<ToolRequest> parsed = ToolRequest.read("ae/tool/begin", new JsonObject(translated));
    if (parsed.isEmpty() || !(parsed.orElseThrow() instanceof ToolRequest.Begin request)) {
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
    if (retained.snapshot().isEmpty()
        || retained.load().isEmpty()
        || retained.load().orElseThrow().checkpoint().isEmpty()
        || request
            .target()
            .snapshot()
            .filter(value -> !value.equals(retained.snapshot().orElseThrow()))
            .isPresent()) {
      error(channel, message, CONTENT_MODIFIED, "Content modified", Map.of());
      return;
    }
    Delivery.Load load = retained.load().orElseThrow();
    var capture = WorkerSolve.validate(load.checkpoint().orElseThrow());
    var projection = ToolProjection.from(load.current().initialization());
    if (capture.isEmpty() || projection.isEmpty()) {
      error(channel, message, CONTENT_MODIFIED, "Content modified", Map.of());
      return;
    }
    var binding = capture.orElseThrow().binding();
    var target = WorkerBinding.target(binding, projection.orElseThrow(), request.target());
    var problem = target.flatMap(element -> WorkerSolve.problem(capture.orElseThrow(), element));
    if (target.isPresent() && problem.isEmpty()) {
      error(channel, message, CONTENT_MODIFIED, "Content modified", Map.of());
      return;
    }
    if (tools.registrationUnavailable(load)) {
      error(channel, message, INVALID_PARAMS, "Unknown solver", Map.of("solver", solver));
      return;
    }
    var registered = WorkerSolve.loadCatalog(capture.orElseThrow());
    var offered =
        registered.catalog().stream()
            .flatMap(catalog -> catalog.solvers().stream())
            .filter(value ->
                value.component().equals(request.component())
                    && value.declaration().name().text().equals(request.tool())
                    && load.uses().contains(value.component()))
            .findFirst();
    if (offered.isEmpty()) {
      error(channel, message, INVALID_PARAMS, "Unknown solver", Map.of("solver", solver));
      return;
    }
    if (target.isEmpty()) {
      error(channel, message, INVALID_PARAMS, "Unknown element", Map.of());
      return;
    }
    var element = target.orElseThrow();
    var kind =
        binding.metadata().orElseThrow().kinds().stream()
            .filter(value ->
                value.component().equals(element.component())
                    && value.name().equals(element.kind()))
            .findFirst();
    if (kind.isEmpty() || kind.orElseThrow().solved().isEmpty()) {
      error(channel, message, CONTENT_MODIFIED, "Content modified", Map.of());
      return;
    }
    if (!offered.orElseThrow().declaration().kinds().contains(new Name(element.kind()))) {
      error(
          channel,
          message,
          INVALID_PARAMS,
          "Wrong kind",
          Map.of("kind", new JsonString(element.kind())));
      return;
    }
    String path = element.start().path();
    if (binding.metadata().orElseThrow().libraries().keySet().stream()
        .anyMatch(root -> path.startsWith(root + "/"))) {
      error(
          channel,
          message,
          BLOCKED_REQUEST,
          "Locked library",
          Map.of("path", new JsonString(path)));
      return;
    }
    if (tools.openSession().isPresent()) {
      error(
          channel,
          message,
          BLOCKED_REQUEST,
          "Session open",
          Map.of("session", new JsonString(tools.openSession().orElseThrow())));
      return;
    }
    var refusal = SolverStore.admission(site, request.component(), binding.facts().elements());
    if (refusal.isPresent()) {
      var finding = refusal.orElseThrow();
      error(
          channel,
          message,
          BLOCKED_REQUEST,
          finding.message(),
          Map.of("code", new JsonString(finding.code().text())));
      return;
    }

    String job =
        Fingerprint.of(
                new JsonObject(
                    Map.of(
                        "component",
                        new JsonString(request.component()),
                        "solver",
                        solver,
                        "element",
                        new JsonString(element.name()),
                        "snapshot",
                        new JsonString(retained.snapshot().orElseThrow()),
                        "serve",
                        new JsonInteger(load.serve()))))
            .digits();
    channel.registerJob(Objects.requireNonNull(message.members().get("id")), job);
    Path directory = directory(job);
    remove(directory);
    Files.createDirectories(directory);
    var solve =
        new SolveJob(
            registered.catalog().orElseThrow(),
            (done, total) -> progress(channel, job, done, total));
    synchronized (this) {
      completed.remove(job);
      discarded.remove(job);
      var key =
          new StartKey(
              retained,
              request.component(),
              request.tool(),
              element.name(),
              binding,
              projection.orElseThrow());
      running.put(job, new Running(key, solve, new ArrayList<>(), new ArrayList<>()));
      var waiting = preparing.get(retained);
      if (waiting != null) {
        var iterator = waiting.iterator();
        while (iterator.hasNext()) {
          JsonObject pending = iterator.next();
          var candidate = startRequest(pending, retained);
          if (candidate.isPresent() && matches(key, retained, candidate.orElseThrow())) {
            started(channel, pending, job);
            iterator.remove();
          }
        }
      }
    }
    started(channel, message, job);
    var pinned = problem.orElseThrow().forSolver(offered.orElseThrow().declaration());
    JobEnd end;
    log.begin(directory);
    try (log) {
      end =
          run(
              site,
              solve,
              offered.orElseThrow(),
              pinned,
              new Name(element.name()),
              binding,
              kind.orElseThrow().solved().orElseThrow().stream().sorted().map(Name::new).toList());
    }
    finish(channel, job, end, pinned);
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
      ChildChannel channel, String job, JobEnd end, WorkerProblem problem) throws IOException {
    Running active = Objects.requireNonNull(running.get(job));
    if (!active.cancels().isEmpty()) end = new JobEnd.Ended();
    Optional<JsonObject> acceptance = Optional.empty();
    if (end instanceof JobEnd.Done done) {
      try {
        acceptance =
            Optional.of(
                WorkerResult.done(
                    site,
                    job,
                    active.key().binding(),
                    active.key().element(),
                    problem,
                    done.solution()));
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
              new WorkerResult.Request(request.retained(), Optional.empty(), request.text())));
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

  /// Removes one completed job before telling the front to forget it.
  private void discard(ChildChannel channel, String job) throws IOException {
    remove(directory(job));
    channel.jobDiscarded(job);
    completed.remove(job);
    discarded.add(job);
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
  private static void result(ChildChannel channel, JsonObject request, JsonValue value)
      throws IOException {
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
  private static void error(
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
