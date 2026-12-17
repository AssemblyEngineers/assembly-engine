package org.assemblyengine.cli;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.atomic.AtomicBoolean;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonBoolean;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.editor.EditorInputs;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.lsp.StandaloneCapture;
import org.assemblyengine.serve.JobLedger;

/// Solves every pending element of a saved site as one review set: it compiles and captures the
/// site once, orders the elements by the digests they read, and runs one job for each, each against
/// the proposals of the jobs before it.
final class StaleSolve {
  private static final String JOBS = ".ae/jobs/";
  private static final String COMPONENT = "component";
  private static final String ELEMENT = "element";
  private static final String SOLVER = "solver";

  private final SolveCommand.ChildStart childStart;
  private final EditorInputs inputs;
  private final AtomicBoolean interrupted = new AtomicBoolean();

  /// A solver the site's components register, with the kinds it lists.
  private record Offered(String component, String name, Set<String> kinds) {}

  /// What the worker says of the captured generation before any job.
  private record Listing(List<Offered> solvers, Set<String> locked) {}

  /// An element to solve with the component and solver that solve it.
  private record Step(String element, Offered solver) {}

  /// A job that ended `done`: what a later job captures of it and what the review set holds.
  private record Done(
      Step step, String job, JsonObject result, Optional<String> solved, List<String> store) {
    String directory() {
      return JOBS + job;
    }
  }

  /// The setting of a run: the capture, its member texts and the number of the ownership file.
  private record Run(
      Path site,
      EventSink events,
      StandaloneCapture.Captured captured,
      JsonObject checkpoint,
      JobLedger ledger) {}

  StaleSolve(SolveCommand.ChildStart childStart, EditorInputs inputs) {
    this.childStart = childStart;
    this.inputs = inputs;
  }

  /// Runs the command, leaving the interruption it met outside a job on the thread when it ends.
  ExitCode run(Path site, EventSink events)
      throws IOException, ExecutionException, InterruptedException {
    try {
      events.emit(new Event.StaleSolveStarted());
      return execute(site, events);
    } finally {
      if (interrupted.get()) Thread.currentThread().interrupt();
    }
  }

  /// Compiles once, then refuses or runs, by the order of the checks of the contract.
  private ExitCode execute(Path site, EventSink events)
      throws IOException, ExecutionException, InterruptedException {
    var captured = compile(site);
    var result = captured.result();
    var compiled = blocking(result);
    if (result.bound().isEmpty() || result.metadata().isEmpty()) return refuse(events, compiled);

    var bound = result.bound().orElseThrow();
    var graph = StaleOrder.of(bound, result.metadata().orElseThrow());
    var loops = graph.loops();
    if (!loops.isEmpty()) return refuse(events, withLoops(compiled, loops));
    if (result.findings().stream()
        .anyMatch(diagnostic -> diagnostic.standing() == Finding.Standing.ERROR)) {
      return refuse(events, compiled);
    }

    var order = graph.order(toSolve(result));
    if (order.isEmpty()) {
      events.emit(new Event.StaleSolveFinished(List.of()));
      return ExitCode.FINISHED;
    }
    return solveOrdered(site, events, captured, order);
  }

  /// Checks what the run needs before any job, then runs the jobs.
  private ExitCode solveOrdered(
      Path site, EventSink events, StandaloneCapture.Captured captured, List<String> order)
      throws IOException, InterruptedException {
    if (captured.checkpoint().isEmpty())
      return refuse(events, List.of(solve(Cause.INCOMPLETE_CAPTURE, order.getFirst())));
    var checkpoint = captured.checkpoint().orElseThrow();

    var listing = list(site, checkpoint);
    if (listing.isEmpty())
      return refuse(events, List.of(solve(Cause.INCOMPLETE_CAPTURE, order.getFirst())));
    var steps = new ArrayList<Step>();
    var refusal = select(site, captured, order, listing.orElseThrow(), steps);
    if (refusal.isPresent()) return refuse(events, List.of(refusal.orElseThrow()));

    noteInterruption();
    if (interrupted.get()) return refuse(events, List.of(solve(Cause.CANCELLED, order.getFirst())));
    return jobs(site, events, captured, checkpoint, steps);
  }

