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
import java.util.concurrent.Callable;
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
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.editor.EditorInputs;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.layout.WorldFormat;
import org.assemblyengine.engine.solve.StaleOrder;
import org.assemblyengine.lsp.StandaloneCapture;
import org.assemblyengine.serve.JobLedger;
import org.assemblyengine.serve.ToolBinding;

/// Solves every pending element of a saved site as one review set: it compiles and captures the
/// site once, orders the elements by the digests they read, and runs one job for each, each against
/// the proposals of the jobs before it.
final class StaleSolve {
  private static final String COMPONENT = "component";
  private static final String ELEMENT = "element";
  private static final String SOLVER = "solver";

  private final StandaloneWorkers workers;
  private final EditorInputs inputs;
  private final JobPaths paths;
  private final AtomicBoolean interrupted = new AtomicBoolean();

  /// A job that ended `done`: what a later job captures of it and what the review set holds.
  ///
  /// @param solved the name in the job directory of each solved file the job's offer holds, by the
  ///   member it fills
  /// @param designs the text of each design file the job's offer edits, by path
  private record Done(
      StaleSchedule.Step step,
      String job,
      String directory,
      JsonObject result,
      Optional<JsonObject> evidence,
      Map<String, String> solved,
      List<String> store,
      Map<String, String> designs) {}

  /// The setting of a run: the capture, its member texts and the number of the ownership file. The
  /// capture is made again when a job's offer edits the design.
  private record Run(
      Path site,
      EventSink events,
      StandaloneCapture.Captured captured,
      JsonObject checkpoint,
      JobLedger ledger,
      Engine.ProposalCompiles proposals) {
    Run recaptured(StandaloneCapture.Captured next) {
      return new Run(site, events, next, next.checkpoint().orElseThrow(), ledger, proposals);
    }
  }

  /// A previously verified input can become stale between its own solve and a later reader. Check
  /// every prefix, since an input can first become current in this very review.
  static final class Waiting {
    private StaleOrder graph;
    private final Map<String, Set<String>> waits = new LinkedHashMap<>();
    private final Map<String, List<JsonObject>> attempts = new LinkedHashMap<>();
    private final boolean values;
    private final TreeSet<String> marked = new TreeSet<>(CodePointOrder.INSTANCE);
    private final Map<CurrentCheck.Input, Transition> spoiled = new LinkedHashMap<>();
    private final List<Transition> retained = new ArrayList<>();
    private final Map<String, String> deferred = new LinkedHashMap<>();
    private EditorResult current;
    private boolean hasPublishers;

    /// The first change that made a verified input stale belongs to this exact proposal.
    private record Transition(int index, JsonObject inputs) {}

    /// Keep even empty marks so a design edit can introduce a publisher.
    Waiting(EditorResult initial, List<StaleSchedule.Step> steps) {
      this(
          initial,
          steps,
          StaleOrder.of(initial.bound().orElseThrow().elements(), initial.metadata().orElseThrow()),
          List.of());
    }

    /// The feature is selected by the world before any solver is started. Keep the current graph
    /// and any discovered waits for this run alone.
    private Waiting(
        EditorResult initial,
        List<StaleSchedule.Step> steps,
        StaleOrder graph,
        List<String> features) {
      var metadata = initial.metadata().orElseThrow();
      this.graph = graph;
      values = features.contains(WorldFormat.PUBLISHED_VALUES);
      for (var step : steps) {
        var element = SolveChanges.element(initial, step.element());
        var kind = SolveInputsProof.kind(metadata, element);
        if (CurrentCheck.marked(kind)) {
          marked.add(step.element());
          if (CurrentCheck.hasPublishers(kind, element)) hasPublishers = true;
        }
      }
      current = initial;
    }

    /// Solved files alone cannot change which names a reference resolves to.
    boolean needsLowering(Map<String, String> designs) {
      return values || hasPublishers || (!designs.isEmpty() && !marked.isEmpty());
    }

    private boolean checks(String target) {
      return hasPublishers && marked.contains(target);
    }

