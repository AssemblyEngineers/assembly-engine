package org.assemblyengine.cli;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.concurrent.ExecutionException;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonBoolean;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.engine.WorldLayout;
import org.assemblyengine.engine.command.DigestPrefix;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.EngineFault;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.editor.EditorInputs;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.layout.WorldView;
import org.assemblyengine.lsp.StandaloneCapture;
import org.assemblyengine.serve.JobLedger;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;

/// Runs one solver from a saved-site capture and retains its proposed result, or with `--stale`
/// runs every pending element's solver and retains the proposals as one review set.
@Command(
    name = "solve",
    description = "Runs one solver and saves its result for review.",
    customSynopsis =
        "ae solve <element> [--assembly <name>] --component <id> --solver <name> | --assembly <name> --stale [--snapshot <hash>] [--registry <hash>] [--help]",
    preprocessor = ArgumentOrder.SolveArguments.class)
final class SolveCommand implements SiteCommand {
  private final ChildStart childStart;

  /// Starts the worker for one saved-site capture.
  @FunctionalInterface
  interface ChildStart {
    /// Starts the worker in the site directory.
    Process start(Path site, EditorInputs inputs) throws IOException;
  }

  SolveCommand() {
    this((site, inputs) -> new ChildLauncher(site, inputs).startStandalone());
  }

  SolveCommand(ChildStart childStart) {
    this.childStart = childStart;
  }

  static final String HELP =
      """
      @|bold Usage:|@ ae solve ([--assembly <name>] <element> --component <id> --solver <name> | --assembly <name> --stale) [--snapshot <hash>] [--registry <hash>] [--help]
      Runs one solver and saves its result for review.
            --assembly <name>  Required for a local element name or --stale.
            --component <id>   The component that registers the solver.
            --solver <name>    The solver to run.
            --stale            Solve every pending element instead, as one review set.
            --snapshot <hash>  The stored snapshot or manifest, by a hash prefix.
            --registry <hash>  The stored registry dump, by a hash prefix.
            --help             Print this help, and run nothing. Not with --json.
      Use ae --short before the command word for one line per finding.
      """;

  @Parameters(
      index = "0",
      arity = "0..1",
      paramLabel = "<element>",
      converter = Form.Element.class,
      hidden = true)
  String element;

  @Option(
      names = "--assembly",
      order = 0,
      paramLabel = "<name>",
      converter = Form.Name.class,
      description = "Required for a local element name or --stale.")
  String assembly;

  @Option(
      names = "--component",
      order = 1,
      paramLabel = "<id>",
      converter = Form.ComponentId.class,
      description = "The component that registers the solver.")
  String component;

  @Option(
      names = "--solver",
      order = 2,
      paramLabel = "<name>",
      converter = Form.Name.class,
      description = "The solver to run.")
  String solver;

  @Option(
      names = "--stale",
      order = 3,
      description = "Solve every pending element instead, as one review set.")
  boolean stale;

  @Option(
      names = "--snapshot",
      order = 4,
      paramLabel = "<hash>",
      converter = Form.Digest.class,
      description = "The stored snapshot or manifest, by a hash prefix.")
  DigestPrefix snapshot;

  @Option(
      names = "--registry",
      order = 5,
      paramLabel = "<hash>",
      converter = Form.Digest.class,
      description = "The stored registry dump, by a hash prefix.")
  DigestPrefix registry;

  @Override
  public ExitCode run(Path site, EventSink events) {
    try (var workers = new StandaloneWorkers(childStart, StandaloneWorkers.Retention.COMMAND)) {
      return run(site, events, workers);
    }
  }

  /// Allows a sequential caller to retain a successful child across commands.
  ExitCode run(Path site, EventSink events, StandaloneWorkers workers) {
    events.explainFindings();
    var exit = execute(site, events, workers);
    if (exit != ExitCode.FINISHED) workers.close();
    return exit;
  }