  /// The first refusal the table of the contract gives, with the steps of the run when it gives
  /// none.
  private Optional<Finding> select(
      Path site,
      StandaloneCapture.Captured captured,
      List<String> order,
      Listing listing,
      List<Step> steps)
      throws IOException {
    var elements = captured.result().bound().orElseThrow().elements();
    var kinds = new TreeMap<String, String>(CodePointOrder.INSTANCE);
    elements.forEach(element -> kinds.put(element.name(), element.kind()));
    var stores = new TreeMap<String, List<Finding>>(CodePointOrder.INSTANCE);

    for (String element : order) {
      var matching =
          listing.solvers().stream()
              .filter(solver -> solver.kinds().contains(kinds.get(element)))
              .toList();
      if (matching.isEmpty()) return Optional.of(named(Cause.NO_SOLVER, element));
      if (matching.size() > 1) return Optional.of(named(Cause.AMBIGUOUS_SOLVER, element));
      if (listing.locked().contains(element))
        return Optional.of(solve(Cause.LOCKED_LIBRARY, element));

      var store = matching.getFirst().component();
      if (!stores.containsKey(store)) {
        stores.put(store, SolverStore.admission(site, store, elements).stream().toList());
      }
      if (!stores.get(store).isEmpty()) return Optional.of(stores.get(store).getFirst());
      steps.add(new Step(element, matching.getFirst()));
    }
    return Optional.empty();
  }

  /// Runs the jobs one at a time, each against the proposals of the jobs before it.
  private ExitCode jobs(
      Path site,
      EventSink events,
      StandaloneCapture.Captured captured,
      JsonObject checkpoint,
      List<Step> steps)
      throws IOException, InterruptedException {
    try (var ledger = JobLedger.open(site)) {
      var run = new Run(site, events, captured, checkpoint, ledger);
      var done = new ArrayList<Done>();

      for (Step step : steps) {
        noteInterruption();
        if (interrupted.get())
          return refuse(events, List.of(solve(Cause.CANCELLED, step.element())));

        var ended = job(run, step, done);
        if (ended.isPresent()) return ended.orElseThrow();
      }

      noteInterruption();
      return finish(run, done);
    }
  }

  /// Runs the job of one step. Gives the exit when the run ends with it, and nothing when its job
  /// is done and the next may start.
  private Optional<ExitCode> job(Run run, Step step, List<Done> done)
      throws IOException, InterruptedException {
    var worker = childStart.start(run.site(), inputs);
    try (var pipe = new WorkerPipe(worker)) {
      pipe.send(request(run, step, done));
      var first = pipe.takeUninterrupted(interrupted);
      if (first.members().get("refused") instanceof JsonString refused) {
        var cause = Cause.valueOf(refused.value().toUpperCase(Locale.ROOT));
        return Optional.of(refuse(run.events(), List.of(solve(cause, step.element()))));
      }

      String job = id(run, step, text(first, "ready"));
      run.ledger().register(job);
      noteInterruption();
      if (interrupted.get())
        return Optional.of(refuse(run.events(), List.of(solve(Cause.CANCELLED, step.element()))));

      pipe.send(Map.of("job", new JsonString(job)));
      return await(run, pipe, step, job, done);
    }
  }

  /// Follows the worker through one job: progress as it comes, then its result.
  private Optional<ExitCode> await(Run run, WorkerPipe pipe, Step step, String job, List<Done> done)
      throws IOException {
    try {
      while (true) {
        JsonObject message = pipe.take();
        if (message.members().containsKey("directory")) {
          run.events()
              .emit(
                  new Event.StaleSolveJob(
                      job, step.element(), step.solver().component(), step.solver().name()));
        } else if (message.members().get("done") instanceof JsonInteger progress) {
          run.events().emit(new Event.SolveProgress(progress.value(), total(message)));
        } else if (message.members().get("result") instanceof JsonObject result) {
          return ended(run, step, job, result, done);
        }
      }
    } catch (InterruptedException cancelled) {
      return Optional.of(cancelled(run, pipe, step));
    }
  }

  private static OptionalLong total(JsonObject message) {
    return message.members().get("total") instanceof JsonInteger value
        ? OptionalLong.of(value.value())
        : OptionalLong.empty();
  }

  /// A job that ended `done` lets the next start. One that did not ends the run and keeps its own
  /// directory and saved result, with no other directory of the run.
  private Optional<ExitCode> ended(
      Run run, Step step, String job, JsonObject result, List<Done> done) throws IOException {
    String outcome = ((JsonString) Objects.requireNonNull(result.members().get("outcome"))).value();
    if (outcome.equals("done")) {
      done.add(new Done(step, job, result, solved(result), store(result, job)));
      return Optional.empty();
    }

    run.ledger().retain();
    for (Done earlier : done) run.ledger().remove(earlier.job());
    var cause = outcome.equals("stopped") ? Cause.STOPPED : Cause.SOLVER_FAILED;
    run.events()
        .emit(
            new Event.StaleSolveRefused(
                List.of(solve(cause, step.element())), Optional.of(result)));
    return Optional.of(ExitCode.REFUSED);
  }

