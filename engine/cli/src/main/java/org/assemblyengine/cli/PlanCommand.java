package org.assemblyengine.cli;

import java.nio.file.Path;
import java.time.Duration;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.function.Function;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.command.DigestPrefix;
import org.assemblyengine.engine.command.Planned;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Outcome;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;

/// `ae plan`: compiles the site against a stored snapshot and a stored registry dump and writes the
/// plan in `.ae/plans/`. It reads only the site and the two stored files, contacts no server and
/// loads no extension. A plan with findings of its elements is still written and the command
/// finishes, with the findings in its output; the plan blocks unless a `downgrade` block downgrades
/// each error, and apply refuses a plan that blocks. A stored file or a site file that cannot make
/// a plan refuses the command.
@Command(
    name = "plan",
    description = "Compiles the site against a stored snapshot and registry dump into a plan.",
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
      names = "--snapshot",
      order = 0,
      required = true,
      paramLabel = "<hash>",
      converter = Form.Digest.class,
      description = "The stored snapshot: its digest or a prefix of it.")
  DigestPrefix snapshot;

  @Option(
      names = "--registry",
      order = 1,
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
      order = 2,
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
      order = 3,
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
  public ExitCode run(Path site, EventSink events) {
    var started =
        new Started(
            events,
            new Event.PlanStarted(snapshot, registry),
            limit.duration().map(arming).orElse(() -> {}));
    if (limit.duration().isEmpty()) {
      started.emit();
    }

    try {
      return SiteCommand.reportingFailure(events, started::emit, () -> plan(site, events, started));
    } finally {
      // A throwable no command caught reaches the process's fault line, so the run is decided
      // before it leaves. A run that returned has decided already.
      started.emit();
    }
  }

  /// Compiles and publishes the plan. The run is decided just before the first file is written, or
  /// when the compile ends in a refusal. Only the refusal of a plan an element's solve holds up
  /// carries a solve it waits for, so that refusal says planning waits.
  private ExitCode plan(Path site, EventSink events, Started started) throws EngineIoException {
    var engine = new Engine(site);

    Outcome<Planned> outcome =
        stage.cells().isPresent()
            ? engine.planInStages(snapshot, registry, stage.cells().getAsInt(), started::emit)
            : engine.plan(snapshot, registry, started::emit);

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
    return new Event.Planned(plan.planId(), plan.path(), plan.findings(), retained);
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