    /// Check a saved reader against the staged prefix before selecting its solver.
    private boolean resolved(String target, List<Done> done) {
      if (!values || done.isEmpty()) return false;
      var bound = current.bound().orElseThrow();
      var pending =
          StaleSchedule.toSolve(
              current.blocking().findings(), bound.elements(), current.metadata().orElseThrow());
      var solved = SolveChanges.element(current, target).solved();
      return !pending.contains(target)
          && solved.containsValue(EditorResult.SolveState.CURRENT)
          && !solved.containsValue(EditorResult.SolveState.STALE)
          && !solved.containsValue(EditorResult.SolveState.INVALID);
    }

    /// Keep discovered waits until the reader stages its own replacement.
    private Optional<Finding> waitFor(
        String target, Set<String> producers, List<StaleSchedule.Step> pending) {
      var ordering = ordering();
      var loops = ordering.loops();
      if (!loops.isEmpty()) {
        return Optional.of(StaleSchedule.named(Cause.CYCLE, String.join(", ", loops.getFirst())));
      }
      for (var producer : producers) {
        if (pending.stream().noneMatch(step -> step.element().equals(producer))) {
          return Optional.of(
              Finding.Named.refused(
                  Place.NONE,
                  target,
                  "Solve " + producer + " first. " + waitReason(target, producer)));
        }
      }
      var steps = new LinkedHashMap<String, StaleSchedule.Step>();
      pending.forEach(step -> steps.put(step.element(), step));
      pending.clear();
      ordering
          .order(steps.keySet())
          .forEach(name -> pending.add(Objects.requireNonNull(steps.get(name))));
      return Optional.empty();
    }

    /// Keep all blocked reads through retries, even when a later attempt changes its sources.
    private void blocked(String reader, JsonObject sources) {
      attempts.computeIfAbsent(reader, _ -> new ArrayList<>()).add(sources);
      waits.put(reader, sources.members().keySet());
    }

    /// Report the source's exact blocked rows when the run cannot make progress.
    private String waitReason(String target, String producer) {
      var history = Objects.requireNonNull(attempts.get(target));
      var answer = Objects.requireNonNull(history.getLast().members().get(producer));
      return ((JsonString) answer).value();
    }

    /// Merge each unresolved wait with the current accepted and staged edges.
    private StaleOrder ordering() {
      return graph.withDependencies(waits);
    }

    /// Retains the fact that the prerequisite was verified even after a later edit spoils it.
    Optional<Finding> advance(EditorResult next, int index, CurrentCheck.Proposal proposal) {
      hasPublishers = false;
      for (String target : marked) {
        if (deferred.containsKey(target)) continue;
        try {
          for (var input : CurrentCheck.inputs(next, target)) {
            hasPublishers = true;
            advance(next, index, input, proposal);
          }
        } catch (IllegalArgumentException invalid) {
          return Optional.of(CurrentCheck.refusal(target, invalid));
        }
      }
      current = next;
      return Optional.empty();
    }

    /// A different publisher may still be absent at the point this one becomes stale.
    private void advance(
        EditorResult next, int index, CurrentCheck.Input input, CurrentCheck.Proposal proposal) {
      var failure = CurrentCheck.failure(next, input);
      if (failure.isEmpty() || !failure.orElseThrow().stale()) {
        spoiled.remove(input);
      } else if (CurrentCheck.spoiled(current, next, input, failure.orElseThrow(), proposal)) {
        var evidence = input.evidence(current, next, failure.orElseThrow());
        spoiled.put(input, new Transition(index, evidence));
      }
    }

    /// A deferred reader still needs a guard, even if all the proposals came from ordinary jobs.
    JsonObject retain(int index, JsonObject proof) {
      var waiting =
          retained.stream()
              .filter(change -> change.index() == index)
              .<JsonValue>map(Transition::inputs)
              .toList();
      if (waiting.isEmpty()) return proof;
      var draft = new LinkedHashMap<>(proof.members());
      var facts = (JsonObject) Objects.requireNonNull(draft.get("acceptance"));
      var acceptance = new LinkedHashMap<>(facts.members());
      acceptance.put("deferred", new JsonArray(waiting));
      draft.put("acceptance", new JsonObject(acceptance));
      return new JsonObject(draft);
    }