  /// The run ends with the cancellation of a job. The ledger removes every directory of the run.
  private ExitCode cancelled(Run run, WorkerPipe pipe, Step step) throws IOException {
    if (pipe.cancel() == WorkerPipe.Cancellation.TIMED_OUT) {
      run.events()
          .emit(
              new Event.Failed(
                  new Event.Fault.Engine(
                      "cancel_timeout", "worker did not end after cancellation")));
      return ExitCode.ENGINE_FAULT;
    }
    return refuse(run.events(), List.of(solve(Cause.CANCELLED, step.element())));
  }

  /// Saves the results of the jobs together once every job is done, and offers them as one set.
  private ExitCode finish(Run run, List<Done> done) throws IOException {
    var ids = new ArrayList<JsonValue>();
    done.forEach(job -> ids.add(new JsonString(job.job())));
    byte[] review = lined(new JsonObject(Map.of("jobs", new JsonArray(ids))));

    var reviewed = new ArrayList<Event.StaleSolveFinished.Reviewed>();
    for (Done job : done) {
      Path directory = run.site().resolve(job.directory());
      Files.write(directory.resolve("result.json"), lined(job.result()));
      Files.write(directory.resolve("review.json"), review);
      reviewed.add(new Event.StaleSolveFinished.Reviewed(job.step().element(), job.result()));
    }

    run.ledger().retain();
    run.events().emit(new Event.StaleSolveFinished(reviewed));
    return ExitCode.FINISHED;
  }

  private static String text(JsonObject object, String member) {
    return ((JsonString) Objects.requireNonNull(object.members().get(member))).value();
  }

  private static List<JsonValue> items(JsonObject object, String member) {
    return ((JsonArray) Objects.requireNonNull(object.members().get(member))).elements();
  }

  /// The canonical bytes of an object and a line feed, as a saved file holds them.
  private static byte[] lined(JsonObject value) {
    byte[] bytes = CanonicalJson.write(value);
    var lined = Arrays.copyOf(bytes, bytes.length + 1);
    lined[bytes.length] = '\n';
    return lined;
  }

  /// The request for one job: the checkpoint, the solver, the member texts, and what the jobs
  /// before it proposed and staged.
  private static Map<String, JsonValue> request(Run run, Step step, List<Done> done) {
    var members = new LinkedHashMap<String, JsonValue>();
    members.put("checkpoint", run.checkpoint());
    members.put(COMPONENT, new JsonString(step.solver().component()));
    members.put(ELEMENT, new JsonString(step.element()));
    members.put(SOLVER, new JsonString(step.solver().name()));

    members.put("stale", JsonBoolean.TRUE);
    members.put("texts", texts(run));
    members.put("solved", proposals(done));
    members.put("store", staged(step, done));
    return members;
  }

  /// The member texts of every element of the capture.
  private static JsonObject texts(Run run) {
    var texts = new TreeMap<String, JsonValue>(CodePointOrder.INSTANCE);
    run.captured()
        .texts()
        .forEach((element, bytes) ->
            texts.put(element, new JsonString(new String(bytes, StandardCharsets.UTF_8))));
    return new JsonObject(texts);
  }

  /// The staged envelope each earlier job proposed, by its element and the member it fills.
  private static JsonObject proposals(List<Done> done) {
    var solved = new TreeMap<String, JsonValue>(CodePointOrder.INSTANCE);
    for (Done earlier : done) {
      earlier
          .solved()
          .ifPresent(member ->
              solved.put(
                  earlier.step().element(),
                  new JsonObject(
                      Map.of(member, new JsonString(earlier.directory() + "/solution")))));
    }
    return new JsonObject(solved);
  }

  /// The store files the earlier jobs of the step's component staged, the latest job's where
  /// several staged one path.
  private static JsonObject staged(Step step, List<Done> done) {
    var store = new TreeMap<String, JsonValue>(CodePointOrder.INSTANCE);
    for (Done earlier : done) {
      if (!earlier.step().solver().component().equals(step.solver().component())) continue;
      for (String file : earlier.store()) {
        store.put(file, new JsonString(earlier.directory() + "/store/" + file));
      }
    }
    return new JsonObject(store);
  }

  /// The member of the element's proposed solved file, from the destination its edit names.
  private static Optional<String> solved(JsonObject result) {
    if (!(result.members().get("edit") instanceof JsonObject edit)) return Optional.empty();
    var uri = text((JsonObject) items(edit, "documentChanges").getFirst(), "newUri");
    String file = uri.substring(uri.lastIndexOf('/') + 1);
    return Optional.of(file.substring(file.lastIndexOf('.') + 1));
  }

