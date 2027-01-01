package org.assemblyengine.cli;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.assemblyengine.authoring.JobEnd;
import org.assemblyengine.authoring.SolveJob;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.command.DiffOutcome;
import org.assemblyengine.engine.command.Verification;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.layout.WorldView;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.event.Level;

/// What a run of `ae` leaves in its log file, so that a command that failed can be explained later
/// from the file alone.
///
/// A person may pass the file on to someone who helps them, so a line never holds what a design
/// says or what was typed. A finding is logged as its code, its cause and its place, since its
/// message quotes the design, and a command as its words, without its options and their values. An
/// exception is logged whole, unless the code of an extension had a part in it. That code can write
/// what the design says into a message, so such an exception is logged without any.
final class CommandLog {
  // A broken design can have thousands of findings, and the first ones explain a refusal.
  private static final int FINDINGS = 20;
  private static final int CAUSES = 10;
  private static final Pattern FINDING_REASON = Pattern.compile("AE\\d{4}");
  // The fixed reasons of a conversion are sentences. What a reader says about a damaged file is
  // not, and can name what the file holds.
  private static final Pattern FIXED_REASON = Pattern.compile("[A-Z][A-Za-z0-9 .,]*\\.");
  private static final Set<String> OWN_LOADERS = Set.of("app", "platform");

  private static final Logger LOG = LoggerFactory.getLogger(CommandLog.class);

  private CommandLog() {}

  /// Loads what logging an error needs while there is memory for it, for a process that may have to
  /// log that it has run out.
  static void makeReady() {
    LOG.isErrorEnabled();
    var thrown = new IllegalStateException();
    var _ = extensionHadAPart(thrown) + new WithoutMessages(thrown).toString();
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
    thrown("failed", thrown);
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

  /// A conversion, an undo or a recovery was refused.
  static void refused(Event.WorldConversion conversion) {
    conversion
        .refusal()
        .ifPresentOrElse(
            CommandLog::refused,
            () -> {
              if (conversion.insufficientSpace()) refused("there is too little space for staging");
              refusals(conversion.refusals());
            });
  }

  /// Logs the first refusals of a preview.
  private static void refusals(List<JsonValue> refusals) {
    for (JsonValue element : refusals.subList(0, Math.min(FINDINGS, refusals.size()))) {
      if (element instanceof JsonObject refusal
          && refusal.members().get("path") instanceof JsonString path
          && refusal.members().get("reason") instanceof JsonString reason) {
        LOG.warn("refused: {}: {}", path.value(), withoutContent(reason.value()));
      }
    }
    int left = refusals.size() - FINDINGS;
    if (left > 0) LOG.warn("refused: and {} more reasons", left);
  }

  /// A reason that is fixed text, the code alone of one that a finding gave, and for every other
  /// reason only that there is one.
  private static String withoutContent(String reason) {
    Matcher code = FINDING_REASON.matcher(reason);
    if (code.lookingAt()) return code.group();
    return FIXED_REASON.matcher(reason).matches() ? reason : "its content cannot be used";
  }

  /// A solve or a survey ended. Only a failure is logged, since every other end is a result.
  static void jobEnded(SolveJob job, JobEnd end) {
    if (!(end instanceof JobEnd.Failed)) return;
    job.thrown()
        .ifPresentOrElse(
            CommandLog::jobFailed,
            () -> failed("what the solver or the survey returned cannot be used"));
  }

  /// An exception ended a solve or a survey. Its message is left out, because the code of an
  /// extension can write a part of the design into it.
  static void jobFailed(Throwable thrown) {
    LOG.error("the solver or the survey failed: {}", new WithoutMessages(thrown));
  }

  /// The classes and stack traces of an exception and its causes. They are read only when the log
  /// asks for the text, which also handles an exception whose own methods fail.
  private record WithoutMessages(Throwable thrown) {
    @Override
    public String toString() {
      var text = new StringBuilder();
      Throwable next = thrown;
      // A chain of causes can lead back to its start.
      for (int depth = 0; next != null && depth < CAUSES; depth++) {
        if (depth > 0) text.append("\nCaused by: ");
        text.append(next.getClass().getName());
        for (StackTraceElement frame : next.getStackTrace()) text.append("\nat ").append(frame);
        next = next.getCause();
      }
      return text.toString();
    }
  }

  /// Nothing caught the exception, and the process ends.
  static void uncaught(Throwable thrown) {
    thrown("nothing caught this error, so the process ends", thrown);
  }

  private static void thrown(String what, Throwable thrown) {
    if (extensionHadAPart(thrown)) LOG.error("{}: {}", what, new WithoutMessages(thrown));
    else LOG.error(what, thrown);
  }

  /// Whether the code of an extension threw the exception or was running when it was thrown, or
  /// this holds for an exception it carries: the engine can copy the message of a cause into its
  /// own. An exception that does not show where it is from counts as well.
  private static boolean extensionHadAPart(Throwable thrown) {
    var chain = new ArrayList<Throwable>();
    chain.add(thrown);
    for (int at = 0; at < chain.size(); at++) {
      // A chain can lead back to its start.
      if (at == CAUSES) return true;
      Throwable next = chain.get(at);
      // The class comes first, since the methods of an extension's exception can do anything.
      ClassLoader loader = next.getClass().getClassLoader();
      if (loader != null && !own(loader.getName())) return true;
      StackTraceElement[] frames = next.getStackTrace();
      if (frames.length == 0) return true;
      for (StackTraceElement frame : frames) {
        // The frames of the Java runtime's core have no name here.
        String name = frame.getClassLoaderName();
        if (name != null && !own(name)) return true;
      }
      if (next.getCause() != null) chain.add(next.getCause());
      chain.addAll(List.of(next.getSuppressed()));
    }
    return false;
  }

  /// Whether the class loader is one of the Java runtime, which the engine's classes come from. An
  /// extension has a loader of its own.
  private static boolean own(@Nullable String loader) {
    return loader != null && OWN_LOADERS.contains(loader);
  }

  /// Logs the findings of an event and the verdict of a comparison. Every other event is the result
  /// the exit status stands for, or is logged by the code that creates it: a failure because the
  /// event no longer has the exception, and a conversion because only its command knows whether it
  /// counts as refused.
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