    /// Only a verified reader can wait on a newly stale prerequisite. A missing answer, a refusal
    /// or an input never established by this run must still refuse the review.
    Optional<Finding> check(String target) {
      if (checks(target)) {
        try {
          var refusal = checkInputs(target);
          if (refusal.isPresent() || deferred.containsKey(target)) return refusal;
        } catch (IllegalArgumentException invalid) {
          return Optional.of(CurrentCheck.refusal(target, invalid));
        }
      }
      for (var earlier : deferred.entrySet()) {
        if (graph.reaches(target, earlier.getKey())) {
          deferred.put(target, earlier.getValue());
          return Optional.empty();
        }
      }
      return Optional.empty();
    }

    /// A waiting dependency cannot excuse a missing answer on another branch of the graph.
    private Optional<Finding> checkInputs(String target) {
      String waiting = "";
      for (var input : CurrentCheck.inputs(current, target)) {
        var failure = CurrentCheck.failure(current, input);
        if (failure.isEmpty()) continue;
        var blocked = failure.orElseThrow();
        var transition = spoiled.get(input);
        if (blocked.stale() && transition != null) {
          retained.add(transition);
          if (waiting.isEmpty()) waiting = input.publisher();
        } else if (deferred.containsKey(input.publisher())) {
          if (waiting.isEmpty()) waiting = deferred.get(input.publisher());
        } else {
          return Optional.of(blocked.finding());
        }
      }
      if (!waiting.isEmpty()) deferred.put(target, waiting);
      return Optional.empty();
    }
  }

  StaleSolve(StandaloneWorkers workers, EditorInputs inputs, JobPaths paths) {
    this.workers = workers;
    this.inputs = inputs;
    this.paths = paths;
  }

  /// Runs the command, leaving the interruption it met outside a job on the thread when it ends.
  ExitCode run(EventSink events) throws IOException, ExecutionException, InterruptedException {
    try {
      events.emit(new Event.StaleSolveStarted());
      return execute(paths.root(), events);
    } finally {
      if (interrupted.get()) Thread.currentThread().interrupt();
    }
  }

  /// Compiles once, then refuses or runs, by the order of the checks of the contract.
  private ExitCode execute(Path site, EventSink events)
      throws IOException, ExecutionException, InterruptedException {
    var captured = compile(Map.of());
    events.capture(captured.result());
    var result = captured.result();
    var compiled = result.blocking().findings();
    if (result.bound().isEmpty() || result.metadata().isEmpty()) return refuse(events, compiled);

    var schedule =
        StaleSchedule.order(
            compiled,
            result.bound().orElseThrow().elements(),
            result.metadata().orElseThrow(),
            ValueOrder.of(paths, result));
    if (!schedule.refused().isEmpty()) return refuse(events, schedule.refused());

    if (schedule.elements().isEmpty()) {
      events.emit(
          new Event.StaleSolveFinished(List.of(), List.of(), List.of(), false, unchecked(result)));
      return ExitCode.FINISHED;
    }
    return solveOrdered(site, events, captured, schedule.elements());
  }

  /// The elements that may wait for a solve where the compile lowered nothing, in code point order.
  /// Only a lowering finds what waits, and it needs a stored snapshot and registry.
  private static List<String> unchecked(EditorResult result) {
    if (result.blocking().lowered()) return List.of();
    var kinds = result.metadata().orElseThrow().kinds();
    return result.bound().orElseThrow().elements().stream()
        .filter(element -> kinds.stream().anyMatch(kind -> solves(kind, element)))
        .map(EditorResult.Element::name)
        .sorted(CodePointOrder.INSTANCE)
        .toList();
  }

  private static boolean solves(EditorResult.Kind kind, EditorResult.Element element) {
    return kind.component().equals(element.component())
        && kind.name().equals(element.kind())
        && !kind.solved().orElseThrow().isEmpty();
  }

  /// Checks what the run needs before any job, then runs the jobs.
  private ExitCode solveOrdered(
      Path site, EventSink events, StandaloneCapture.Captured captured, List<String> order)
      throws IOException, ExecutionException, InterruptedException {
    if (captured.checkpoint().isEmpty())
      return refuse(
          events, List.of(StaleSchedule.solve(Cause.INCOMPLETE_CAPTURE, order.getFirst())));
    var checkpoint = captured.checkpoint().orElseThrow();

    try (var lease = workers.acquire(site, inputs)) {
      return select(site, events, captured, order, checkpoint, lease);
    }
  }