  /// The paths of the store files a job staged, below its own store directory.
  private static List<String> store(JsonObject result, String job) {
    String prefix = JOBS + job + "/store/";
    var paths = new TreeSet<String>(CodePointOrder.INSTANCE);
    for (JsonValue file : items(result, "files")) {
      String path = ((JsonString) file).value();
      if (path.startsWith(prefix)) paths.add(path.substring(prefix.length()));
    }
    return List.copyOf(paths);
  }

  /// The job id: the inputs of a single solve's, with the ownership number of this run.
  private static String id(Run run, Step step, String binding) {
    return Fingerprint.of(
            new JsonObject(
                Map.of(
                    COMPONENT,
                    new JsonString(step.solver().component()),
                    SOLVER,
                    new JsonString(step.solver().name()),
                    ELEMENT,
                    new JsonString(step.element()),
                    "snapshot",
                    new JsonString(binding),
                    "serve",
                    new JsonInteger(run.ledger().number()))))
        .digits();
  }

  /// Asks a worker for the solvers of the captured generation and the elements in locked libraries.
  private Optional<Listing> list(Path site, JsonObject checkpoint) throws IOException {
    var worker = childStart.start(site, inputs);
    try (var pipe = new WorkerPipe(worker)) {
      pipe.send(Map.of("checkpoint", checkpoint, "list", JsonNull.NULL));
      var reply = pipe.takeUninterrupted(interrupted);
      if (!(reply.members().get("solvers") instanceof JsonArray solvers)) return Optional.empty();

      var offered = new ArrayList<Offered>();
      for (JsonValue value : solvers.elements()) {
        var solver = (JsonObject) value;
        var kinds = new TreeSet<String>(CodePointOrder.INSTANCE);
        items(solver, "kinds").forEach(kind -> kinds.add(((JsonString) kind).value()));
        offered.add(new Offered(text(solver, COMPONENT), text(solver, "name"), kinds));
      }

      var locked = new TreeSet<String>(CodePointOrder.INSTANCE);
      items(reply, "locked").forEach(name -> locked.add(((JsonString) name).value()));
      return Optional.of(new Listing(offered, locked));
    }
  }

  /// Compiles the site without letting an interruption stop the compile.
  private StandaloneCapture.Captured compile(Path site) throws ExecutionException {
    var task = new FutureTask<>(() -> StandaloneCapture.compile(site, inputs));
    Thread.ofPlatform().daemon().start(task);
    while (true) {
      try {
        return task.get();
      } catch (InterruptedException failure) {
        interrupted.set(true);
      }
    }
  }

  /// Notes an interruption delivered to the thread, which clears it so that no later file write of
  /// the run is cut short by it.
  private void noteInterruption() {
    if (Thread.interrupted()) interrupted.set(true);
  }

  /// The findings of the compile that are errors or wait for a solve, in the compile's order.
  private static List<Finding> blocking(EditorResult result) {
    return result.findings().stream()
        .filter(diagnostic -> diagnostic.standing() != Finding.Standing.WARNING)
        .map(EditorResult.Diagnostic::finding)
        .toList();
  }

  private static List<Finding> withLoops(List<Finding> compiled, List<List<String>> loops) {
    var findings = new ArrayList<>(compiled);
    for (var loop : loops) findings.add(named(Cause.CYCLE, String.join(", ", loop)));
    return findings;
  }

  /// The elements the compile reports as pending whose kind declares a solved member.
  private static Set<String> toSolve(EditorResult result) {
    var solvable = new TreeSet<String>(CodePointOrder.INSTANCE);
    var bound = result.bound().orElseThrow();
    var kinds = result.metadata().orElseThrow().kinds();
    for (var element : bound.elements()) {
      boolean solved =
          kinds.stream()
              .filter(kind -> kind.component().equals(element.component()))
              .filter(kind -> kind.name().equals(element.kind()))
              .anyMatch(kind -> kind.solved().filter(members -> !members.isEmpty()).isPresent());
      if (solved) solvable.add(element.name());
    }

    var pending = new TreeSet<String>(CodePointOrder.INSTANCE);
    for (var diagnostic : result.findings()) {
      if (diagnostic.standing() == Finding.Standing.PENDING
          && diagnostic.finding() instanceof Finding.Named named
          && solvable.contains(named.name())) pending.add(named.name());
    }
    return pending;
  }

  private ExitCode refuse(EventSink events, List<Finding> findings) {
    events.emit(new Event.StaleSolveRefused(findings, Optional.empty()));
    return ExitCode.REFUSED;
  }

  private static Finding solve(Cause cause, String element) {
    return new Finding.Named(Code.SOLVE, cause, Place.NONE, element);
  }

  private static Finding named(Cause cause, String name) {
    return new Finding.Named(Code.STALE_SOLVE, cause, Place.NONE, name);
  }
}
