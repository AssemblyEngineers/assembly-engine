package org.assemblyengine.cli;

import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.ParameterException;

/// A command line that [ArgumentOrder] refuses. It is a picocli parameter exception so that it
/// leaves picocli's parse as it is, from any depth of subcommand.
final class UsageError extends ParameterException {
  private static final long serialVersionUID = 1L;

  private final transient Refusal refusal;
  private final boolean missingSelection;

  /// Keeps apart that the line leaves out an assembly, so the caller can check the site first.
  UsageError(CommandSpec command, Refusal refusal) {
    super(command.commandLine(), refusal.cause().text());
    this.refusal = refusal;
    // Creation and conversion name a new assembly instead of selecting an existing one.
    this.missingSelection =
        refusal.missingAssembly()
            && (command.userObject() instanceof PlanCommand
                || command.userObject() instanceof SolveCommand);
  }

  boolean missingSelection() {
    return missingSelection;
  }

  Refusal refusal() {
    return refusal;
  }
}