  /// Checks the whole schedule before allocating the ledger or starting any job.
  private ExitCode select(
      Path site,
      EventSink events,
      StandaloneCapture.Captured captured,
      List<String> order,
      JsonObject checkpoint,
      StandaloneWorkers.Lease lease)
      throws IOException, ExecutionException, InterruptedException {
    var listing = list(lease.pipe(), site, checkpoint);
    if (listing.isEmpty())
      return refuse(
          events, List.of(StaleSchedule.solve(Cause.INCOMPLETE_CAPTURE, order.getFirst())));
    var bound = captured.result().bound().orElseThrow();
    var elements = bound.elements();
    var selection =
        StaleSchedule.select(
            paths.assembly(),
            elements,
            order,
            listing.orElseThrow(),
            bound.authoring().orElseThrow());
    if (!selection.refused().isEmpty()) {
      events.emit(
          new Event.StaleSolveRefused(selection.refused(), Optional.empty(), selection.alone()));
      return ExitCode.REFUSED;
    }

    noteInterruption();
    if (interrupted.get()) {
      return refuse(events, List.of(StaleSchedule.solve(Cause.CANCELLED, order.getFirst())));
    }
    return jobs(site, events, captured, checkpoint, selection.steps(), lease);
  }

  /// Runs the jobs one at a time, each against the proposals of the jobs before it.
  private ExitCode jobs(
      Path site,
      EventSink events,
      StandaloneCapture.Captured captured,
      JsonObject checkpoint,
      List<StaleSchedule.Step> steps,
      StandaloneWorkers.Lease lease)
      throws IOException, ExecutionException, InterruptedException {
    try (var ledger = paths.ledger();
        var owned = lease) {
      var run = new Run(site, events, captured, checkpoint, ledger, new Engine.ProposalCompiles());
      var previous = LastStale.read(paths, captured.result().bound().orElseThrow());
      var done = new ArrayList<Done>();
      var waiting = waiting(captured.result(), steps);
      var queue = new ArrayList<>(steps);
      while (!queue.isEmpty()) {
        var step = queue.removeFirst();
        if (waiting.resolved(step.element(), done)) continue;
        noteInterruption();
        if (interrupted.get())
          return refuse(events, List.of(StaleSchedule.solve(Cause.CANCELLED, step.element())));

        // A later job sees exactly what it would see once the earlier offers were accepted, which
        // for a changed design takes binding it again.
        if (editedLast(done)) {
          var next = compile(designs(done));
          if (next.checkpoint().isEmpty()) {
            var refusal = StaleSchedule.solve(Cause.INCOMPLETE_CAPTURE, step.element());
            return refuse(events, List.of(refusal));
          }
          run = run.recaptured(next);
          events.capture(next.result());
          owned.pipe().forgetCapture();
          noteInterruption();
        }

        var refusal = waiting.check(step.element());
        if (refusal.isPresent()) return refuse(events, List.of(refusal.orElseThrow()));
        if (waiting.deferred.containsKey(step.element())) continue;
        var request = new JsonObject(request(run, step, done, waiting));
        var changed = checkInputs(run, step, request, waiting);
        if (changed.isPresent()) return refuse(events, List.of(changed.orElseThrow()));
        var ended = job(owned.beforeJob(site, inputs), run, step, done, request, waiting);
        if (ended.isPresent()) return ended.orElseThrow();
        var source = waiting.waits.get(step.element());
        if (source != null) {
          queue.add(step);
          var blocked = waiting.waitFor(step.element(), source, queue);
          if (blocked.isPresent()) return refuse(events, List.of(blocked.orElseThrow()));
          continue;
        }
        var invalid = advance(run, done, waiting, step.element());
        if (invalid.isPresent()) return refuse(events, List.of(invalid.orElseThrow()));
      }

      if (owned.shared()) owned.pipe().releaseCapture(interrupted);
      else workers.close();
      var projection = pending(run, done, waiting);
      noteInterruption();
      var exit = finish(run, done, projection, previous, waiting);
      if (exit == ExitCode.FINISHED) owned.completed();
      return exit;
    }
  }

  /// Build the graph for the one selected world before choosing the first step.
  private Waiting waiting(EditorResult result, List<StaleSchedule.Step> steps) throws IOException {
    var layout = paths.layout();
    return new Waiting(
        result,
        steps,
        ValueOrder.of(paths, result),
        layout == null ? List.of() : layout.features());
  }

