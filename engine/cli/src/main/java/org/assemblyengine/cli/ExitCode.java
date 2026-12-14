package org.assemblyengine.cli;

/// The exit status of a command: how it ended, so a script tells a refusal from a fault by status
/// alone.
enum ExitCode {
  /// The command did what it was asked, or answered with a verdict.
  FINISHED(0),
  /// The engine refused the request with findings. A staged apply or rollback that refuses a later
  /// stage has already sent the stages before it, so this status alone does not say that nothing
  /// was written.
  REFUSED(1),
  /// The command line was not accepted.
  USAGE(2),
  /// A broken invariant of the engine ended the command.
  ENGINE_FAULT(3),
  /// A failure to read or write a file, or to reach a server, ended the command.
  IO(4),
  /// The time limit of `ae plan --time-limit` ran out before the run was decided. The timer ends
  /// the process with this status and no command returns it.
  TIMED_OUT(5);

  private final int status;

  ExitCode(int status) {
    this.status = status;
  }

  int status() {
    return status;
  }
}
