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

  UsageError(CommandSpec command, UsageCause cause, String remedy) {
    super(command.commandLine(), cause.text());
    this.cause = cause;
    this.remedy = remedy;
  }

  /// The finding the line is refused with.
  Finding finding() {
    return remedy.isEmpty() ? cause.finding() : cause.finding(remedy);
  }
}