  private static boolean editedLast(List<Done> done) {
    return !done.isEmpty() && !done.getLast().designs().isEmpty();
  }

  /// Compare the worker's actual overlay with the prefix that established its prerequisites.
  private static Optional<Finding> checkInputs(
      Run run, StaleSchedule.Step step, JsonObject request, Waiting waiting) throws IOException {
    if (!waiting.checks(step.element())) return Optional.empty();
    var overlay = StandaloneWorker.overlay(run.site(), request);
    var binding = overlay.apply(ToolBinding.read(run.checkpoint()));
    try {
      SolveInputsProof.check(waiting.current, binding, step.element());
      return Optional.empty();
    } catch (IllegalArgumentException changed) {
      CommandLog.refused("the inputs of a solve changed", changed);
      return Optional.of(
          Finding.Named.refused(
              Place.NONE,
              step.element(),
              Objects.toString(changed.getMessage(), "changed inputs")));
    }
  }

  /// Recheck the complete proposed prefix before a staged solution may supply another job.
  private Optional<Finding> advance(Run run, List<Done> done, Waiting waiting, String element)
      throws IOException, ExecutionException {
    if (!waiting.needsLowering(done.getLast().designs())) return Optional.empty();
    var proposal = new CurrentCheck.Proposal(element, done.getLast().solved().keySet());
    var invalid = waiting.advance(compileProposals(run, done), done.size() - 1, proposal);
    if (invalid.isPresent() || !waiting.values) return invalid;
    waiting.graph = ValueOrder.of(paths, waiting.current);
    var loops = waiting.ordering().loops();
    if (!loops.isEmpty()) {
      return Optional.of(StaleSchedule.named(Cause.CYCLE, String.join(", ", loops.getFirst())));
    }
    return Optional.empty();
  }

  /// The design texts that the offers of the done jobs leave, the latest job's where several edited
  /// one file.
  private static Map<String, String> designs(List<Done> done) {
    var designs = new TreeMap<String, String>(CodePointOrder.INSTANCE);
    done.forEach(job -> designs.putAll(job.designs()));
    return designs;
  }

  /// The elements that would be left to solve once the whole set is accepted. A run solves every
  /// element that is pending before it, so there are none unless an offer edits the design or
  /// leaves out a solved file, which can then still be absent or stale.
  record Projection(List<String> pending, Optional<EditorResult.Bound> bound) {}

  /// Keep the proposed compile's inputs for comparison with the next run's capture.
  private Projection pending(Run run, List<Done> done, Waiting waiting)
      throws IOException, ExecutionException {
    boolean lowered = waiting.needsLowering(done.getLast().designs());
    if (!lowered && designs(done).isEmpty() && done.stream().noneMatch(job -> leavesOut(run, job)))
      return new Projection(List.of(), Optional.empty());
    var result = lowered ? waiting.current : compileProposals(run, done);
    if (result.bound().isEmpty() || result.metadata().isEmpty())
      return new Projection(List.of(), Optional.empty());
    var pending =
        StaleSchedule.toSolve(
            result.blocking().findings(),
            result.bound().orElseThrow().elements(),
            result.metadata().orElseThrow());
    pending.addAll(waiting.deferred.keySet());
    return new Projection(List.copyOf(pending), result.bound());
  }

  /// Lower the complete prefix, including solved files that changed without a design edit.
  private EditorResult compileProposals(Run run, List<Done> done)
      throws IOException, ExecutionException {
    var designs = designs(done);

    var buffers = new LinkedHashMap<String, byte[]>();
    designs.forEach((path, text) -> buffers.put(path, text.getBytes(StandardCharsets.UTF_8)));
    var solved = new LinkedHashMap<String, byte[]>();
    for (Done job : done) {
      for (var file : job.solved().entrySet()) {
        String element = job.step().element();
        String path = WorkerResult.destination(element, file.getKey());
        solved.put(
            path, Files.readAllBytes(run.site().resolve(job.directory()).resolve(file.getValue())));
      }
    }

    return uninterrupted(() -> run.proposals().compile(paths.engine(), inputs, buffers, solved));
  }

