package org.assemblyengine.cli;

import java.io.PrintStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.List;

/// A process that handles errors as `ae plan` does and then asks for more direct memory than it may
/// have, which is an error about memory that no command of `ae` can be made to raise.
final class FullHeapChild {
  private static final int BYTES = 1 << 26;

  private FullHeapChild() {}

  /// Ends with the status of the handler.
  public static void main(String[] arguments) {
    var out = new PrintStream(ProcessStreams.out(), false, StandardCharsets.UTF_8);
    var err = new PrintStream(ProcessStreams.err(), false, StandardCharsets.UTF_8);
    Thread.setDefaultUncaughtExceptionHandler(new UncaughtFaults(err));
    FullHeap.prepare(
        Invocation.parse(
            List.of("plan", "--assembly", "bay", "--snapshot", "abc", "--registry", "def")),
        out,
        err);
    ByteBuffer.allocateDirect(BYTES);
  }
}
