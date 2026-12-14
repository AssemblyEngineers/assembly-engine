package org.assemblyengine.cli;

import org.assemblyengine.engine.core.UsageCause;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.ParameterException;

/// A command line that [ArgumentOrder] refuses, with the cause of its `AE1003` finding. It is a
/// picocli parameter exception so that it leaves picocli's parse as it is, from any depth of
/// subcommand.
final class UsageError extends ParameterException {
  private static final long serialVersionUID = 1L;

  private final UsageCause cause;

  UsageError(CommandSpec command, UsageCause cause) {
    super(command.commandLine(), cause.text());
    this.cause = cause;
  }

  /// The cause of the finding.
  UsageCause usageCause() {
    return cause;
  }
}