  /// Whether the offer of a job holds no file for one of the solved members of its element.
  private static boolean leavesOut(Run run, Done job) {
    var compiled = run.captured().result();
    var element =
        compiled.bound().orElseThrow().elements().stream()
            .filter(value -> value.name().equals(job.step().element()))
            .findFirst()
            .orElseThrow();
    return compiled.metadata().orElseThrow().kinds().stream()
        .filter(kind -> kind.component().equals(element.component()))
        .filter(kind -> kind.name().equals(element.kind()))
        .flatMap(kind -> kind.solved().orElseThrow().stream())
        .anyMatch(member -> !job.solved().containsKey(member));
  }

  /// Runs the job of one step. Gives the exit when the run ends with it, and nothing when its job
  /// is done and the next may start.
  private Optional<ExitCode> job(
      WorkerPipe pipe,
      Run run,
      StaleSchedule.Step step,
      List<Done> done,
      JsonObject request,
      Waiting waiting)
      throws IOException, InterruptedException {
    pipe.stale(run.site(), run.checkpoint(), request.members());
    var first = pipe.takeUninterrupted(interrupted);
    if (first.members().get("refused") instanceof JsonString refused) {
      var cause = Cause.valueOf(refused.value().toUpperCase(Locale.ROOT));
      return Optional.of(refuse(run.events(), List.of(StaleSchedule.solve(cause, step.element()))));
    }
    // Every job loads the parts afresh, so one that loaded for the list can still fail here.
    if (first.members().get("unloaded") instanceof JsonArray unloaded) {
      return Optional.of(refuse(run.events(), UnloadedParts.read(unloaded)));
    }

    String job = id(run, step, text(first, "ready"));
    run.ledger().register(job);
    noteInterruption();
    if (interrupted.get())
      return Optional.of(
          refuse(run.events(), List.of(StaleSchedule.solve(Cause.CANCELLED, step.element()))));

    pipe.send(Map.of("job", new JsonString(job)));
    return await(run, pipe, step, job, done, waiting);
  }

  /// Follows the worker through one job: progress as it comes, then its result.
  private Optional<ExitCode> await(
      Run run,
      WorkerPipe pipe,
      StaleSchedule.Step step,
      String job,
      List<Done> done,
      Waiting waiting)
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
          if (waiting.values && message.members().get("waitingFor") instanceof JsonObject sources) {
            run.ledger().remove(job);
            waiting.blocked(step.element(), sources);
            return Optional.empty();
          }
          waiting.waits.remove(step.element());
          return ended(run, step, job, result, message, done);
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

  /// The design texts a worker sends with the result of a job whose offer edits the design.
  private static Map<String, String> edited(JsonObject message) {
    var designs = new LinkedHashMap<String, String>();
    if (message.members().get("design") instanceof JsonObject held) {
      held.members().forEach((path, text) -> designs.put(path, ((JsonString) text).value()));
    }
    return designs;
  }

  /// A job that ended `done` lets the next start. One that did not ends the run and keeps its own
  /// directory and saved result, with no other directory of the run.
  private Optional<ExitCode> ended(
      Run run,
      StaleSchedule.Step step,
      String job,
      JsonObject result,
      JsonObject message,
      List<Done> done)
      throws IOException {
    String outcome = ((JsonString) Objects.requireNonNull(result.members().get("outcome"))).value();
    if (outcome.equals("done")) {
      var evidence =
          Optional.ofNullable(message.members().get("evidence")).map(JsonObject.class::cast);
      done.add(
          new Done(
              step,
              job,
              paths.relative(job),
              result,
              evidence,
              solved(result),
              store(result, paths.relative(job)),
              edited(message)));
      return Optional.empty();
    }

    run.events().stops(message, result);
    return failed(run, step, result, done);
  }

  /// A refusal keeps only the report of the job that ended the run.
  private static Optional<ExitCode> failed(
      Run run, StaleSchedule.Step step, JsonObject result, List<Done> done) throws IOException {
    String outcome = text(result, "outcome");
    run.ledger().retain();
    for (Done earlier : done) run.ledger().remove(earlier.job());
    var cause = outcome.equals("stopped") ? Cause.STOPPED : Cause.SOLVER_FAILED;
    run.events()
        .emit(
            new Event.StaleSolveRefused(
                List.of(StaleSchedule.solve(cause, step.element())),
                Optional.of(result),
                List.of()));
    return Optional.of(ExitCode.REFUSED);
  }

