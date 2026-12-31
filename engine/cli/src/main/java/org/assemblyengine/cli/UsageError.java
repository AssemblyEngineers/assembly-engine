package org.assemblyengine.cli;

import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.UsageCause;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.ParameterException;

/// A command line that [ArgumentOrder] refuses, with the cause of its `AE1003` finding. It is a
/// picocli parameter exception so that it leaves picocli's parse as it is, from any depth of
/// subcommand.
final class UsageError extends ParameterException {
  private static final long serialVersionUID = 1L;

  private final UsageCause cause;

  // What to add to a line that leaves something out, and empty for every other cause.
  private final String remedy;
  private final boolean missingSelection;

  UsageError(CommandSpec command, UsageCause cause, String remedy) {
    this(command, new ArgumentOrder.Rejection(cause, remedy, false));
  }

  /// Preserve the omitted assembly separately from the prose so the caller can check the site.
  UsageError(CommandSpec command, ArgumentOrder.Rejection rejection) {
    super(command.commandLine(), rejection.cause().text());
    this.cause = rejection.cause();
    this.remedy = rejection.remedy();
    // Creation and conversion name a new assembly instead of selecting an existing one.
    this.missingSelection =
        rejection.missingAssembly()
            && (command.userObject() instanceof PlanCommand
                || command.userObject() instanceof SolveCommand);
  }

  boolean missingSelection() {
    return missingSelection;
  }

  /// The finding the line is refused with.
  Finding finding() {
    return remedy.isEmpty() ? cause.finding() : cause.finding(remedy);
  }
}
