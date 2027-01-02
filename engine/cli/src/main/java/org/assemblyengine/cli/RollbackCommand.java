package org.assemblyengine.cli;

import java.nio.file.Path;
import java.util.Map;
import java.util.Optional;
import java.util.Stack;
import org.assemblyengine.engine.command.RollbackOutcome;
import picocli.CommandLine.Command;
import picocli.CommandLine.IParameterPreprocessor;
import picocli.CommandLine.Model.ArgSpec;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Model.OptionSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;

/// `ae rollback`: rolls back one done apply receipt of the site, on a sandbox server or on the live
/// server it was applied to, and keeps a receipt of the rollback in the site. The transaction is
/// built from the receipt store alone, so the rollback's own request reads no plan and loads no
/// extension code. Under the index lock it first settles the receipts that have no `index`, which
/// may read a plan to merge a done apply. A server `servers.json` does not mark as a sandbox runs
/// the live gate first, and the cells someone changed there since the apply stay as they are and
/// are reported. A refusal before the rollback receipt is prepared leaves only the lock file and
/// what that settling changed in the site. With `--stage` it rolls back every done stage of the
/// receipt's plan on the receipt's server, last first, and emits an event for each rollback receipt
/// that ends done before the one that ends the run.
@Command(
    name = "rollback",
    description = "Rolls back a done apply receipt.",
    // `--stage` is not a picocli option, so the synopsis picocli would write leaves it out.
    customSynopsis = "ae rollback [--stage] <receipt> --servers <file> --server <name> [--help]",
    preprocessor = RollbackCommand.StageFirst.class)
final class RollbackCommand implements SiteCommand, ArgumentOrder.LeadingFlag {
  // Written before the receipt id, and nowhere else.
  private static final String STAGE = "--stage";

  // Whether `--stage` led the arguments. StageFirst reads it rather than picocli, which would take
  // an option anywhere on the line.
  boolean stages;

  // Whether `--stage` stands further on, where the command does not take it.
  private boolean stageLater;

  @Override
  public String flag() {
    return STAGE;
  }

  @Override
  public Optional<String> typedFlag() {
    return stages || stageLater ? Optional.of(STAGE) : Optional.empty();
  }

  @Override
  public boolean flagLed() {
    return stages;
  }

  @Parameters(
      index = "0",
      paramLabel = "<receipt>",
      converter = Form.ReceiptId.class,
      description =
          "The apply receipt: r- and 12 digits, or the path ae apply prints."
              + " With --stage before it, every done stage of its plan on its server is rolled"
              + " back, last first.")
  String receipt;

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
      description = "The server of servers.json to roll back on.")
  String server;

  /// Takes `--stage` when it is the first argument after `rollback`, and checks the arguments after
  /// it as [ArgumentOrder] does, so `--stage` anywhere else is an option `rollback` does not take.
  static final class StageFirst implements IParameterPreprocessor {
    @Override
    public boolean preprocess(
        Stack<String> arguments, CommandSpec command, ArgSpec argument, Map<String, Object> info) {
      if (command.userObject() instanceof RollbackCommand rollback) {
        if (!arguments.isEmpty() && arguments.peek().equals(STAGE)) {
          arguments.pop();
          rollback.stages = true;
        }
        rollback.stageLater = hasStage(arguments, command);
      }
      return ArgumentOrder.check(arguments, command, info);
    }

    /// Whether `--stage` is among the arguments other than as the value of an option. Picocli keeps
    /// the next argument on the top of the stack.
    private static boolean hasStage(Stack<String> arguments, CommandSpec command) {
      int next = arguments.size() - 1;
      while (next >= 0) {
        String argument = arguments.get(next);
        if (argument.equals(STAGE)) return true;
        OptionSpec option = command.findOption(argument);
        next -= option != null && option.arity().max() > 0 ? 2 : 1;
      }
      return false;
    }
  }

  /// Runs the command for the receipt, or for every `done` stage of its plan with `--stage`, and
  /// returns how it ended, after emitting the event that says so.
  @Override
  public ExitCode run(Path site, EventSink events) {
    return WorldCommand.runSubmission(
        site,
        events,
        submission -> {
          events.emit(new Event.RollbackStarted(receipt, server));
          RollbackOutcome outcome =
              stages
                  ? submission.rollBackStages(
                      receipt,
                      servers,
                      server,
                      found -> events.emit(new Event.Warned(found)),
                      rolledBack -> stageRolledBack(events, rolledBack))
                  : submission.rollBack(
                      receipt, servers, server, found -> events.emit(new Event.Warned(found)));
          return switch (outcome) {
            case RollbackOutcome.SharedBlocked blocked -> {
              events.emit(new Event.SharedRollbackBlocked(blocked));
              yield ExitCode.REFUSED;
            }
            case RollbackOutcome.RolledBack rolledBack -> {
              events.emit(
                  new Event.RolledBack(
                      rolledBack.receiptId(),
                      rolledBack.rolledBack(),
                      rolledBack.path(),
                      rolledBack.cells(),
                      rolledBack.left(),
                      rolledBack.soil()));
              yield ExitCode.FINISHED;
            }
            case RollbackOutcome.StagesRolledBack staged -> {
              // The events of the stages went out as each ended.
              if (!staged.findings().isEmpty()) {
                events.emit(
                    staged
                        .declined()
                        .<Event>map(RollbackCommand::refusal)
                        .orElseGet(() -> new Event.Refused(staged.findings())));
                yield ExitCode.REFUSED;
              }
              events.emit(
                  new Event.StagesRolledBack(
                      receipt,
                      staged.rolledBack().stream()
                          .mapToLong(RollbackOutcome.StageRolledBack::cells)
                          .sum()));
              yield ExitCode.FINISHED;
            }
            case RollbackOutcome.Stopped stopped -> {
              events.emit(refusal(stopped));
              yield ExitCode.REFUSED;
            }
          };
        });
  }

  /// Keep all blocker evidence on both a single refusal and a later stage's refusal.
  private static Event refusal(RollbackOutcome.Stopped stopped) {
    return stopped instanceof RollbackOutcome.Declined declined && !declined.blockers().isEmpty()
        ? new Event.RollbackBlocked(declined)
        : new Event.Refused(stopped.findings());
  }

  /// Emits the event of a stage as soon as its rollback is done and unmerged, so that a fault at a
  /// later stage still reports the stages that were rolled back.
  private static void stageRolledBack(
      EventSink events, RollbackOutcome.StageRolledBack rolledBack) {
    events.emit(
        new Event.StageRolledBack(
            rolledBack.stage(),
            rolledBack.receiptId(),
            rolledBack.rolledBack(),
            rolledBack.path(),
            rolledBack.cells(),
            rolledBack.left(),
            rolledBack.soil()));
  }
}