  /// The run ends with the cancellation of a job. The ledger removes every directory of the run.
  private ExitCode cancelled(Run run, WorkerPipe pipe, StaleSchedule.Step step) throws IOException {
    if (pipe.cancel() == WorkerPipe.Cancellation.TIMED_OUT) {
      CommandLog.failed("the worker did not end after cancellation");
      run.events()
          .emit(
              new Event.Failed(
                  new Event.Fault.Engine(
                      "cancel_timeout", "worker did not end after cancellation")));
      return ExitCode.ENGINE_FAULT;
    }
    return refuse(run.events(), List.of(StaleSchedule.solve(Cause.CANCELLED, step.element())));
  }

  /// Saves the results of the jobs together once every job is done, and offers them as one set.
  private ExitCode finish(
      Run run, List<Done> done, Projection projection, List<String> previous, Waiting waiting)
      throws IOException {
    List<JsonObject> results;
    try {
      results = offers(done, waiting);
    } catch (IllegalArgumentException invalid) {
      CommandLog.refused("the solved results cannot be offered for review", invalid);
      var last = done.getLast();
      var refusal =
          SolveAcceptance.failed(
              paths,
              run.ledger(),
              last.job(),
              Objects.toString(invalid.getMessage(), "invalid solve evidence"));
      return failed(run, last.step(), refusal, done.subList(0, done.size() - 1)).orElseThrow();
    }
    var ids = new ArrayList<JsonValue>();
    done.forEach(job -> ids.add(new JsonString(job.job())));
    var summary = new LinkedHashMap<String, JsonValue>();
    summary.put("jobs", new JsonArray(ids));
    if (!waiting.deferred.isEmpty()) {
      var deferred = new LinkedHashMap<String, JsonValue>();
      waiting.deferred.forEach((name, input) -> deferred.put(name, new JsonString(input)));
      summary.put("deferred", new JsonObject(deferred));
    }
    byte[] review = lined(new JsonObject(summary));

    var reviewed = new ArrayList<Event.StaleSolveFinished.Reviewed>();
    for (int index = 0; index < done.size(); index++) {
      var job = done.get(index);
      var result = results.get(index);
      Path directory = run.site().resolve(job.directory());
      Files.write(directory.resolve("result.json"), lined(result));
      Files.write(directory.resolve("review.json"), review);
      reviewed.add(new Event.StaleSolveFinished.Reviewed(job.step().element(), result));
    }

    run.ledger().retain();
    var pending = projection.pending();
    // A done job can have its edit refused after an intervening change. The review is
    // retained, but the client cannot accept that set, so it supplies no comparison.
    boolean applicable =
        reviewed.stream().allMatch(job -> job.result().members().get("edit") instanceof JsonObject);
    if (applicable) LastStale.save(paths, reviewed, projection);
    var deferred =
        waiting.deferred.entrySet().stream()
            .map(entry -> new Event.StaleSolveFinished.Deferred(entry.getKey(), entry.getValue()))
            .toList();
    run.events()
        .emit(
            new Event.StaleSolveFinished(
                reviewed,
                pending,
                deferred,
                applicable && !pending.isEmpty() && pending.equals(previous),
                List.of()));
    return ExitCode.FINISHED;
  }