  /// Report failures from admission as well as those from a running worker.
  private ExitCode execute(Path site, EventSink events, StandaloneWorkers workers) {
    try {
      var inputs = new EditorInputs(Optional.ofNullable(snapshot), Optional.ofNullable(registry));
      // Pin the root before reading any sources. A retargeted alias must never mix two sites.
      String selected = assembly == null ? element.substring(0, element.indexOf('.')) : assembly;
      var layout = WorldLayout.forSolve(WorldLayout.discoverAssembly(site.toRealPath(), selected));
      var jobs = JobPaths.world(layout);
      if (assembly != null && !layout.assembly().equals(assembly)) {
        events.unknownAssembly(layout, assembly);
        return ExitCode.REFUSED;
      }
      if (stale) return new StaleSolve(workers, inputs, jobs).run(events);
      if (assembly != null && !element.contains(".")) element = layout.scope().qualify(element);
      if (!element.startsWith(layout.assembly() + "."))
        return refuse(events, Cause.UNKNOWN_ELEMENT);
      return solveOne(jobs, events, inputs, workers);
    } catch (WorldView.Invalid invalid) {
      events.worldFailure(invalid);
      return ExitCode.REFUSED;
    } catch (IOException failure) {
      CommandLog.failed(failure);
      events.emit(
          new Event.Failed(
              new Event.Fault.Io(site.toString(), Objects.toString(failure.getMessage(), ""))));
      return ExitCode.IO;
    } catch (ExecutionException failure) {
      CommandLog.failed(failure);
      var fault = Faults.of(Objects.requireNonNullElse(failure.getCause(), failure));
      events.emit(new Event.Failed(fault));
      return fault.exitCode();
    } catch (EngineFault failure) {
      CommandLog.failed(failure);
      events.emit(new Event.Failed(Faults.of(failure)));
      return ExitCode.ENGINE_FAULT;
    } catch (IllegalArgumentException | IllegalStateException | NullPointerException failure) {
      CommandLog.failed(failure);
      events.emit(new Event.Failed(Faults.of(failure)));
      return ExitCode.ENGINE_FAULT;
    } catch (InterruptedException failure) {
      CommandLog.failed(failure);
      Thread.currentThread().interrupt();
      events.emit(new Event.Failed(Faults.of(failure)));
      return ExitCode.ENGINE_FAULT;
    }
  }

  /// Runs the one solve the line names.
  private ExitCode solveOne(
      JobPaths jobs, EventSink events, EditorInputs inputs, StandaloneWorkers workers)
      throws IOException, ExecutionException, InterruptedException {
    events.emit(new Event.SolveStarted(element, component, solver));
    var captured = StandaloneCapture.compile(jobs.engine(), inputs, Map.of());
    events.capture(captured.result());
    if (!SolveAdmission.admits(captured.result())) {
      var findings =
          captured.result().findings().stream()
              .filter(diagnostic -> diagnostic.standing() != Finding.Standing.WARNING)
              .map(diagnostic -> diagnostic.finding())
              .toList();
      events.emit(new Event.SolveRefused(findings, Optional.empty()));
      return ExitCode.REFUSED;
    }
    if (captured.checkpoint().isEmpty()) return refuse(events, Cause.INCOMPLETE_CAPTURE);

    return solve(
        jobs, events, inputs, workers, captured.checkpoint().orElseThrow(), captured.result());
  }

