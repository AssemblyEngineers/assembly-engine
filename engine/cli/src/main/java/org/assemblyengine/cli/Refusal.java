package org.assemblyengine.cli;

import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.UsageCause;

/// Why a command line is refused: the cause of its finding, which a program reads with `--json`,
/// and the words a person reads, which can say more than the cause does.
///
/// @param remedy what to add to a line that leaves something out, which ends the finding's message,
///   and empty for every other refusal
/// @param missingAssembly whether the line leaves out the assembly it should select
record Refusal(UsageCause cause, String remedy, boolean missingAssembly, UsageText.Text text) {
  static Refusal of(UsageCause cause, UsageText.Text text) {
    return new Refusal(cause, "", false, text);
  }

  /// A line that leaves something out.
  static Refusal missing(String remedy, UsageText.Text text) {
    return new Refusal(UsageCause.MISSING_OPTION, remedy, false, text);
  }

  /// A line that leaves out its assembly, among other things it may leave out.
  static Refusal missingAssembly(String remedy, UsageText.Text text) {
    return new Refusal(UsageCause.MISSING_OPTION, remedy, true, text);
  }

  /// The same words under the one cause of a command that gives every refused line that cause.
  Refusal because(UsageCause other) {
    return of(other, text);
  }

  /// The finding the line is refused with.
  Finding finding() {
    return remedy.isEmpty() ? cause.finding() : cause.finding(remedy);
  }
}