  /// A guard requested by any job covers every result in the run. An ordinary run preserves its
  /// original bytes. A missing capture in a guarded run refuses the whole set.
  private List<JsonObject> offers(List<Done> done, Waiting waiting) throws IOException {
    boolean guarded =
        paths.layout() != null
            || !waiting.deferred.isEmpty()
            || done.stream()
                .flatMap(job -> job.evidence().stream())
                .anyMatch(proof ->
                    proof.members().get("acceptance") instanceof JsonObject facts
                        && SolveGuard.required(facts));
    if (!guarded) return done.stream().map(Done::result).toList();
    var drafts = new ArrayList<SolveReview.Draft>();
    for (var job : done) {
      var proof =
          job.evidence()
              .orElseThrow(() ->
                  new IllegalArgumentException("missing evidence for " + job.step().element()));
      drafts.add(new SolveReview.Draft(job.result(), waiting.retain(drafts.size(), proof)));
    }
    return SolveAcceptance.offer(paths, inputs, drafts);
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
  private static Map<String, JsonValue> request(
      Run run, StaleSchedule.Step step, List<Done> done, Waiting waiting) {
    var members = new LinkedHashMap<String, JsonValue>();
    members.put(COMPONENT, new JsonString(step.solver().component()));
    members.put(ELEMENT, new JsonString(step.element()));
    members.put(SOLVER, new JsonString(step.solver().name()));

    members.put("stale", JsonBoolean.TRUE);
    members.put("texts", texts(run));
    members.put("solved", proposals(done));
    if (waiting.values && !done.isEmpty())
      members.put("verifiedSlots", StaleOverlay.verified(waiting.current));
    members.put("store", staged(step, done));
    var designs = designs(done);
    if (!designs.isEmpty()) {
      var edited = new LinkedHashMap<String, JsonValue>();
      designs.forEach((path, text) -> edited.put(path, new JsonString(text)));
      members.put("design", new JsonObject(edited));
    }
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

  /// The staged envelopes each earlier job proposed, by its element and the member each fills.
  private static JsonObject proposals(List<Done> done) {
    var solved = new TreeMap<String, JsonValue>(CodePointOrder.INSTANCE);
    for (Done earlier : done) {
      if (earlier.solved().isEmpty()) continue;
      var members = new LinkedHashMap<String, JsonValue>();
      for (var file : earlier.solved().entrySet()) {
        String path = earlier.directory() + file.getValue();
        members.put(file.getKey(), new JsonString(path));
      }
      solved.put(earlier.step().element(), new JsonObject(members));
    }
    return new JsonObject(solved);
  }

  /// The store files the earlier jobs of the step's component staged, the latest job's where
  /// several staged one path.
  private static JsonObject staged(StaleSchedule.Step step, List<Done> done) {
    var store = new TreeMap<String, JsonValue>(CodePointOrder.INSTANCE);
    for (Done earlier : done) {
      if (!earlier.step().solver().component().equals(step.solver().component())) continue;
      for (String file : earlier.store()) {
        store.put(file, new JsonString(earlier.directory() + "store/" + file));
      }
    }
    return new JsonObject(store);
  }

  /// The staged name of each solved file the job offers, by the member it fills, from the names its
  /// edit gives.
  private static Map<String, String> solved(JsonObject result) {
    if (!(result.members().get("edit") instanceof JsonObject edit)) return Map.of();
    var staged = new TreeMap<String, String>(CodePointOrder.INSTANCE);
    for (JsonValue value : items(edit, "documentChanges")) {
      var change = (JsonObject) value;
      if (!"solvedFile".equals(text(change, "kind"))) continue;
      String source = text(change, "oldUri");
      String destination = text(change, "newUri");
      staged.put(
          destination.substring(destination.lastIndexOf('.') + 1),
          source.substring(source.lastIndexOf('/') + 1));
    }
    return staged;
  }

  /// The paths of the store files a job staged, below its own store directory.
  private static List<String> store(JsonObject result, String directory) {
    String prefix = directory + "store/";
    var paths = new TreeSet<String>(CodePointOrder.INSTANCE);
    for (JsonValue file : items(result, "files")) {
      String path = ((JsonString) file).value();
      if (path.startsWith(prefix)) paths.add(path.substring(prefix.length()));
    }
    return List.copyOf(paths);
  }

  /// The job id: the inputs of a single solve's, with the ownership number of this run.
  private static String id(Run run, StaleSchedule.Step step, String binding) {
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
  private Optional<StaleSchedule.Listing> list(WorkerPipe pipe, Path site, JsonObject checkpoint)
      throws IOException {
    pipe.stale(site, checkpoint, Map.of("list", JsonNull.NULL));
    return StaleSchedule.Listing.read(pipe.takeUninterrupted(interrupted));
  }

  /// Compiles the site, with the given design texts in place of its files.
  private StandaloneCapture.Captured compile(Map<String, String> designs)
      throws ExecutionException {
    return uninterrupted(() -> StandaloneCapture.compile(paths.engine(), inputs, designs));
  }

  /// Runs a compile without letting an interruption stop it.
  private <T> T uninterrupted(Callable<T> compile) throws ExecutionException {
    var task = new FutureTask<>(compile);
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

  private ExitCode refuse(EventSink events, List<Finding> findings) {
    events.emit(new Event.StaleSolveRefused(findings, Optional.empty(), List.of()));
    return ExitCode.REFUSED;
  }
}
