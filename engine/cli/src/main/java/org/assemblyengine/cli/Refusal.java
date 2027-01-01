package org.assemblyengine.cli;

import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.UsageCause;
import picocli.CommandLine.Model.CommandSpec;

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

  /// The same refusal to a program, in other words to a person.
  Refusal saying(UsageText.Text other) {
    return new Refusal(cause, remedy, missingAssembly, other);
  }

  /// This refusal as a person reads it. A word with a character that has to be escaped cannot be
  /// written as it was typed, so a help that would hold one gives way to the usage of `command`.
  Refusal shown(CommandSpec command) {
    boolean writable =
        text.help().stream().allMatch(line -> line.codePoints().noneMatch(Lines::escaped));
    if (writable) return this;
    return saying(new UsageText.Text(text.heading(), UsageText.usage(command)));
  }

  /// The finding the line is refused with.
  Finding finding() {
    return remedy.isEmpty() ? cause.finding() : cause.finding(remedy);
  }
}
