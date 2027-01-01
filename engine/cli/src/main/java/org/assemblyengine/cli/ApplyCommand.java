package org.assemblyengine.cli;

import java.nio.file.Path;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.command.ApplyMode;
import org.assemblyengine.engine.command.ApplyOutcome;
import org.assemblyengine.engine.command.DigestPrefix;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;

/// `ae apply`: applies a plan of the site, named by its id or a unique prefix of it, to a server,
/// and keeps a receipt of the transaction in the site. A sandbox is applied to after comparing its
/// settings with its live servers', which only warns, and any other server only through the live
/// gate. A refusal before the receipt is prepared leaves no trace in the site, and a dry run stops
/// before the plan is sent and leaves none either way. It loads no extension code.
@Command(
    name = "apply",
    description = {
      "Applies a plan of the world to a server and keeps a receipt of the transaction in the"
          + " world.",
      "A live apply needs a receipt note of the plan, which ae receipt note writes. A dry run needs"
          + " none.",
      ServerSetup.HELP,
      ServerSetup.GUIDE
    },
    // The plan comes first; picocli would write it after the options.
    customSynopsis = "ae apply <plan> --servers <file> --server <name> [--dry-run] [--help]",
    preprocessor = ArgumentOrder.Arguments.class)
final class ApplyCommand implements SiteCommand {
  @Parameters(
      index = "0",
      paramLabel = "<plan>",
      converter = Form.PlanPrefix.class,
      description = "The plan: p- and its id, or a prefix of it of 1 to 16 digits.")
  DigestPrefix plan;

  @Option(
      names = "--servers",
      required = true,
      paramLabel = "<file>",
      description = "The path to servers.json relative to the world root.")
  String servers;

  @Option(
      names = "--server",
      required = true,
      paramLabel = "<name>",
      description = "The server of servers.json to apply to.")
  String server;

  @Option(
      names = "--dry-run",
      description = "Make the checks of the apply before it writes, and change nothing.")
  boolean dryRun;

  /// Runs the command for the plan the prefix names against the server `server` of the
  /// `servers.json` at the path `servers`, and returns how it ended, after emitting the event that
  /// says so. The started event gives the plan as the command line named it, since the plan is not
  /// found yet. A sandbox's warnings are emitted the moment its comparison ends, so a refusal or a
  /// failure later in the apply comes after them.
  @Override
  public ExitCode run(Path site, EventSink events) {
    events.emit(new Event.ApplyStarted(Engine.PLAN_ID_PREFIX + plan.digits(), server));
    ApplyMode mode = dryRun ? ApplyMode.DRY_RUN : ApplyMode.APPLY;
    return WorldCommand.run(
        site,
        events,
        layout -> {
          ApplyOutcome outcome =
              new Engine(layout)
                  .apply(
                      plan,
                      servers,
                      server,
                      mode,
                      found -> events.emit(new Event.Warned(found)),
                      (planId, sent) ->
                          events.emit(
                              new Event.StageApplied(
                                  planId,
                                  sent.stage(),
                                  sent.receiptId(),
                                  sent.path(),
                                  sent.cells())));
          return report(outcome, events);
        });
  }

  /// Emits the events that say how the apply ended.
  private static ExitCode report(ApplyOutcome outcome, EventSink events) {
    return switch (outcome) {
      case ApplyOutcome.Applied applied -> {
        events.emit(
            new Event.Applied(
                applied.planId(), applied.receiptId(), applied.path(), applied.cells()));
        yield ExitCode.FINISHED;
      }
      case ApplyOutcome.Staged staged -> {
        if (!staged.findings().isEmpty()) {
          events.emit(new Event.Refused(staged.findings()));
          yield ExitCode.REFUSED;
        }
        events.emit(
            new Event.StagesApplied(
                staged.planId(), staged.sent().stream().mapToLong(ApplyOutcome.Sent::cells).sum()));
        yield ExitCode.FINISHED;
      }
      case ApplyOutcome.Rehearsed rehearsed -> {
        events.emit(new Event.Rehearsed(rehearsed.planId(), rehearsed.cells()));
        yield ExitCode.FINISHED;
      }
      case ApplyOutcome.Refused refused -> {
        events.emit(new Event.Refused(refused.findings()));
        yield ExitCode.REFUSED;
      }
    };
  }
}
