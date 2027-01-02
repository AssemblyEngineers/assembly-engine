package org.assemblyengine.cli;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.function.Function;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.WorldLayout;
import org.assemblyengine.engine.command.DigestPrefix;
import org.assemblyengine.engine.command.Planned;
import org.assemblyengine.engine.command.SharedPlanReport;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.layout.WorldView;
import org.assemblyengine.engine.world.WorldPlanning;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;

/// `ae plan`: compiles one assembly against a stored snapshot and a stored registry dump and writes
/// the plan in `.ae-world/plans/`. A plan with findings of its elements is still written and the
/// command finishes, with the findings in its output; the plan blocks unless a `downgrade` block
/// downgrades each error, and apply refuses a plan that blocks. A stored file or a design that
/// cannot make a plan refuses the command.
@Command(
    name = "plan",
    description = "Compiles an assembly against a stored snapshot and registry dump into a plan.",
    preprocessor = ArgumentOrder.Arguments.class)
final class PlanCommand implements SiteCommand {
  /// The optional maximum number of cells in a stage.
  record StageInput(OptionalInt cells) {}

  StageInput stage = new StageInput(OptionalInt.empty());

  /// The optional time limit.
  record LimitInput(Optional<Duration> duration) {}

  LimitInput limit = new LimitInput(Optional.empty());

  // Arms the timer of a limit and gives the action that decides the run. A test replaces it with
  // one that does not end its process and reads the duration it is armed with.
  Function<Duration, Runnable> arming = duration -> TimeLimit.arm(duration)::decide;

  @Option(
      names = "--assembly",
      order = 0,
      required = true,
      paramLabel = "<name>",
      converter = Form.Name.class,
      description = "The assembly to plan.")
  String assembly;

  @Option(
      names = "--snapshot",
      order = 1,
      required = true,
      paramLabel = "<hash>",
      converter = Form.Digest.class,
      description = "The stored snapshot: its digest or a prefix of it.")
  DigestPrefix snapshot;

  @Option(
      names = "--registry",
      order = 2,
      required = true,
      paramLabel = "<hash>",
      converter = Form.Digest.class,
      description = "The stored registry dump: its digest or a prefix of it.")
  DigestPrefix registry;

  // Both options below are setter methods, and the JVM does not list a class's methods in the order
  // they are declared, so `order` fixes where each stands in the usage line and the option list.
  /// Receives the converted limit, in seconds, when the option is present.
  @Option(
      names = "--time-limit",
      order = 3,
      paramLabel = "<duration>",
      converter = Form.LimitSeconds.class,
      description =
          "End the run, with exit status 5 and no output, if it takes longer than this to decide"
              + " the plan: a whole number and s, m or h, from 1s to 24h.")
  void timeLimit(int seconds) {
    limit = new LimitInput(Optional.of(Duration.ofSeconds(seconds)));
  }

  /// Receives the converted stage size when the option is present.
  @Option(
      names = "--stage",
      order = 4,
      paramLabel = "<cells>",
      converter = Form.StageCells.class,
      description =
          "Split the plan into stages of at most this many cells, 1 to "
              + Engine.MAX_STAGE_CELLS
              + ".")
  void stage(int cells) {
    stage = new StageInput(OptionalInt.of(cells));
  }

  /// Runs the command for the stored files the prefixes name, split into stages when `--stage` gave
  /// a number, and returns how it ended, after emitting the event that says so. With `--time-limit`
  /// the run prints nothing, `started` included, until it is decided, and the process ends with
  /// exit status 5 if the limit runs out first.
  @Override
  public ExitCode run(Path directory, EventSink events) {
    events.explainFindings();
    var started =
        new Started(
            events,
            new Event.PlanStarted(snapshot, registry),
            limit.duration().map(arming).orElse(() -> {}));
    try {
      return open(directory, events, started);
    } finally {
      // A throwable no command caught reaches the process's fault line, so the run is decided
      // before it leaves. A run that returned has decided already.
      started.emit();
    }
  }

  /// Resolving the world is part of the timed operation, including a refusal to open it.
  private ExitCode open(Path directory, EventSink events, Started started) {
    WorldView layout;
    try {
      layout = WorldLayout.discoverAssembly(directory, assembly);
    } catch (WorldView.Invalid invalid) {
      started.decideWithoutStarting();
      events.worldFailure(invalid);
      return ExitCode.REFUSED;
    } catch (IOException failure) {
      started.decideWithoutStarting();
      CommandLog.failed(failure);
      events.worldFailure(".", "Could not open the world.");
      return ExitCode.IO;
    }
    if (layout instanceof WorldLayout single && !single.assembly().equals(assembly)) {
      started.decideWithoutStarting();
      events.unknownAssembly(single, assembly);
      return ExitCode.REFUSED;
    }
    if (limit.duration().isEmpty()) {
      started.emit();
    }

    return SiteCommand.reportingFailure(
        events,
        started::emit,
        () ->
            layout instanceof WorldLayout single
                ? plan(single, events, started)
                : sharedPlan(layout, events, started));
  }

  /// A blocking comparison is still a published plan. Only a refusal ends without a plan.
  private ExitCode sharedPlan(WorldView layout, EventSink events, Started started)
      throws EngineIoException {
    var report =
        WorldPlanning.run(
            layout,
            snapshot,
            registry,
            stage.cells(),
            SharedPlanReport.Mode.PUBLISH,
            started::emit,
            events::capture);
    started.emit();
    events.emit(new Event.SharedPlan(report));
    return report.refused() ? ExitCode.REFUSED : ExitCode.FINISHED;
  }

  /// Compiles and publishes the plan. The run is decided just before the first file is written, or
  /// when the compile ends in a refusal. Only the refusal of a plan an element's solve holds up
  /// carries a solve it waits for, so that refusal says planning waits.
  private ExitCode plan(WorldLayout layout, EventSink events, Started started)
      throws EngineIoException {
    var engine = new Engine(layout);

    Outcome<Planned> outcome =
        engine.plan(snapshot, registry, stage.cells(), started::emit, events::capture);

    started.emit();
    if (outcome instanceof Outcome.Refused<Planned>(var findings)
        && findings.stream().anyMatch(Finding::pendingSolve)) {
      events.emit(new Event.WaitingForSolve(findings));
      return ExitCode.REFUSED;
    }

    return SiteCommand.finish(events, outcome, PlanCommand::finished);
  }

  /// A matching digest needs no text note, even when publication kept an existing plan.
  private static Event.Planned finished(Planned plan) {
    Optional<Fingerprint> retained =
        plan.publication()
            .filter(
                published -> !published.requestedSnapshot().equals(published.effectiveSnapshot()))
            .map(Planned.Publication::effectiveSnapshot);
    return new Event.Planned(
        plan.planId(), plan.path(), plan.findings(), retained, plan.unchanged());
  }

  /// The started event, which a run under a limit holds back. It goes out at the first call of
  /// [#emit], which is the instant the run is decided. The run is decided before the event is
  /// printed, so a timer that fires first ends the process with the event unprinted. Later calls do
  /// nothing.
  private static final class Started {
    private final EventSink events;
    private final Event started;
    private final Runnable decide;
    private boolean emitted;

    Started(EventSink events, Event started, Runnable decide) {
      this.events = events;
      this.started = started;
      this.decide = decide;
    }

    /// Opening failed before work started. Disarm the timer before reporting the terminal event.
    void decideWithoutStarting() {
      emitted = true;
      decide.run();
    }

    /// Decides the run and prints the started event, the first time and no other.
    void emit() {
      if (!emitted) {
        emitted = true;
        decide.run();
        events.emit(started);
      }
    }
  }
}
