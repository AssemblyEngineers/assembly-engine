package org.assemblyengine.cli;

import java.util.List;
import org.assemblyengine.engine.command.DiffOutcome;
import org.assemblyengine.engine.command.Verification;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.layout.WorldView;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.event.Level;

/// What a run of `ae` leaves in its log file, so that a command that failed can be explained later
/// from the file alone.
///
/// A person may pass the file on to someone who helps them, so a line never holds what a design
/// says or what was typed. A finding is logged as its code, its cause and its place, since its
/// message quotes the design, and a command as its words, without its options and their values. An
/// exception is logged whole.
final class CommandLog {
  // A broken design can have thousands of findings, and the first ones explain a refusal.
  private static final int FINDINGS = 20;

  private static final Logger LOG = LoggerFactory.getLogger(CommandLog.class);

  private CommandLog() {}

  /// Loads what logging an error needs while there is memory for it, for a process that may have to
  /// log that it has run out.
  static void makeReady() {
    LOG.isErrorEnabled();
  }

  /// A command begins, named by its words, such as `ae world create`.
  static void command(String name) {
    LOG.info("command: {}", name);
  }

  /// A request of a batch session has ended.
  static void requestEnded(int status) {
    LOG.info("request ended with status {}", status);
  }

  /// This process is a child of another `ae` process, with the role it was started for.
  static void child(String role) {
    LOG.info("running as the {} child process", role);
  }

  /// An exception ended what was going on.
  static void failed(Throwable thrown) {
    LOG.error("failed", thrown);
  }

  /// Something failed without an exception. The reason is fixed text.
  static void failed(String reason) {
    LOG.error("failed: {}", reason);
  }

  /// Something was refused without a finding. The reason is fixed text.
  static void refused(String reason) {
    LOG.warn("refused: {}", reason);
  }

  /// Findings refused what was going on.
  static void refused(List<Finding> findings) {
    findings(Level.WARN, "refused", findings);
  }

  /// The world could not be opened. Its reason is fixed text unless a finding gave it.
  static void refused(WorldView.Invalid invalid) {
    invalid
        .finding()
        .ifPresentOrElse(
            finding -> refused(List.of(finding)),
            () -> LOG.warn("refused: {}: {}", invalid.path(), invalid.getMessage()));
  }

  /// Nothing caught the exception, and the process ends.
  static void uncaught(Throwable thrown) {
    LOG.error("nothing caught this error, so the process ends", thrown);
  }

  /// Logs the findings of an event and the verdict of a comparison. Every other event is either the
  /// result the exit status stands for, or a failure, which is logged where it is caught because
  /// the event no longer has the exception.
  static void event(Event event) {
    switch (event) {
      case Event.Refused refused -> refused(refused.findings());
      case Event.WaitingForSolve waiting -> refused(waiting.findings());
      case Event.SolveRefused refused -> refused(refused.findings());
      case Event.StaleSolveRefused refused -> refused(refused.findings());
      case Event.RollbackBlocked blocked -> refused(blocked.declined().findings());
      case Event.ViewFailed failed -> refused(List.of(failed.finding()));
      case Event.Warned warned -> findings(Level.INFO, "warning", warned.findings());
      case Event.Planned planned -> findings(Level.INFO, "warning", planned.findings());
      case Event.Checked checked -> checked(checked.verdict());
      case Event.Diffed diffed -> diffed(diffed.verdict());
      case Event.Started _,
          Event.SettleStarted _,
          Event.Progress _,
          Event.FixStarted _,
          Event.FetchStarted _,
          Event.PruneStarted _,
          Event.FetchProgress _,
          Event.ScenePruneStarted _,
          Event.PlanStarted _,
          Event.ApplyStarted _,
          Event.RollbackStarted _,
          Event.CheckStarted _,
          Event.VerifyStarted _,
          Event.DiffStarted _,
          Event.AcceptStarted _,
          Event.RenderStarted _,
          Event.AssetsStarted _,
          Event.InfoStarted _,
          Event.QueryStarted _,
          Event.HeightsStarted _,
          Event.NoteStarted _,
          Event.ExplainStarted _,
          Event.ComponentStarted _,
          Event.ComponentFilesStarted _,
          Event.SolveStarted _,
          Event.StaleSolveStarted _,
          Event.StaleSolveJob _,
          Event.SolveProgress _,
          Event.StagesApplied _,
          Event.StagesRolledBack _,
          Event.ComponentsMet _,
          Event.Finished _,
          Event.FixFinished _,
          Event.Stored _,
          Event.SnapshotsPruned _,
          Event.SceneFilesPruned _,
          Event.Settled _,
          Event.WorldConversion _,
          Event.Applied _,
          Event.StageApplied _,
          Event.Rehearsed _,
          Event.RolledBack _,
          Event.StageRolledBack _,
          Event.Verified _,
          Event.Accepted _,
          Event.Rendered _,
          Event.Built _,
          Event.Informed _,
          Event.QueryAnswered _,
          Event.HeightsAnswered _,
          Event.Noted _,
          Event.Explained _,
          Event.SolveFinished _,
          Event.SolveApproved _,
          Event.SolveCheckRefused _,
          Event.StaleSolveFinished _,
          Event.Failed _ -> {}
    }
  }

  private static void checked(Verification verdict) {
    if (verdict instanceof Verification.NotChecked unchecked) refused(unchecked.findings());
    LOG.info("verdict of the check: {}", verdict.getClass().getSimpleName());
  }

  /// Logs the verdict by its kind alone, since what differs is a part of the design.
  private static void diffed(DiffOutcome verdict) {
    if (verdict instanceof DiffOutcome.NotChecked unchecked) {
      refused(List.of(unchecked.finding()));
    }
    LOG.info("verdict of the comparison: {}", verdict.getClass().getSimpleName());
  }

  /// Logs the first findings and how many there are beyond them.
  private static void findings(Level level, String what, List<Finding> findings) {
    findings.stream()
        .limit(FINDINGS)
        .forEach(finding ->
            LOG.atLevel(level)
                .log(
                    "{}: {} {}{}",
                    what,
                    finding.code().text(),
                    finding.cause().text(),
                    at(finding.place())));
    int left = findings.size() - FINDINGS;
    if (left > 0) LOG.atLevel(level).log("{}: and {} more findings", what, left);
  }

  /// The place as the end of a line, empty for a finding without one.
  private static String at(Place place) {
    return switch (place) {
      case Place.None _ -> "";
      case Place.WholeFile(String path) -> " in " + path;
      case Place.Position(String path, int line, int column) ->
          " at " + path + ":" + line + ":" + column;
    };
  }
}
