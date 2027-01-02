package org.assemblyengine.cli;

import java.io.PrintStream;

/// The standard output and standard error of this process. They belong to whoever reads what `ae`
/// prints, so a class writes to them only by asking here, and `strayPrinting` refuses them anywhere
/// else in product code.
final class ProcessStreams {
  private ProcessStreams() {}

  static PrintStream out() {
    return System.out;
  }

  /// Standard error at the time of the call, since a child process puts a bounded log in its place.
  static PrintStream err() {
    return System.err;
  }
}