  /// Sends the pinned checkpoint before allocating a job and holds ownership until worker exit.
  private ExitCode solve(
      JobPaths jobs,
      EventSink events,
      EditorInputs inputs,
      StandaloneWorkers workers,
      JsonObject checkpoint,
      EditorResult captured)
      throws IOException, InterruptedException {
    Path site = jobs.root();
    try (var lease = workers.acquire(site, inputs)) {
      var pipe = lease.pipe();
      pipe.request(
          site,
          Map.of(
              "reuse",
              lease.shared() ? JsonBoolean.TRUE : JsonBoolean.FALSE,
              "checkpoint",
              checkpoint,
              "component",
              new JsonString(component),
              "element",
              new JsonString(element),
              "solver",
              new JsonString(solver)));
      JsonObject first = pipe.take();
      if (first.members().get("refused") instanceof JsonString refused)
        return refuse(events, Cause.valueOf(refused.value().toUpperCase(java.util.Locale.ROOT)));
      if (first.members().get("unloaded") instanceof JsonArray unloaded) {
        events.emit(new Event.SolveRefused(UnloadedParts.read(unloaded), Optional.empty()));
        return ExitCode.REFUSED;
      }
      String binding = ((JsonString) Objects.requireNonNull(first.members().get("ready"))).value();
      var refusal =
          SolverStore.admission(
              WorkerBinding.dataRoot(site, element),
              component,
              captured.bound().orElseThrow().elements());
      if (refusal.isEmpty()) {
        refusal = CurrentCheck.before(captured, element).map(CurrentCheck.Blocked::finding);
      }
      if (refusal.isPresent()) {
        events.emit(new Event.SolveRefused(List.of(refusal.orElseThrow()), Optional.empty()));
        return ExitCode.REFUSED;
      }

      try (var ledger = jobs.ledger()) {
        // The worker is reaped before the ownership lock is released.
        try (var owned = lease) {
          String job =
              Fingerprint.of(
                      new JsonObject(
                          Map.of(
                              "component",
                              new JsonString(component),
                              "solver",
                              new JsonString(solver),
                              "element",
                              new JsonString(element),
                              "snapshot",
                              new JsonString(binding),
                              "serve",
                              new JsonInteger(ledger.number()))))
                  .digits();
          ledger.register(job);
          pipe.send(Map.of("job", new JsonString(job)));
          var exit = await(pipe, ledger, events, jobs, inputs);
          if (exit == ExitCode.FINISHED) owned.completed();
          return exit;
        }
      }
    }
  }

  /// Emits progress and commits retention only after receiving a completed result.
  private ExitCode await(
      WorkerPipe pipe, JobLedger ledger, EventSink events, JobPaths jobs, EditorInputs inputs)
      throws IOException, InterruptedException {
    try {
      while (true) {
        JsonObject message = pipe.take();
        if (message.members().get("done") instanceof JsonInteger done) {
          var total = message.members().get("total");
          events.emit(
              new Event.SolveProgress(
                  done.value(),
                  total instanceof JsonInteger value
                      ? OptionalLong.of(value.value())
                      : OptionalLong.empty()));
        } else if (message.members().get("result") instanceof JsonObject result) {
          if (message.members().get("evidence") instanceof JsonObject evidence) {
            result = guarded(jobs, inputs, ledger, result, evidence);
          }
          ledger.retain();
          String outcome =
              ((JsonString) Objects.requireNonNull(result.members().get("outcome"))).value();
          if (outcome.equals("done")) {
            events.emit(new Event.SolveFinished(result));
            return ExitCode.FINISHED;
          }
          Cause cause = outcome.equals("stopped") ? Cause.STOPPED : Cause.SOLVER_FAILED;
          events.stops(message, result);
          events.emit(new Event.SolveRefused(List.of(finding(cause)), Optional.of(result)));
          return ExitCode.REFUSED;
        }
      }
    } catch (InterruptedException interrupted) {
      if (pipe.cancel() == WorkerPipe.Cancellation.TIMED_OUT) {
        CommandLog.failed("the worker did not end after cancellation");
        events.emit(
            new Event.Failed(
                new Event.Fault.Engine("cancel_timeout", "worker did not end after cancellation")));
        return ExitCode.ENGINE_FAULT;
      }
      return refuse(events, Cause.CANCELLED);
    }
  }

  /// A standalone guard protects the single-job review. Never retain the unguarded draft.
  private static JsonObject guarded(
      JobPaths jobs, EditorInputs inputs, JobLedger ledger, JsonObject result, JsonObject evidence)
      throws IOException {
    String id = SolveGuard.id(result);
    try {
      var draft = new SolveReview.Draft(result, evidence);
      var offered = SolveAcceptance.offer(jobs, inputs, List.of(draft)).getFirst();
      StandaloneWorker.retain(jobs.directory(id), offered);
      return offered;
    } catch (IllegalArgumentException | WorldView.Invalid invalid) {
      CommandLog.refused("the solved result cannot be offered for review", invalid);
      return SolveAcceptance.failed(
          jobs, ledger, id, Objects.toString(invalid.getMessage(), "invalid solve evidence"));
    }
  }

  private ExitCode refuse(EventSink events, Cause cause) {
    events.emit(new Event.SolveRefused(List.of(finding(cause)), Optional.empty()));
    return ExitCode.REFUSED;
  }

  private Finding finding(Cause cause) {
    return new Finding.Named(Code.SOLVE, cause, Place.NONE, element);
  }
}
