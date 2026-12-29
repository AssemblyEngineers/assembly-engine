package org.assemblyengine.engine.core;

/// Why a command line is not accepted. Each cause is that of the finding the line is refused with.
public enum UsageCause {
  /// The line ends where a command word is due.
  MISSING_COMMAND,
  /// The line names an option the command does not take.
  UNKNOWN_OPTION,
  /// The line names a command that does not exist.
  UNKNOWN_COMMAND,
  /// The line holds an argument where none is due.
  UNEXPECTED_ARGUMENT,
  /// The line leaves out an option or an id the command requires.
  MISSING_OPTION,
  /// An argument is outside the form its option or id requires.
  INVALID_VALUE;

  /// The cause as a finding writes it.
  public String text() {
    return cause().text();
  }

  /// The finding a command line with this cause is refused with.
  public Finding finding() {
    return new Finding.Plain(Code.COMMAND_LINE, cause(), Place.NONE);
  }

  /// The finding of a command line that leaves something out, whose message ends with what to add.
  /// Only [#MISSING_OPTION] takes one.
  public Finding finding(String remedy) {
    return new Finding.Plain(
        Code.COMMAND_LINE,
        cause(),
        Place.NONE,
        Code.COMMAND_LINE.template().replace("{cause}", text() + ": " + remedy));
  }

  private Cause cause() {
    return Cause.valueOf(name());
  }
}
